package za.co.cttrains.app.scheduling

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import za.co.cttrains.app.MainActivity
import za.co.cttrains.app.R
import za.co.cttrains.app.PlannerOption
import za.co.cttrains.app.data.LocalTransitStore
import za.co.cttrains.core.BusStopReminder
import za.co.cttrains.core.CapeTownZone
import za.co.cttrains.core.WalkEndpoint
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

object BusStopReminders {
    internal const val NOTIFICATION = 1923
    internal const val TAG = "penelope-bus-stop"
    internal const val CHANNEL = "penelope-bus-stop-reminders"
    private const val KEY = "penelope-bus-stop-alerts"
    private val changes = Mutex()
    private val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(CapeTownZone)
    internal fun time(at: Long): String = clock.format(Instant.ofEpochMilli(at))

    fun afternoon(options: List<PlannerOption>, from: WalkEndpoint, now: Long): List<BusStopReminder> =
        options.mapNotNull { option ->
            val timing = option.busTiming ?: return@mapNotNull null
            if (timing.boardingAt <= now || Instant.ofEpochMilli(timing.boardingAt).atZone(CapeTownZone).hour < 15) return@mapNotNull null
            val walk = if (from.point == timing.board.point) 0 else option.walks.firstOrNull { it.from == from && it.to == timing.board }?.minutes
            BusStopReminder(timing.boardingAt, timing.board.label, walk).takeIf { (it.leaveAt ?: it.readyAt) > now }
        }.distinctBy { it.boardingAt to it.stop }.sortedBy { it.boardingAt }.take(64)

    fun activeUntil(context: Context) = LocalTransitStore.get(context).observeLocal(KEY)
        .map { it?.substringAfter(':', "")?.toLongOrNull() ?: 0L }

    suspend fun arm(context: Context, departures: List<BusStopReminder>): Int = changes.withLock {
        val now = System.currentTimeMillis()
        val pending = departures.filter { (it.leaveAt ?: it.readyAt) > now }
        if (pending.isEmpty() || !notificationsAllowed(context)) return@withLock 0
        val store = LocalTransitStore.get(context)
        val id = UUID.randomUUID().toString()
        val previous = store.readLocal(KEY)
        store.writeLocal(KEY, "$id:${pending.maxOf { it.boardingAt }}")
        val work = WorkManager.getInstance(context)
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        val items = pending.map { item ->
            OneTimeWorkRequestBuilder<BusStopReminderWorker>()
                .setInputData(workDataOf("sequence" to id, "board" to item.boardingAt, "stop" to item.stop,
                    "walk" to (item.walkMinutes ?: -1)))
                .setInitialDelay((item.checkAt - now).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .addTag(id).addTag(TAG).build()
        }
        try {
            withContext(Dispatchers.IO) { work.enqueue(items).result.get(10, TimeUnit.SECONDS) }
        } catch (error: Exception) {
            store.writeLocal(KEY, previous.orEmpty())
            work.cancelAllWorkByTag(id)
            throw error
        }
        previous?.substringBefore(':')?.takeIf(String::isNotBlank)?.let { work.cancelAllWorkByTag(it) }
        items.size
    }

    internal suspend fun active(context: Context, id: String): Boolean =
        LocalTransitStore.get(context).readLocal(KEY)?.substringBefore(':') == id

    suspend fun stop(context: Context, id: String? = null): Unit = changes.withLock {
        val store = LocalTransitStore.get(context)
        val current = store.readLocal(KEY)?.substringBefore(':')?.takeIf(String::isNotBlank) ?: return@withLock
        if (id != null && current != id) return@withLock
        store.writeLocal(KEY, "")
        WorkManager.getInstance(context).cancelAllWorkByTag(current)
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
    }
}

class BusStopReminderWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val sequence = inputData.getString("sequence") ?: return Result.success()
        if (!BusStopReminders.active(c, sequence) || !notificationsAllowed(c)) return Result.success()
        val item = BusStopReminder(inputData.getLong("board", 0), inputData.getString("stop").orEmpty(),
            inputData.getInt("walk", -1).takeIf { it >= 0 })
        if ((item.leaveAt ?: item.readyAt) <= System.currentTimeMillis()) return Result.success()
        val manager = c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(BusStopReminders.CHANNEL, "Penelope bus stop reminders", NotificationManager.IMPORTANCE_DEFAULT))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        fun action(name: String) = PendingIntent.getBroadcast(c, item.boardingAt.hashCode(),
            Intent(c, BusStopReminderActions::class.java).setAction(name).setData(Uri.parse("cttrains://bus-reminder/$sequence/${item.boardingAt}"))
                .putExtra("sequence", sequence), flags)
        val open = PendingIntent.getActivity(c, BusStopReminders.NOTIFICATION,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val detail = buildString {
            append("At ${item.stop} about ${BusStopReminders.time(item.boardingAt)}. ")
            append("Be at the stop by ${BusStopReminders.time(item.readyAt)}.")
            item.leaveAt?.let { if (it < item.readyAt) append(" Leave by ${BusStopReminders.time(it)}.") }
        }
        if (!BusStopReminders.active(c, sequence)) return Result.success()
        try {
            manager.notify(BusStopReminders.NOTIFICATION, NotificationCompat.Builder(c, BusStopReminders.CHANNEL)
                .setSmallIcon(R.drawable.ic_train).setContentTitle("Next bus · ${BusStopReminders.time(item.boardingAt)}")
                .setContentText(detail).setStyle(NotificationCompat.BigTextStyle().bigText(detail))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true)
                .setTimeoutAfter(item.boardingAt - System.currentTimeMillis())
                .addAction(0, "Remind me later", action("bus-next"))
                .addAction(0, "Stop reminders", action("bus-stop")).build())
        } catch (_: SecurityException) { }
        return Result.success()
    }
}

class BusStopReminderActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("sequence") ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (intent.action == "bus-stop") BusStopReminders.stop(context, id)
                if (intent.action == "bus-next" && BusStopReminders.active(context, id)) {
                    context.getSystemService(NotificationManager::class.java).cancel(BusStopReminders.NOTIFICATION)
                }
            } finally { pending.finish() }
        }
    }
}
