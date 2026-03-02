package com.autosense

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * Application class — minimal, just enables Hilt's code generation entry point.
 * Hilt generates HiltComponents and the DI graph from this annotation.
 */
@HiltAndroidApp
class AutoSenseApp : Application()
