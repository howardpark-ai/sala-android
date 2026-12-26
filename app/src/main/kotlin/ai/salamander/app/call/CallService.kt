package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.Logs
import ai.salamander.app.core.Words
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat

/** The foreground service (phone call and microphone) that owns the test call while the screen is off. */
class CallService : Service() {
    private var call: TestCall? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> begin()
            ACTION_END -> {
                val running = call
                if (running != null) running.requestEnd(intent.getStringExtra(EXTRA_BY) ?: Words.of(R.string.word_app)) else stopSelf()
            }
            else -> if (call == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        if (call != null) return
        try {
            goForeground()
            val created = TestCall(this)
            call = created // kept before start, so that a failing start is still finished and its log closed
            created.start()
        } catch (e: Exception) {
            Log.e(TAG, "the call could not start", e)
            Toast.makeText(this, R.string.start_failed, Toast.LENGTH_LONG).show()
            call?.finish(Words.of(R.string.start_failed_reason))
            callEnded()
        }
    }

    /** Posts the call notification and keeps the service in the foreground; posted again once the phone's call system has the call. */
    fun goForeground() {
        val types = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), types)
    }

    fun callEnded() {
        call = null
        CallHub.update(CallState.IDLE, null)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        call?.finish(Words.of(R.string.service_ended))
        call = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_call), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
            },
        )
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val hangUp = PendingIntent.getService(
            this,
            1,
            endIntent(this, Words.of(R.string.by_notification_button)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val caller = Person.Builder().setName(getString(R.string.caller_name)).setImportant(true).build()
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_call)
            .setContentIntent(open)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(caller, hangUp))
            .addPerson(caller)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val TAG = Logs.CALL
        private const val CHANNEL = "call"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_START = "hp.ops.calltest.START"
        private const val ACTION_END = "hp.ops.calltest.END"
        private const val EXTRA_BY = "by"

        fun startIntent(context: Context) = Intent(context, CallService::class.java).setAction(ACTION_START)

        fun endIntent(context: Context, by: String) =
            Intent(context, CallService::class.java).setAction(ACTION_END).putExtra(EXTRA_BY, by)
    }
}
