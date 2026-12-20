package com.skyfall.agent.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.skyfall.agent.R

/** The Approve / Deny notification shown while the gate waits on the user. */
object ConfirmNotifier {

    private const val CHANNEL = "confirm"
    private const val NOTIFICATION_ID = 1001

    const val ACTION_APPROVE = "com.skyfall.agent.APPROVE"
    const val ACTION_DENY = "com.skyfall.agent.DENY"

    fun post(context: Context, reason: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Confirmations", NotificationManager.IMPORTANCE_HIGH)
            )
        }

        fun action(action: String, label: String, requestCode: Int): NotificationCompat.Action {
            val intent = PendingIntent.getBroadcast(
                context, requestCode,
                Intent(context, ConfirmReceiver::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Action.Builder(0, label, intent).build()
        }

        val notification: Notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_settings)
            .setContentTitle("Skyfall needs approval")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText("Approve? $reason"))
            .setOngoing(true)
            .setAutoCancel(false)
            .addAction(action(ACTION_APPROVE, "Approve", 2))
            .addAction(action(ACTION_DENY, "Deny", 3))
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }
}

class ConfirmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AgentRuntime.answerConfirm(intent.action == ConfirmNotifier.ACTION_APPROVE)
        ConfirmNotifier.cancel(context)
    }
}

class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AgentRuntime.stop()
        ConfirmNotifier.cancel(context)
        AgentService.stop(context)
    }

    companion object {
        const val ACTION_STOP = "com.skyfall.agent.STOP"
    }
}
