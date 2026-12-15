package com.omarlexy.companion

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

class OmarlexyNotificationListener : NotificationListenerService() {

    companion object {
        private val replyActions = ConcurrentHashMap<String, Notification.Action>()
        @Volatile
        var isListenerConnected: Boolean = false
            private set
        @Volatile
        private var listenerRef: OmarlexyNotificationListener? = null
        @Volatile
        private var activeCallKey: String? = null
        @Volatile
        private var callAnswerIntent: PendingIntent? = null
        @Volatile
        private var callDeclineIntent: PendingIntent? = null
        @Volatile
        private var callHangupIntent: PendingIntent? = null
        @Volatile
        private var activeCallIsRinging: Boolean = false

        fun clearActiveCall() {
            activeCallKey = null
            callAnswerIntent = null
            callDeclineIntent = null
            callHangupIntent = null
            activeCallIsRinging = false
        }

        private fun sendPendingIntentCompat(pi: PendingIntent?): Boolean {
            if (pi == null) return false
            val ctx: Context? = listenerRef ?: LinkService.instance
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && ctx != null) {
                try {
                    val opts = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                        )
                        .toBundle()
                    pi.send(ctx, 0, null, null, null, null, opts)
                    return true
                } catch (_: Exception) {
                }
            }
            if (ctx != null) {
                try {
                    pi.send(ctx, 0, null)
                    return true
                } catch (_: Exception) {
                }
            }
            return try {
                pi.send()
                true
            } catch (_: Exception) {
                false
            }
        }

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
            return sendPendingIntentCompat(callAnswerIntent)
        }

        fun declineCallFromNotification(): Boolean {
            return sendPendingIntentCompat(callDeclineIntent ?: callHangupIntent)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        listenerRef = this
        isListenerConnected = true
    }

    override fun onListenerDisconnected() {
        isListenerConnected = false
        listenerRef = null
        super.onListenerDisconnected()
    }

    @Suppress("DEPRECATION")
    private fun extractParcelablePi(extras: Bundle, key: String): PendingIntent? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(key, PendingIntent::class.java)
            } else {
                extras.getParcelable(key)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractCallPersonName(extras: Bundle): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return ""
        return try {
            val person = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
            } else {
                extras.getParcelable(Notification.EXTRA_CALL_PERSON)
            }
            person?.name?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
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
        var foundAnswer: PendingIntent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            extractParcelablePi(extras, Notification.EXTRA_ANSWER_INTENT)
        } else null
        var foundDecline: PendingIntent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            extractParcelablePi(extras, Notification.EXTRA_DECLINE_INTENT)
        } else null
        val foundHangup: PendingIntent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            extractParcelablePi(extras, Notification.EXTRA_HANG_UP_INTENT)
        } else null

        val actions = sbn.notification.actions
        if (actions != null) {
            for (action in actions) {
                if (!action.remoteInputs.isNullOrEmpty()) {
                    replyActions[sbn.key] = action
                    canReply = true
                }
                val cap = action.title?.toString()?.trim()?.lowercase().orEmpty()
                if (cap in listOf("answer", "accept", "pick up", "receive", "reply with", "join")
                    || (cap.contains("answer") && !cap.contains("decline"))
                    || (cap.contains("accept") && !cap.contains("decline"))
                ) {
                    if (foundAnswer == null) foundAnswer = action.actionIntent
                } else if (cap in listOf("decline", "reject", "hang up", "end call", "end", "dismiss", "cancel", "ignore")
                    || cap.contains("decline") || cap.contains("hang up") || cap.contains("end call")
                ) {
                    if (foundDecline == null || cap != "dismiss")
                        foundDecline = action.actionIntent
                }
            }
        }

        val hasActionableCallControls = foundAnswer != null || foundDecline != null || foundHangup != null
        val isCallNotif = sbn.notification.category == Notification.CATEGORY_CALL ||
            (foundAnswer != null && foundDecline != null)
        // Ignore secondary helper notifications (like Samsung "Call transcript" from Call Services)
        // that have CATEGORY_CALL but no answer/decline/hangup controls.
        if (isCallNotif && hasActionableCallControls) {
            activeCallKey = sbn.key
            callAnswerIntent = foundAnswer
            callDeclineIntent = foundDecline
            callHangupIntent = foundHangup
            activeCallIsRinging = foundAnswer != null
            val callState = if (foundAnswer != null) "ringing" else "offhook"
            val personName = extractCallPersonName(extras)
            val callerLabel = personName.ifEmpty { title }
            val who = if (callerLabel.isNotEmpty()) "$callerLabel ($appLabel)" else appLabel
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
            clearActiveCall()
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
