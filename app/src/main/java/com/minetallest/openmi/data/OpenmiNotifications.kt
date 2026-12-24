package com.minetallest.openmi.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.minetallest.openmi.OpenmiActivity
import com.minetallest.openmi.R

/** Posts Android system notifications for incoming admin global & direct alerts. */
object OpenmiNotifications {
    private const val CHANNEL_ID = "openmi_alerts_channel"
    private const val CHANNEL_NAME = "Openmi Alerts"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Announcements and direct notifications from Openmi"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    fun show(context: Context, item: AppNotification) {
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val tapIntent = if (isSafeActionUrl(item.actionUrl)) {
            Intent(Intent.ACTION_VIEW, Uri.parse(item.actionUrl.trim())).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        } else {
            Intent(context, OpenmiActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        }

        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(context, item.id.hashCode(), tapIntent, piFlags)

        val priority = when (item.severity) {
            "critical" -> NotificationCompat.PRIORITY_MAX
            "warning" -> NotificationCompat.PRIORITY_HIGH
            else -> NotificationCompat.PRIORITY_DEFAULT
        }

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_openmi)
            .setContentTitle(item.title)
            .setContentText(item.body.ifBlank { if (item.isGlobal) "Openmi Broadcast" else "Direct message from Openmi" })
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(item.body.ifBlank { item.title }),
            )
            .setPriority(priority)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching { nm.notify(item.id.hashCode(), notif) }
    }

    fun showAgentCompleted(
        context: Context,
        conversationId: String,
        title: String,
        preview: String,
        isError: Boolean,
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val tapIntent = Intent(context, OpenmiActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(context, AGENT_DONE_NOTIF_ID, tapIntent, piFlags)

        val heading = if (isError) "Openmi paused on an error" else "Openmi finished · ${title.take(36)}"
        val body = preview.ifBlank { if (isError) "Tap to review the error." else "Tap to view the AI response." }

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_openmi)
            .setContentTitle(heading)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching { nm.notify(AGENT_DONE_NOTIF_ID, notif) }
    }

    fun showAgentApprovalNeeded(
        context: Context,
        conversationId: String,
        command: String,
        reason: String,
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val tapIntent = Intent(context, OpenmiActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(context, AGENT_APPROVAL_NOTIF_ID, tapIntent, piFlags)

        val body = "${reason.ifBlank { "Command requires approval" }}: ${command.take(120)}"
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_openmi)
            .setContentTitle("Openmi needs approval")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching { nm.notify(AGENT_APPROVAL_NOTIF_ID, notif) }
    }

    fun showAgentQuestionNeeded(
        context: Context,
        conversationId: String,
        question: String,
        options: List<String> = emptyList(),
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val tapIntent = Intent(context, OpenmiActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(context, AGENT_QUESTION_NOTIF_ID, tapIntent, piFlags)

        val cleanQuestion = question.trim().ifBlank { "Tap to answer Openmi's question." }
        val expandedText = if (options.isNotEmpty()) {
            "$cleanQuestion\n\nOptions: ${options.joinToString(" · ")}"
        } else {
            cleanQuestion
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_openmi)
            .setContentTitle("Openmi has a question")
            .setContentText(cleanQuestion.take(140))
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching { nm.notify(AGENT_QUESTION_NOTIF_ID, notif) }
    }

    fun cancelAgentQuestionNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(AGENT_QUESTION_NOTIF_ID) }
    }

    private fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isSafeActionUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("https://", ignoreCase = true) && trimmed.length > "https://".length
    }

    const val EXTRA_CONVERSATION_ID = "com.minetallest.openmi.extra.CONVERSATION_ID"
    private const val AGENT_DONE_NOTIF_ID = 4210
    private const val AGENT_APPROVAL_NOTIF_ID = 4211
    private const val AGENT_QUESTION_NOTIF_ID = 4212
}
