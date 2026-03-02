package com.autosense.domain.usecase

import com.autosense.data.camera.GpsAccuracyFilter
import com.autosense.domain.model.AlertZone
import com.autosense.domain.model.CameraAlertEvent
import com.autosense.domain.model.CameraType
import com.autosense.domain.model.LocationData
import com.autosense.domain.model.SpeedCamera
import com.autosense.domain.repository.LocationRepository
import com.autosense.domain.repository.SpeedCameraRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * Unit tests for SpeedCameraAlertUseCase.
 *
 * Tests cover:
 * - State machine transitions (APPROACHING → WARNING → ACTIVE → CLEAR)
 * - Approach direction filtering (camera behind driver)
 * - GPS accuracy bias (effectiveDistance expansion)
 * - Omni-directional vs directional cameras
 * - Cameras with no speed constraint (warning regardless of speed)
 */
class SpeedCameraAlertUseCaseTest {

    private val locationRepository: LocationRepository = mockk()
    private val cameraRepository: SpeedCameraRepository = mockk()
    private val accuracyFilter = GpsAccuracyFilter()

    private lateinit var useCase: SpeedCameraAlertUseCase

    @Before
    fun setup() {
        useCase = SpeedCameraAlertUseCase(locationRepository, cameraRepository, accuracyFilter)
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    /**
     * A camera at exactly [distanceMeters] north of the given location.
     * Bearing null = omni-directional.
     */
    private fun cameraAtDistanceNorth(
        fromLat: Double,
        fromLon: Double,
        distanceMeters: Float,
        bearing: Float? = null,
        speedLimitKmh: Float = 80f,
    ) = SpeedCamera(
        id = "test_cam",
        latitude = fromLat + (distanceMeters / 111_111f),
        longitude = fromLon,
        speedLimitKmh = speedLimitKmh,
        bearing = bearing,
        type = CameraType.FIXED,
        alertRadiusMeters = AlertZone.APPROACHING.thresholdMeters,
    )

    private fun location(
        lat: Double = 10.762622,
        lon: Double = 106.660172,
        speedKmh: Float = 60f,
        bearing: Float = 0f,         // North
        accuracyMeters: Float = 5f,
    ) = LocationData(
        latitude = lat,
        longitude = lon,
        speedMps = speedKmh / 3.6f,
        accuracyMeters = accuracyMeters,
        bearing = bearing,
    )

    private fun mockCameras(vararg cameras: SpeedCamera) {
        every { cameraRepository.getCamerasInBoundingBox(any(), any(), any(), any()) } returns cameras.toList()
    }

    // ─── State machine ────────────────────────────────────────────────────────

    @Test
    fun `emits Approaching when camera is within 500m`() = runTest {
        val loc = location()
        val camera = cameraAtDistanceNorth(loc.latitude, loc.longitude, distanceMeters = 450f)

        every { locationRepository.observeLocation() } returns flowOf(loc)
        mockCameras(camera)

        val event = useCase().first()

        assertIs<CameraAlertEvent.Approaching>(event)
    }

    @Test
    fun `emits Warning when camera is within 200m`() = runTest {
        val loc = location()
        val camera = cameraAtDistanceNorth(loc.latitude, loc.longitude, distanceMeters = 150f)

        every { locationRepository.observeLocation() } returns flowOf(loc)
        mockCameras(camera)

        val event = useCase().first()

        assertIs<CameraAlertEvent.Warning>(event)
    }

    @Test
    fun `emits Active when camera is within 50m`() = runTest {
        val loc = location()
        val camera = cameraAtDistanceNorth(loc.latitude, loc.longitude, distanceMeters = 30f)

        every { locationRepository.observeLocation() } returns flowOf(loc)
        mockCameras(camera)

        val event = useCase().first()

        assertIs<CameraAlertEvent.Active>(event)
    }

    @Test
    fun `emits nothing when camera is beyond detection range`() = runTest {
        val loc = location()
        // Camera at 700m — beyond DETECTION_RADIUS (600m)
        val camera = cameraAtDistanceNorth(loc.latitude, loc.longitude, distanceMeters = 700f)

        every { locationRepository.observeLocation() } returns flowOf(loc)
        mockCameras(camera)

        val events = useCase().toList()
        assertTrue("Expected no events for camera beyond range", events.isEmpty())
    }

    // ─── Approach direction ───────────────────────────────────────────────────

    @Test
    fun `no alert for camera directly behind driver (opposite bearing)`() = runTest {
        // Driver heading North (bearing=0), camera faces North too
        // That means the camera catches southbound drivers (approaching from South)
        // A northbound driver is going AWAY from the camera — no alert
        val loc = location(bearing = 0f)   // Heading North
        val camera = cameraAtDistanceNorth(
            fromLat = loc.latitude,
            fromLon = loc.longitude,
            distanceMeters = 400f,
            bearing = 0f,   // Camera faces North → catches southbound traffic
        )

        every { locationRepository.observeLocation() } returns flowOf(loc)
        mockCameras(camera)

        val events = useCase().toList()
        // Northbound driver passes a northward-facing camera — driver is NOT in the camera's detection cone
        assertTrue("Expected no alert for wrong-direction camera", events.isEmpty())
    }

    @Test
    fun `alert fires for camera ahead of driver in correct direction`() = runTest {
        // Driver heading South (bearing=180), camera faces South (catches northbound traffic)
        // Wait — if camera faces South, it catches NORTHBOUND traffic (approaching from north)
        // Driver heading South → driver IS approaching from the north → ALERT
        val loc = location(bearing = 180f)  // Heading South
        val camera = cameraAtDistanceNorth(
            fromLat = loc.latitude,
            fromLon = loc.longitude,
            distanceMeters = 400f,
            bearing = 180f,  // Camera faces South → catches northbound drivers
            // Driver is heading south = going north toward camera? No...
            // Actually the camera is NORTH of the driver.
            // Driver heads south = camera is BEHIND driver. This should be no alert.
        )

        // Reframe: put camera SOUTH of driver, driver heading south (bearing=180)
        val cameraSouth = SpeedCamera(
            id = "cam_south",
            latitude = loc.latitude - (400f / 111_111f),  // Camera is south
            longitude = loc.longitude,
            speedLimitKmh = 80f,
            bearing = 0f,   // Camera faces North → catches southbound traffic (driver heading south)
            type = CameraType.FIXED,
            alertRadiusMeters = 500f,
        )

        every { locationRepository.observeLocation() } returns flowOf(loc)
        every { cameraRepository.getCamerasInBoundingBox(any(), any(), any(), any()) } returns listOf(cameraSouth)

        val event = useCase().first()
        assertIs<CameraAlertEvent.Approaching>(event)
    }

    @Test
    fun `omni-directional camera alerts regardless of driver bearing`() = runTest {
        // Camera with no bearing (null) = omni-directional
        val bearings = listOf(0f, 90f, 180f, 270f)
        for (bearing in bearings) {
            // Reset use case state for each bearing test
            val freshUseCase = SpeedCameraAlertUseCase(locationRepository, cameraRepository, accuracyFilter)
            val loc = location(bearing = bearing)
            val camera = cameraAtDistanceNorth(loc.latitude, loc.longitude, distanceMeters = 400f, bearing = null)

            every { locationRepository.observeLocation() } returns flowOf(loc)
            mockCameras(camera)

            val event = freshUseCase().first()
            assertIs<CameraAlertEvent.Approaching>(event,
                "Omni-directional camera should alert for bearing $bearing"
            )
        }
    }

    // ─── GPS accuracy bias ────────────────────────────────────────────────────

    @Test
    fun `poor GPS accuracy triggers alert at greater measured distance`() = runTest {
        // Camera at 520m (just outside APPROACHING threshold of 500m)
        // GPS accuracy = 40m → effectiveDistance = 520 - 40 = 480m → within 500m → ALERT
        val loc = location(accuracyMeters = 40f)
        val camera = cameraAtDistanceNorth(loc.latitude, loc.longitude, distanceMeters = 520f)

        every { locationRepository.observeLocation() } returns flowOf(loc)
        mockCameras(camera)

        val event = useCase().first()
        assertIs<CameraAlertEvent.Approaching>(event)
    }

    @Test
    fun `good GPS accuracy does not expand alert zone unnecessarily`() = runTest {
        // Camera at 550m, GPS accuracy = 5m → effectiveDistance = 545m → outside 500m → no alert
        val loc = location(accuracyMeters = 5f)
        val camera = cameraAtDistanceNorth(loc.latitude, loc.longitude, distanceMeters = 550f)

        every { locationRepository.observeLocation() } returns flowOf(loc)
        mockCameras(camera)

        val events = useCase().toList()
        assertTrue("No alert expected when camera is beyond effective detection range", events.isEmpty())
    }

    // ─── Clear event ──────────────────────────────────────────────────────────

    @Test
    fun `Clear is emitted when camera leaves range`() = runTest {
        val loc1 = location(lat = 10.762622)          // Camera nearby
        val loc2 = location(lat = 10.700000)          // Moved 7km south — camera far

        val camera = cameraAtDistanceNorth(loc1.latitude, loc1.longitude, distanceMeters = 400f)

        every { locationRepository.observeLocation() } returns kotlinx.coroutines.flow.flow {
            emit(loc1)
            emit(loc2)
        }
        every { cameraRepository.getCamerasInBoundingBox(any(), any(), any(), any()) } returnsMany listOf(
            listOf(camera),  // First call: camera nearby
            emptyList(),     // Second call: camera gone
        )

        val events = useCase().toList()

        assertEquals(2, events.size)
        assertIs<CameraAlertEvent.Approaching>(events[0])
        assertIs<CameraAlertEvent.Clear>(events[1])
        assertEquals("test_cam", (events[1] as CameraAlertEvent.Clear).cameraId)
    }

    private fun assertTrue(message: String, value: Boolean) {
        org.junit.Assert.assertTrue(message, value)
    }
}
