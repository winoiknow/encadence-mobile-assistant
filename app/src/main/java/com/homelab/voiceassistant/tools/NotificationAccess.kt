package com.homelab.voiceassistant.tools

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/**
 * Lets the assistant read the notifications that are showing, and answer messages in them, when asked. It
 * runs only if the user turned on notification access in Android's settings. Nothing is watched or kept:
 * the notifications are looked up at the moment of the request.
 */
class NotificationAccess : NotificationListenerService() {

    override fun onListenerConnected() { current = this }
    override fun onListenerDisconnected() { if (current === this) current = null }
    override fun onDestroy() { if (current === this) current = null; super.onDestroy() }

    internal class Item(val id: String, val app: String, val title: String, val text: String, val reply: Notification.Action?)

    /** What is showing now, newest first, without things like music players and downloads. */
    internal fun items(): List<Item> {
        val all = activeNotifications.orEmpty().filter { it.packageName != packageName && !it.isOngoing }
        val grouped = all.filterNot(::isSummary).map { it.groupKey }.toSet()
        return all.filterNot { isSummary(it) && it.groupKey in grouped } // its parts say the same
            .sortedByDescending { it.postTime }
            .map(::item)
            .filter { it.title.isNotEmpty() || it.text.isNotEmpty() }
    }

    private fun isSummary(n: StatusBarNotification) = n.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0

    private fun item(sbn: StatusBarNotification): Item {
        val n = sbn.notification
        val x = n.extras
        val chat = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val messages = chat?.messages?.takeLast(MAX_MESSAGES)?.mapNotNull { m ->
            m.text?.let { "${m.person?.name ?: "the user"}: $it" }
        }.orEmpty()
        val title = (chat?.conversationTitle ?: x.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty().trim()
        val text = when {
            messages.isNotEmpty() -> messages.joinToString("\n")
            else -> (x.getCharSequence(Notification.EXTRA_BIG_TEXT)?.takeIf { it.isNotBlank() }
                ?: x.getCharSequence(Notification.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                ?: x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n"))?.toString().orEmpty().trim()
        }
        val reply = n.actions.orEmpty().filter { a -> a.actionIntent != null && a.remoteInputs.orEmpty().any { it.allowFreeFormInput } }
            .let { open -> open.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY } ?: open.firstOrNull() }
        val hidden = Requests.hasSignInCode("$title\n$text")
        return Item(
            Requests.notificationId(sbn.key, title), appName(sbn.packageName), title.take(MAX_TITLE),
            if (hidden) "(hidden: it looks like a sign-in code)" else text.takeLast(MAX_TEXT), reply,
        )
    }

    private fun appName(name: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        name
    }

    companion object {
        private const val MAX_MESSAGES = 5
        private const val MAX_TITLE = 150
        private const val MAX_TEXT = 700

        @Volatile internal var current: NotificationAccess? = null; private set

        fun component(context: Context) = ComponentName(context, NotificationAccess::class.java)

        fun allowed(context: Context): Boolean = context.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(component(context)) == true

        /** Put [text] into a notification's reply field and send it, as if typed there. */
        internal fun send(context: Context, action: Notification.Action, text: String) {
            val inputs = action.remoteInputs
            val answers = Bundle().apply { inputs.filter { it.allowFreeFormInput }.forEach { putCharSequence(it.resultKey, text) } }
            val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            RemoteInput.addResultsToIntent(inputs, intent, answers)
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
            action.actionIntent.send(context, 0, intent)
        }
    }
}
