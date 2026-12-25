package dev.aidashboard

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.aidashboard.data.AppEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.TimeUnit

/** Текст уведомления о непрочитанных событиях; [event] — что открыть, null — весь список. */
data class Notice(val title: String, val lines: List<String>, val event: String?)

/** Одно уведомление на все непрочитанные события, чтобы не засыпать шторку. */
fun noticeFor(unread: List<AppEvent>): Notice? = when (unread.size) {
    0 -> null
    1 -> unread.single().let { Notice(it.title, listOf(it.text), it.id) }
    else -> Notice("Новых событий: ${unread.size}", unread.take(MAX_LINES).map { "${it.title}: ${it.text}" }, null)
}

private const val MAX_LINES = 6

/** Проверка изменений, пока приложение закрыто. Выключена, пока пользователь её не включит. */
class Notifications(private val context: Context) {
    private val prefs = context.getSharedPreferences("notifications", Context.MODE_PRIVATE)
    private val manager = NotificationManagerCompat.from(context)
    private val _enabled = MutableStateFlow(prefs.getBoolean(ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled

    /** Уведомления можно запретить и позже: для приложения целиком или только для этого канала. */
    fun allowed(): Boolean {
        createChannel()
        val channel = manager.getNotificationChannel(CHANNEL)
        return manager.areNotificationsEnabled() && channel?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(ENABLED, value).apply()
        _enabled.value = value
        if (value) schedule() else cancel()
    }

    /** Вызывается при запуске: после «Остановить» в настройках Android проверка сама не возобновится. */
    fun resume() {
        if (_enabled.value) schedule()
    }

    fun clear() = manager.cancelAll()

    fun showEvents(unread: List<AppEvent>) {
        val notice = noticeFor(unread) ?: return
        val style = if (notice.lines.size == 1) {
            NotificationCompat.BigTextStyle().bigText(notice.lines.single())
        } else {
            NotificationCompat.InboxStyle().also { style -> notice.lines.forEach(style::addLine) }
        }
        val builder = builder(EVENTS_ID, notice.title, notice.lines.first(), MainActivity.eventIntent(context, notice.event)).setStyle(style)
        show(EVENTS_ID, builder, "Новых событий: ${unread.size}")
    }

    /** Без этого проверка просто замолчала бы после истечения сессии. */
    fun showExpired(names: List<String>) {
        if (names.isEmpty()) return
        val text = "Войдите снова, чтобы получать уведомления"
        show(EXPIRED_ID, builder(EXPIRED_ID, "Сессия истекла: ${names.joinToString()}", text, MainActivity.eventIntent(context, null)), text)
    }

    private fun builder(id: Int, title: String, text: String, intent: Intent) =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(
                // Свой номер у каждого уведомления: иначе второе заменило бы действие первого.
                PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )

    // allowed() проверяет и разрешение POST_NOTIFICATIONS.
    @SuppressLint("MissingPermission")
    private fun show(id: Int, builder: NotificationCompat.Builder, publicText: String) {
        if (!allowed()) return
        // На заблокированном экране названий задач и MR не видно.
        val public: Notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(publicText)
            .build()
        manager.notify(id, builder.setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public).build())
    }

    private fun createChannel() = manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "События Harness и GitLab", NotificationManager.IMPORTANCE_DEFAULT),
    )

    private fun schedule() {
        val request = PeriodicWorkRequestBuilder<EventsWorker>(PERIOD_MINUTES, TimeUnit.MINUTES)
            .setInitialDelay(PERIOD_MINUTES, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        clear()
    }

    private companion object {
        const val ENABLED = "enabled"
        const val CHANNEL = "events"
        const val WORK = "events"
        const val EVENTS_ID = 1
        const val EXPIRED_ID = 2

        /** Чаще Android не разрешает. */
        const val PERIOD_MINUTES = 15L
    }
}

class EventsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as App
        // Открытое приложение проверяет само и чаще.
        if (app.visible) return Result.success()
        val harness = app.repository.session.value != null
        val gitLab = app.gitLab.session.value != null
        if (!harness && !gitLab) return Result.success()
        val found = app.events.check()
        // Пока шла проверка, приложение могли открыть: события видны в нём.
        if (app.visible) return Result.success()
        if (found.isNotEmpty()) app.notifications.showEvents(app.events.state.value.events.filter { !it.read })
        app.notifications.showExpired(
            listOfNotNull(
                "Harness".takeIf { harness && app.repository.sessionExpired },
                "GitLab".takeIf { gitLab && app.gitLab.tokenRejected },
            ),
        )
        // Сбой сети не повторяется отдельно: следующая проверка сравнит всё заново.
        return Result.success()
    }
}
