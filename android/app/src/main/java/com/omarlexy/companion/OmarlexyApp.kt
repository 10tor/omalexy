package com.omarlexy.companion

import android.app.Application
import com.google.android.material.color.DynamicColors

class OmarlexyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
