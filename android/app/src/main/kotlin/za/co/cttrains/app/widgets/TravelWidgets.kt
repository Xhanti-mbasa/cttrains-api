package za.co.cttrains.app.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.content.Intent
import android.widget.RemoteViews
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import za.co.cttrains.app.BuildConfig
import za.co.cttrains.app.MainActivity
import za.co.cttrains.app.R
import za.co.cttrains.app.SmartCardsModel
import za.co.cttrains.app.data.FeatureStore
import za.co.cttrains.app.data.LocalTransitStore
import za.co.cttrains.app.ui.lab.LabColors
import za.co.cttrains.app.ui.lab.LabDark
import za.co.cttrains.app.ui.lab.LabLight
import za.co.cttrains.core.*

open class TravelWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        TravelWidgets.enqueue(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        TravelWidgets.enqueue(context)
    }
}

class SmartCardsWidgetProvider : TravelWidgetProvider()
class NextTripWidgetProvider : TravelWidgetProvider()

class TravelWidgetWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        TravelWidgets.update(applicationContext)
        Result.success()
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        Result.retry()
    }
}

object TravelWidgets {
    private val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(CapeTownZone)
    private val dateTime = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm").withZone(CapeTownZone)

    fun enqueue(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val installed = manager.getAppWidgetIds(ComponentName(context, SmartCardsWidgetProvider::class.java)).isNotEmpty() ||
            manager.getAppWidgetIds(ComponentName(context, NextTripWidgetProvider::class.java)).isNotEmpty()
        if (!installed) return
        WorkManager.getInstance(context).enqueueUniqueWork("travel-widgets", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<TravelWidgetWorker>().build())
    }

    suspend fun snapshot(store: LocalTransitStore): SmartCardsSnapshot? =
        store.readLocal(SmartCardsModel.SNAPSHOT_KEY)?.takeIf { it.isNotBlank() }?.let {
            runCatching { TripFiles.json.decodeFromString<SmartCardsSnapshot>(it) }.getOrNull()
        }

    fun pin(context: Context, smart: Boolean): Boolean {
        val manager = AppWidgetManager.getInstance(context)
        if (!manager.isRequestPinAppWidgetSupported) return false
        return manager.requestPinAppWidget(ComponentName(context,
            if (smart) SmartCardsWidgetProvider::class.java else NextTripWidgetProvider::class.java), null, null)
    }

    suspend fun update(context: Context) {
        val featureStore = FeatureStore(context)
        val store = featureStore.store
        store.initialize()
        val preferences = store.preferences.first()
        val palette = if (BuildConfig.EXPERIMENTAL_EDITION) {
            val dark = when (preferences.theme) {
                "Dark" -> true
                "Light" -> false
                else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            }
            if (dark) LabDark else LabLight
        } else null
        val extras = featureStore.extras()
        val beta = extras.beta
        val now = System.currentTimeMillis()
        val snapshot = snapshot(store)?.takeIf {
            it.profileId == preferences.profileId && it.locationAt in (now - SmartCards.WIDGET_MAX_AGE)..(now + 30_000) &&
                it.updatedAt in (now - SmartCards.WIDGET_MAX_AGE)..(now + 30_000)
        }
        val cards = snapshot?.cards.orEmpty().filter { it.sourceId == preferences.sourceId }
            .let { SmartCards.rank(it, now) }
        val next = SmartCards.nextTrip(store.journeys.first().filter { it.profileId == preferences.profileId }, now)
        val manager = AppWidgetManager.getInstance(context)
        for (smart in listOf(true, false)) {
            val provider = if (smart) SmartCardsWidgetProvider::class.java else NextTripWidgetProvider::class.java
            for (id in manager.getAppWidgetIds(ComponentName(context, provider))) {
                val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, if (smart) 300 else 160)
                val views = RemoteViews(context.packageName, R.layout.travel_widget)
                if (palette != null) applyLabPalette(views, palette)
                views.setTextViewText(R.id.widget_title, if (smart) "Smart Cards" else "Next trip")
                val fontScale = context.resources.configuration.fontScale.coerceAtLeast(1f)
                val compact = height / fontScale < 180
                val inset = ((if(compact) 6 else 12) * context.resources.displayMetrics.density).toInt()
                views.setViewPadding(R.id.widget_root,inset,inset,inset,inset)
                views.setViewVisibility(R.id.widget_badge, if(height / fontScale < 240) View.GONE else View.VISIBLE)
                views.setViewVisibility(R.id.widget_updated, if(height / fontScale < 200) View.GONE else View.VISIBLE)
                views.removeAllViews(R.id.widget_rows)
                val needsSettings = !beta.appWidgets || (smart && !beta.smartCards)
                val open = intent(context, id, "open").putExtra("widget_settings", needsSettings)
                views.setOnClickPendingIntent(R.id.widget_root, pending(context, id, "open", open))
                val refresh = intent(context, id, "refresh").putExtra("smart_refresh", smart && !needsSettings).putExtra("journeys", !smart && !needsSettings)
                    .putExtra("widget_settings", needsSettings)
                views.setOnClickPendingIntent(R.id.widget_refresh, pending(context, id, "refresh", refresh))
                views.setTextViewText(R.id.widget_refresh, if (needsSettings) "Enable in Settings" else if (smart) "Refresh nearby rides  →" else "Open journeys  →")
                views.setViewVisibility(R.id.widget_refresh, View.VISIBLE)
                views.setTextViewText(R.id.widget_updated, if (smart) "Location stays on this device" else "Saved journeys · scheduled times")
                fun addRow(title: String, subtitle: String, action: PendingIntent?=null) = row(context,views,title,subtitle,action,compact,palette)
                when {
                    !beta.appWidgets -> addRow("App widgets are off", "Enable experimental app widgets in Settings.")
                    smart && !beta.smartCards -> addRow("Smart Cards are off", "Turn on Smart Cards in Settings.")
                    smart && cards.isEmpty() -> {
                        val hasDestination = extras.spots.any { it.tag.equals("home",true) || it.name.equals("home",true) } || preferences.routes.isNotEmpty()
                        addRow(if(hasDestination) "Ready for your next ride" else "Your next ride starts here",
                            if(hasDestination) "Refresh your location to check reachable departures." else "Set Home in My profile, then refresh nearby rides.")
                    }
                    smart -> {
                        val count = ((height - 120 * fontScale) / (72 * fontScale)).toInt().coerceIn(1, 3)
                        cards.take(count).forEachIndexed { index, card ->
                            val action = intent(context, id, "card-$index")
                            if (palette == null) action.putExtra("smart_refresh", true)
                            else action.putExtra("widget_plan_from", card.query.from).putExtra("widget_plan_to", card.query.to)
                            addRow("${card.query.from} → ${card.destinationLabel}",
                                "Dep ${card.journey.departure} · ETA ${card.journey.arrival} · ${card.accessMinutes} min walk",
                                pending(context, id, "card-$index", action))
                        }
                        views.setTextViewText(R.id.widget_updated,
                            "Location ${clock.format(Instant.ofEpochMilli(snapshot!!.locationAt))} · scheduled ETA")
                    }
                    next == null -> addRow("No upcoming journey", "Save a journey in CT Trains to show it here.")
                    else -> {
                        val action = intent(context, id, "journey").putExtra("journey_id", next.id)
                        addRow("${next.query.from} → ${next.query.to}",
                            "${dateTime.format(Instant.ofEpochMilli(next.departureAt))} · arrival ${next.journey.arrival}",
                            pending(context, id, "journey", action))
                    }
                }
                manager.updateAppWidget(id, views)
            }
        }
    }

    private fun applyLabPalette(views: RemoteViews, palette: LabColors) {
        views.setInt(R.id.widget_root, "setBackgroundResource",
            if (palette.dark) R.drawable.widget_lab_background_dark else R.drawable.widget_lab_background_light)
        views.setInt(R.id.widget_refresh, "setBackgroundResource",
            if (palette.dark) R.drawable.widget_lab_action_dark else R.drawable.widget_lab_action_light)
        listOf(R.id.widget_title, R.id.widget_refresh).forEach { views.setTextColor(it, palette.ink.toArgb()) }
        listOf(R.id.widget_badge, R.id.widget_updated, R.id.widget_clock).forEach { views.setTextColor(it, palette.muted.toArgb()) }
        views.setTextViewText(R.id.widget_badge, "CT TRAINS LAB")
    }

    private fun row(context: Context, views: RemoteViews, title: String, subtitle: String, action: PendingIntent?, compact: Boolean, palette: LabColors?) {
        val child = RemoteViews(context.packageName, R.layout.travel_widget_row)
        if (palette != null) {
            child.setTextColor(R.id.widget_row_title, palette.ink.toArgb())
            child.setTextColor(R.id.widget_row_subtitle, palette.muted.toArgb())
        }
        child.setTextViewText(R.id.widget_row_title, title)
        child.setTextViewText(R.id.widget_row_subtitle, subtitle)
        child.setViewVisibility(R.id.widget_row_subtitle,if(compact) View.GONE else View.VISIBLE)
        if(compact) {
            val density=context.resources.displayMetrics.density
            child.setViewPadding(R.id.widget_row_root,0,(4*density).toInt(),0,(4*density).toInt())
            child.setInt(R.id.widget_row_root,"setMinimumHeight",(48*density).toInt())
        }
        if (action != null) child.setOnClickPendingIntent(R.id.widget_row_root, action)
        views.addView(R.id.widget_rows, child)
    }

    private fun intent(context: Context, id: Int, action: String) = Intent(context, MainActivity::class.java)
        .setData(Uri.Builder().scheme("cttrains").authority("widget").appendPath(id.toString()).appendPath(action).build())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun pending(context: Context, id: Int, action: String, intent: Intent): PendingIntent =
        PendingIntent.getActivity(context, "$id:$action".hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}
