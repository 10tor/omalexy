package com.omalexy.companion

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

class OmalexyNotificationListener : NotificationListenerService() {

    companion object {
        private val replyActions = ConcurrentHashMap<String, Notification.Action>()
        private val recentSignatures = ConcurrentHashMap<String, Pair<String, Long>>()
        private val appLabelCache = ConcurrentHashMap<String, String>()
        @Volatile
        var isListenerConnected: Boolean = false
            private set
        @Volatile
        private var listenerRef: OmalexyNotificationListener? = null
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
        if (activeCallKey != null) {
            LinkService.instance?.sendPacket(
                JSONObject()
                    .put("type", "call.event")
                    .put("state", "idle")
                    .put("number", "")
                    .put("displayName", "")
                    .put("canAnswer", false)
            )
        }
        clearActiveCall()
        replyActions.clear()
        recentSignatures.clear()
        appLabelCache.clear()
        super.onListenerDisconnected()
    }

    private fun resolveAppLabel(packageName: String): String {
        appLabelCache[packageName]?.let { return it }
        val label = try {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        } catch (_: Exception) {
            packageName
        }
        if (appLabelCache.size >= 256) appLabelCache.clear()
        appLabelCache[packageName] = label
        return label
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
        val notif = sbn.notification
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notif.flags and Notification.FLAG_LOCAL_ONLY) != 0) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        // Fast-path filter noisy/system notifications before expensive PackageManager IPC.
        val isOngoing = (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
        val noisyCategory = notif.category == Notification.CATEGORY_TRANSPORT ||
            notif.category == Notification.CATEGORY_PROGRESS ||
            notif.category == Notification.CATEGORY_SERVICE ||
            notif.category == Notification.CATEGORY_SYSTEM
        val noisyPackage = sbn.packageName == "android" || sbn.packageName == "com.android.systemui"
        if (notif.category != Notification.CATEGORY_CALL) {
            if (noisyPackage || noisyCategory) return
            if (isOngoing && notif.actions.isNullOrEmpty()) return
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

        val actions = notif.actions
        val isCallCategory = notif.category == Notification.CATEGORY_CALL
        if (actions != null) {
            for (action in actions) {
                if (!action.remoteInputs.isNullOrEmpty()) {
                    replyActions[sbn.key] = action
                    canReply = true
                }
                if (isCallCategory) {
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
        }

        val hasActionableCallControls = foundAnswer != null || foundDecline != null || foundHangup != null
        // Ignore secondary helper notifications (like Samsung "Call transcript" from Call Services)
        // that have CATEGORY_CALL but no answer/decline/hangup controls.
        if (isCallCategory && hasActionableCallControls) {
            activeCallKey = sbn.key
            callAnswerIntent = foundAnswer
            callDeclineIntent = foundDecline
            callHangupIntent = foundHangup
            activeCallIsRinging = foundAnswer != null
            val callState = if (foundAnswer != null) "ringing" else "offhook"
            val personName = extractCallPersonName(extras)
            val callerLabel = personName.ifEmpty { title }
            val appLabel = resolveAppLabel(sbn.packageName)
            val who = if (callerLabel.isNotEmpty()) "$callerLabel ($appLabel)" else appLabel
            LinkService.instance?.sendPacket(
                JSONObject()
                    .put("type", "call.event")
                    .put("state", callState)
                    .put("number", "")
                    .put("displayName", who)
                    .put("canAnswer", foundAnswer != null)
            )
            return
        }

        // Filter remaining ongoing/system notifications that were allowed through above
        // solely to reach action-based call detection.
        if (isOngoing || noisyCategory || noisyPackage) return

        // Deduplicate rapid identical updates for the same notification key
        val sig = "$title\u0000$text"
        val now = System.currentTimeMillis()
        val prev = recentSignatures[sbn.key]
        if (prev != null && prev.first == sig && now - prev.second < 10_000L) return
        recentSignatures[sbn.key] = Pair(sig, now)

        val appLabel = resolveAppLabel(sbn.packageName)
        LinkService.instance?.sendPacket(
            JSONObject()
                .put("type", "notification.push")
                .put("key", sbn.key)
                .put("app", appLabel)
                .put("title", title)
                .put("text", text)
                .put("canReply", canReply)
        )

        PhoneHelpers.extractOtpCode("$title $text")?.let { code ->
            LinkService.instance?.sendPacket(
                JSONObject()
                    .put("type", "otp.push")
                    .put("code", code)
                    .put("sender", title)
                    .put("app", appLabel)
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        replyActions.remove(sbn.key)
        recentSignatures.remove(sbn.key)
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
