package com.omarlexy.companion

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

class OmarlexyNotificationListener : NotificationListenerService() {

    companion object {
        private val replyActions = ConcurrentHashMap<String, Notification.Action>()

        fun reply(key: String, text: String): Boolean {
            val action = replyActions[key] ?: return false
            val inputs = action.remoteInputs ?: return false
            val intent = Intent()
            val bundle = Bundle()
            for (ri in inputs) {
                bundle.putCharSequence(ri.resultKey, text)
            }
            RemoteInput.addResultsToIntent(inputs, intent, bundle)
            return try {
                action.actionIntent.send(null, 0, intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        var canReply = false
        val actions = sbn.notification.actions
        if (actions != null) {
            for (action in actions) {
                if (!action.remoteInputs.isNullOrEmpty()) {
                    replyActions[sbn.key] = action
                    canReply = true
                    break
                }
            }
        }

        val appLabel = try {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) {
            sbn.packageName
        }

        LinkService.instance?.sendPacket(
            JSONObject()
                .put("type", "notification.push")
                .put("key", sbn.key)
                .put("app", appLabel)
                .put("title", title)
                .put("text", text)
                .put("canReply", canReply)
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        replyActions.remove(sbn.key)
        LinkService.instance?.sendPacket(
            JSONObject()
                .put("type", "notification.clear")
                .put("key", sbn.key)
        )
    }
}
