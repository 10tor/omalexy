package com.omalexy.companion

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews

object OmalexyWidgetUpdater {
    fun refreshAll(context: Context) {
        val appCtx = context.applicationContext
        val mgr = AppWidgetManager.getInstance(appCtx)

        val unlockIds = mgr.getAppWidgetIds(ComponentName(appCtx, QuickUnlockWidgetProvider::class.java))
        if (unlockIds.isNotEmpty()) {
            QuickUnlockWidgetProvider.updateWidgets(appCtx, mgr, unlockIds)
        }

        val mediaIds = mgr.getAppWidgetIds(ComponentName(appCtx, MediaControlWidgetProvider::class.java))
        if (mediaIds.isNotEmpty()) {
            MediaControlWidgetProvider.updateWidgets(appCtx, mgr, mediaIds)
        }

        val actionsIds = mgr.getAppWidgetIds(ComponentName(appCtx, QuickActionsWidgetProvider::class.java))
        if (actionsIds.isNotEmpty()) {
            QuickActionsWidgetProvider.updateWidgets(appCtx, mgr, actionsIds)
        }
    }

    internal fun activityIntent(
        context: Context,
        reqCode: Int,
        triggerBio: Boolean = false,
        openTab: Int = -1,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (triggerBio) putExtra(LinkService.EXTRA_TRIGGER_BIO, true)
            if (openTab >= 0) putExtra(LinkService.EXTRA_OPEN_TAB, openTab)
        }
        return PendingIntent.getActivity(
            context, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun serviceCmdIntent(context: Context, reqCode: Int, cmd: String): PendingIntent {
        val intent = Intent(context, LinkService::class.java).apply {
            action = LinkService.ACTION_WIDGET_CMD
            putExtra(LinkService.EXTRA_WIDGET_CMD, cmd)
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(
                context, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getService(
                context, reqCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}

class QuickUnlockWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        fun updateWidgets(context: Context, mgr: AppWidgetManager, ids: IntArray) {
            val host = LinkState.pairedHostName.value.ifBlank {
                LinkState.savedHostHint.value.ifBlank { "Omarchy Laptop" }
            }
            val connected = LinkState.connected.value
            val locked = LinkState.laptopLocked.value
            val statusStr = when {
                connected && locked -> "Locked · Ready for Fingerprint"
                connected -> "Connected · Unlocked"
                else -> "Offline · Tap to Reconnect"
            }
            val bioPi = OmalexyWidgetUpdater.activityIntent(context, 4101, triggerBio = true)
            val lockPi = OmalexyWidgetUpdater.serviceCmdIntent(context, 4102, "lock")
            val openPi = OmalexyWidgetUpdater.activityIntent(context, 4100, triggerBio = false)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_quick_unlock)
                views.setTextViewText(R.id.widget_unlock_host, host)
                views.setTextViewText(R.id.widget_unlock_status, statusStr)
                views.setImageViewResource(
                    R.id.widget_unlock_dot,
                    if (connected && !locked) R.drawable.widget_dot_link else R.drawable.widget_dot_warning
                )
                if (connected && !locked) {
                    views.setTextViewText(R.id.widget_unlock_btn_text, "Lock Laptop")
                    views.setImageViewResource(R.id.widget_unlock_btn_icon, R.drawable.ic_ph_lock_simple)
                    views.setOnClickPendingIntent(R.id.widget_unlock_btn, lockPi)
                } else {
                    views.setTextViewText(R.id.widget_unlock_btn_text, "Unlock with Fingerprint")
                    views.setImageViewResource(R.id.widget_unlock_btn_icon, R.drawable.ic_ph_fingerprint)
                    views.setOnClickPendingIntent(R.id.widget_unlock_btn, bioPi)
                }
                views.setOnClickPendingIntent(R.id.widget_unlock_root, openPi)
                mgr.updateAppWidget(id, views)
            }
        }
    }
}

class MediaControlWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        fun updateWidgets(context: Context, mgr: AppWidgetManager, ids: IntArray) {
            val host = LinkState.pairedHostName.value.ifBlank {
                LinkState.savedHostHint.value.ifBlank { "Omarchy" }
            }
            val connected = LinkState.connected.value
            val locked = LinkState.laptopLocked.value
            val media = LinkState.mediaState.value
            val validMedia = media != null && media.optBoolean("valid", false)
            val playing = validMedia && media!!.optString("status").equals("Playing", true)
            val title = if (validMedia) {
                media!!.optString("title").ifBlank { media.optString("player", "Media") }
            } else {
                "No active media"
            }
            val sub = if (validMedia) {
                listOf(media!!.optString("artist"), media.optString("player"))
                    .filter { it.isNotBlank() }.joinToString(" · ")
                    .ifBlank { media.optString("status", "MPRIS") }
            } else if (connected) {
                "Connected to $host"
            } else {
                "Offline · Tap to reconnect"
            }

            val openPi = OmalexyWidgetUpdater.activityIntent(context, 4200, triggerBio = false)
            val prevPi = OmalexyWidgetUpdater.serviceCmdIntent(context, 4201, "media_prev")
            val playPi = OmalexyWidgetUpdater.serviceCmdIntent(context, 4202, "media_play")
            val nextPi = OmalexyWidgetUpdater.serviceCmdIntent(context, 4203, "media_next")
            val mutePi = OmalexyWidgetUpdater.serviceCmdIntent(context, 4204, "mute")
            val lockOrUnlockPi = if (locked) {
                OmalexyWidgetUpdater.activityIntent(context, 4205, triggerBio = true)
            } else {
                OmalexyWidgetUpdater.serviceCmdIntent(context, 4206, "lock")
            }

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_media_control)
                views.setTextViewText(R.id.widget_media_title, title)
                views.setTextViewText(R.id.widget_media_sub, sub)
                views.setImageViewResource(
                    R.id.widget_media_dot,
                    if (connected) R.drawable.widget_dot_link else R.drawable.widget_dot_warning
                )
                views.setImageViewResource(
                    R.id.widget_btn_play_icon,
                    if (playing) R.drawable.ic_ph_pause else R.drawable.ic_ph_play
                )
                views.setImageViewResource(
                    R.id.widget_btn_lock_icon,
                    if (locked) R.drawable.ic_ph_lock_key else R.drawable.ic_ph_lock_simple
                )

                views.setOnClickPendingIntent(R.id.widget_media_root, openPi)
                views.setOnClickPendingIntent(R.id.widget_btn_prev, prevPi)
                views.setOnClickPendingIntent(R.id.widget_btn_play, playPi)
                views.setOnClickPendingIntent(R.id.widget_btn_next, nextPi)
                views.setOnClickPendingIntent(R.id.widget_btn_mute, mutePi)
                views.setOnClickPendingIntent(R.id.widget_btn_lock, lockOrUnlockPi)
                mgr.updateAppWidget(id, views)
            }
        }
    }
}

class QuickActionsWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        fun updateWidgets(context: Context, mgr: AppWidgetManager, ids: IntArray) {
            val clipPi = OmalexyWidgetUpdater.serviceCmdIntent(context, 4301, "push_clipboard")
            val ringPi = OmalexyWidgetUpdater.serviceCmdIntent(context, 4302, "ring_laptop")
            val shotPi = OmalexyWidgetUpdater.serviceCmdIntent(context, 4303, "screenshot")
            val touchpadPi = OmalexyWidgetUpdater.activityIntent(context, 4304, openTab = 1)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_quick_actions)
                views.setOnClickPendingIntent(R.id.widget_act_clipboard, clipPi)
                views.setOnClickPendingIntent(R.id.widget_act_ring, ringPi)
                views.setOnClickPendingIntent(R.id.widget_act_shot, shotPi)
                views.setOnClickPendingIntent(R.id.widget_act_touchpad, touchpadPi)
                mgr.updateAppWidget(id, views)
            }
        }
    }
}
