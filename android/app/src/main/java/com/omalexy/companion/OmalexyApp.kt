package com.omalexy.companion

import android.app.Application
import com.google.android.material.color.DynamicColors

class OmalexyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
