/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.auto

import android.app.ActivityManager
import android.app.Application
import android.car.Car
import android.car.drivingstate.CarUxRestrictions
import android.car.drivingstate.CarUxRestrictionsManager
import android.os.Build
import android.util.Log

/**
 * Closes the app's pages when the car starts to drive, so that its media screen is back. The car
 * covers a page that is open then, but the cover that some cars show for a media app closes again
 * while nothing plays, which leaves the page in view.
 */
internal object CarDriving {
    private var watching = false

    /** Follows the car from now on. Called on the main thread, in a car only. */
    fun watch(app: Application) {
        if (watching) return
        watching = true
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Called again with a new connection when the car's service restarts.
                Car.createCar(app, null, Car.CAR_WAIT_TIMEOUT_DO_NOT_WAIT) { car, ready -> if (ready) follow(app, car) }
            } else {
                Car.createCar(app)?.let { follow(app, it) }
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "The car does not tell when it drives", error)
        } catch (error: LinkageError) {
            Log.w(TAG, "The car does not tell when it drives", error)
        }
    }

    private fun follow(app: Application, car: Car) {
        val rules = car.getCarManager(Car.CAR_UX_RESTRICTION_SERVICE) as? CarUxRestrictionsManager ?: return
        rules.registerListener { closePages(app, it) }
        closePages(app, rules.currentCarUxRestrictions)
    }

    private fun closePages(app: Application, now: CarUxRestrictions?) {
        if (now?.isRequiresDistractionOptimization != true) return
        for (task in app.getSystemService(ActivityManager::class.java).appTasks) task.finishAndRemoveTask()
    }

    private const val TAG = "SpotishitCar"
}
