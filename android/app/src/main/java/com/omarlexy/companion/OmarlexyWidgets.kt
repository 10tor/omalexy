package com.omarlexy.companion

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews

object OmarlexyWidgetUpdater {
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
    }

    internal fun activityIntent(context: Context, reqCode: Int, triggerBio: Boolean = false): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (triggerBio) putExtra(LinkService.EXTRA_TRIGGER_BIO, true)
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
                else -> "Tap to Connect & Unlock"
            }
            val bioPi = OmarlexyWidgetUpdater.activityIntent(context, 4101, triggerBio = true)
            val openPi = OmarlexyWidgetUpdater.activityIntent(context, 4100, triggerBio = false)

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_quick_unlock)
                views.setTextViewText(R.id.widget_unlock_host, host)
                views.setTextViewText(R.id.widget_unlock_status, statusStr)
                views.setTextViewText(
                    R.id.widget_unlock_btn,
                    if (locked) "Unlock Screen (Fingerprint)" else "Fingerprint Auth / Unlock"
                )
                views.setOnClickPendingIntent(R.id.widget_unlock_root, openPi)
                views.setOnClickPendingIntent(R.id.widget_unlock_btn, bioPi)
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
                listOf(media!!.optString("artist"), media.optString("player"), media.optString("status"))
                    .filter { it.isNotBlank() }.joinToString(" · ")
            } else if (connected) {
                "Connected to $host"
            } else {
                "Tap Open to reconnect"
            }

            val openPi = OmarlexyWidgetUpdater.activityIntent(context, 4200, triggerBio = false)
            val prevPi = OmarlexyWidgetUpdater.serviceCmdIntent(context, 4201, "media_prev")
            val playPi = OmarlexyWidgetUpdater.serviceCmdIntent(context, 4202, "media_play")
            val nextPi = OmarlexyWidgetUpdater.serviceCmdIntent(context, 4203, "media_next")
            val mutePi = OmarlexyWidgetUpdater.serviceCmdIntent(context, 4204, "mute")
            val lockOrUnlockPi = if (locked) {
                OmarlexyWidgetUpdater.activityIntent(context, 4205, triggerBio = true)
            } else {
                OmarlexyWidgetUpdater.serviceCmdIntent(context, 4206, "lock")
            }

            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_media_control)
                views.setTextViewText(R.id.widget_media_header, "$host · ${if (connected) "Live" else "Offline"}")
                views.setTextViewText(R.id.widget_media_title, title)
                views.setTextViewText(R.id.widget_media_sub, sub)
                views.setTextViewText(R.id.widget_btn_play, if (playing) "⏸ Pause" else "▶ Play")
                views.setTextViewText(R.id.widget_btn_lock, if (locked) "Unlock Screen" else "Lock Laptop")

                views.setOnClickPendingIntent(R.id.widget_open_btn, openPi)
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
