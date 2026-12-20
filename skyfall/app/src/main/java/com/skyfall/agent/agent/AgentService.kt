package com.skyfall.agent.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.skyfall.agent.R

/**
 * Foreground service that keeps the agent loop alive while the user is in
 * another app. The loop itself lives in [AgentRuntime].
 */
class AgentService : android.app.Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Agent", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val stopIntent = PendingIntent.getBroadcast(
            this, 1,
            Intent(this, StopReceiver::class.java).setAction(StopReceiver.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_send)
            .setContentTitle("Skyfall is running")
            .setContentText("Tap to stop the current task")
            .setContentIntent(stopIntent)
            .setOngoing(true)
            .addAction(R.drawable.ic_stop, getString(R.string.stop), stopIntent)
            .build()

        // type "specialUse" is declared in the manifest; startForeground must
        // land within the 5s budget after startService from the background.
        startForeground(NOTIFICATION_ID, notification)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "agent"
        private const val NOTIFICATION_ID = 1000

        fun start(context: Context) {
            val intent = Intent(context, AgentService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AgentService::class.java))
        }
    }
}
