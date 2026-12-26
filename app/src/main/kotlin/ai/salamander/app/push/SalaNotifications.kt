package ai.salamander.app.push

import ai.salamander.app.R
import ai.salamander.app.screen.SalaActivity
import ai.salamander.app.screen.SalaLogic
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat

/** Shows a [SalaNotice]. A tap opens the app at the notice's page, or the browser for a page on another site. */
object SalaNotifications {
    private const val CHANNEL = "sala-messages"
    private const val ID = 2 // with the notice's tag; the call's notification is 1, without a tag

    /** True when Android shows this app's notifications (the permission is granted and they are not switched off in settings). */
    fun allowed(context: Context): Boolean = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    /** True when one of [show]'s notices is on the phone now. */
    fun anyShown(context: Context): Boolean = context.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == ID }

    /** Takes the notice with [tag] off the phone; nothing happens when it is not there. */
    fun close(context: Context, tag: String) = context.getSystemService(NotificationManager::class.java).cancel(tag, ID)

    fun show(context: Context, notice: SalaNotice) {
        if (!allowed(context)) {
            SalaPush.note("not shown: Android blocks this app's notifications")
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH),
        )
        val tap = if (SalaLogic.staysInApp(notice.url)) {
            Intent(context, SalaActivity::class.java).putExtra(SalaActivity.EXTRA_OPEN, notice.url)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(notice.url))
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // one pending intent per tag, so one notification's tap never carries another's address
        val pending = PendingIntent.getActivity(
            context, notice.tag.hashCode(), tap, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            notice.tag, ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(notice.title)
                .setContentText(notice.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(notice.body))
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setSilent(notice.silent)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build(),
        )
        SalaPush.note("notification shown")
    }
}
