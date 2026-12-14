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
        @Volatile
        private var activeCallKey: String? = null
        @Volatile
        private var callAnswerAction: Notification.Action? = null
        @Volatile
        private var callDeclineAction: Notification.Action? = null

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

        fun answerCallFromNotification(): Boolean {
            val act = callAnswerAction ?: return false
            return try {
                act.actionIntent.send()
                true
            } catch (_: Exception) {
                false
            }
        }

        fun declineCallFromNotification(): Boolean {
            val act = callDeclineAction ?: return false
            return try {
                act.actionIntent.send()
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

        val appLabel = try {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) {
            sbn.packageName
        }

        var canReply = false
        var foundAnswer: Notification.Action? = null
        var foundDecline: Notification.Action? = null
        val actions = sbn.notification.actions
        if (actions != null) {
            for (action in actions) {
                if (!action.remoteInputs.isNullOrEmpty()) {
                    replyActions[sbn.key] = action
                    canReply = true
                }
                val cap = action.title?.toString()?.trim()?.lowercase().orEmpty()
                if (cap in listOf("answer", "accept", "pick up", "reply with", "join")) {
                    foundAnswer = action
                } else if (cap in listOf("decline", "reject", "hang up", "end call", "end", "dismiss", "cancel")) {
                    if (foundDecline == null || cap != "dismiss")
                        foundDecline = action
                }
            }
        }

        val isCallNotif = sbn.notification.category == Notification.CATEGORY_CALL ||
            (foundAnswer != null && foundDecline != null)
        if (isCallNotif) {
            activeCallKey = sbn.key
            callAnswerAction = foundAnswer
            callDeclineAction = foundDecline
            val callState = when {
                foundAnswer != null -> "ringing"
                foundDecline != null -> "offhook"
                else -> "ringing"
            }
            val who = if (title.isNotEmpty()) "$title ($appLabel)" else appLabel
            LinkService.instance?.sendPacket(
                JSONObject()
                    .put("type", "call.event")
                    .put("state", callState)
                    .put("number", "")
                    .put("displayName", who)
                    .put("canAnswer", foundAnswer != null)
            )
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
        if (sbn.key == activeCallKey) {
            activeCallKey = null
            callAnswerAction = null
            callDeclineAction = null
            LinkService.instance?.sendPacket(
                JSONObject()
                    .put("type", "call.event")
                    .put("state", "idle")
                    .put("number", "")
                    .put("displayName", "")
            )
        }
        LinkService.instance?.sendPacket(
            JSONObject()
                .put("type", "notification.clear")
                .put("key", sbn.key)
        )
    }
}
