@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package za.co.cttrains.app.ui.lab

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import za.co.cttrains.app.scheduling.BusStopReminders
import za.co.cttrains.app.scheduling.notificationsAllowed
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import za.co.cttrains.app.ExtraLeg
import za.co.cttrains.app.FeatureState
import za.co.cttrains.app.FeatureViewModel
import za.co.cttrains.app.JourneyPlannerModel
import za.co.cttrains.app.PlannerOption
import za.co.cttrains.app.PlannerRequest
import za.co.cttrains.app.TrainState
import za.co.cttrains.app.TrainViewModel
import za.co.cttrains.app.ui.ModeOrder
import za.co.cttrains.app.ui.TravelDatePicker
import za.co.cttrains.app.ui.money
import za.co.cttrains.app.ui.JourneyStationPicker
import za.co.cttrains.app.ui.SaveJourneyPlace
import za.co.cttrains.core.*

/** Lab names for the three services, so chips read as modes rather than operator brands. */
internal fun TransportService.labMode() = when (this) {
    TransportService.PRASA -> LabMode.TRAIN
    TransportService.MYCITI -> LabMode.MYCITI
    TransportService.GOLDEN_ARROW -> LabMode.GOLDEN_ARROW
}

/**
 * Plan: one search for every enabled service, using the same planner engine as the regular edition
 * (rail, MyCiTi and Golden Arrow sections, walking estimates, fares). Only the presentation is new.
 */
@Composable
fun LabPlanScreen(
    state: TrainState, model: TrainViewModel, feature: FeatureState, features: FeatureViewModel,
    planner: JourneyPlannerModel, onChat: () -> Unit, onOpenTrip: (PlannerOption, PlannerRequest?) -> Unit,
) {
    val c = LocalLab.current
    val result by planner.state.collectAsState()
    val extraLegs by planner.extraLegs.collectAsState()
    val chain by planner.chain.collectAsState()
    var legPicker by remember { mutableStateOf<Int?>(null) }
    fun editLeg(index: Int, change: (ExtraLeg) -> ExtraLeg) {
        planner.extraLegs.value = planner.extraLegs.value.mapIndexed { i, leg -> if (i == index) change(leg) else leg }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val remindersUntil by remember(context) { BusStopReminders.activeUntil(context) }.collectAsState(initial = 0L)
    var reminderDraft by remember { mutableStateOf(emptyList<BusStopReminder>()) }
    fun armReminders() {
        val draft = reminderDraft
        scope.launch {
            try {
                val count = BusStopReminders.arm(context, draft)
                features.message(if (count > 0) "Reminders set for $count afternoon departures." else "No catchable afternoon buses remain.")
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { features.message("Couldn’t schedule bus reminders.") }
        }
    }
    val reminderPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) armReminders() else features.message("Allow notifications to get bus reminders.")
    }
    var picker by remember { mutableStateOf<Boolean?>(null) }
    var datePicker by remember { mutableStateOf(false) }
    var timePicker by remember { mutableStateOf(false) }
    var stationPicker by remember { mutableStateOf<Boolean?>(null) }
    var savePlace by remember { mutableStateOf<Boolean?>(null) }
    var timeMode by rememberSaveable { mutableStateOf("auto") }
    val allDay = timeMode == "all"
    var visibleCount by remember(result.request) { mutableIntStateOf(24) }
    var closedSections by remember(result.request) { mutableStateOf(emptySet<TransportService>()) }
    var sectionCounts by remember(result.request) { mutableStateOf(emptyMap<TransportService, Int>()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    var consent by remember { mutableStateOf(false) }
    var enable by remember { mutableStateOf<TransportService?>(null) }
    var walking by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf(TransportService.PRASA.name)) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) { now = System.currentTimeMillis(); delay(60_000) }
        }
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { model.refreshPlanDate(); onPauseOrDispose {} }
    LaunchedEffect(state.currentPosition, state.stations, feature.access, feature.boardingStation, feature.extras.beta.autoNearby) {
        if (feature.extras.beta.autoNearby && feature.access == null && feature.boardingStation == null) model.defaultNearbyOrigin()
    }

    val from = feature.access ?: state.stations.firstOrNull { it.mapped && stationKey(it.name) == stationKey(state.from) }?.let(WalkingRoutes::endpoint)
    val to = feature.destination ?: state.stations.firstOrNull { it.mapped && stationKey(it.name) == stationKey(state.to) }?.let(WalkingRoutes::endpoint)
    val services = ModeOrder.filter { it.name in selected }.toSet()
    val departureLabel = when {
        services == setOf(TransportService.PRASA) -> "every train"
        TransportService.PRASA !in services -> "every bus"
        else -> "all departures"
    }
    val board = if (feature.access == null) state.from else feature.boardingStation
    val arrive = if (feature.destination == null) state.to else feature.arrivalStation
    val request = result.request
    // Results stay when you come back from a trip; they clear only when the question changes.
    val stale = request != null && (request.from != from || request.to != to || request.date != state.date || (timeMode == "depart" && request.time != state.time) || request.allDay != allDay || request.nextAvailable != (timeMode == "auto") ||
        request.services != services || request.walking != walking || request.boardingStation != board || request.arrivalStation != arrive)
    LaunchedEffect(stale) { if (stale) planner.clear() }
    val localNow = Instant.ofEpochMilli(now).atZone(CapeTownZone)
    val today = localNow.toLocalDate().toString()
    val currentTime = if (state.date == today) localNow.toLocalTime().withSecond(0).withNano(0) else LocalTime.MIDNIGHT
    // One request per leg when stops were added; null until every added stop has a place.
    fun chainRequests(): List<PlannerRequest>? {
        if (from == null || to == null || extraLegs.isEmpty()) return null
        var previous: WalkEndpoint = to
        val first = PlannerRequest(from, to, state.date, "00:00", services, walking, 5000, board, arrive, allDay = true)
        return listOf(first) + extraLegs.map { leg ->
            val next = leg.to?.takeIf { it != previous } ?: return null
            if (leg.services.isEmpty()) return null
            PlannerRequest(previous, next, state.date, "00:00", leg.services, walking, 5000, allDay = true).also { previous = next }
        }
    }
    val wantedChain = chainRequests()
    LaunchedEffect(wantedChain) { if (chain.requests.isNotEmpty() && chain.requests != wantedChain) planner.clearChain() }
    val canSearch = from != null && to != null && from != to && services.isNotEmpty() && !result.loading && !chain.loading &&
        (extraLegs.isEmpty() || wantedChain != null)
    fun search(everyDeparture: Boolean = allDay) {
        if (extraLegs.isNotEmpty()) {
            chainRequests()?.let { planner.findChain(it, model.state.value) }
        } else if (from != null && to != null) {
            planner.clearChain()
            model.refreshPlanDate()
            val current = model.state.value
            val clock = java.time.LocalDateTime.now(CapeTownZone)
            val time = when {
                everyDeparture -> "00:00"
                timeMode == "depart" -> current.time
                current.date == clock.toLocalDate().toString() -> clock.toLocalTime().withSecond(0).withNano(0).toString()
                else -> "00:00"
            }
            planner.find(PlannerRequest(from, to, current.date, time, services, walking, 5000, board, arrive, everyDeparture, nextAvailable = !everyDeparture && timeMode == "auto"), current)
        }
    }

    LazyColumn(Modifier.fillMaxSize().background(c.ground).testTag("lab-plan"), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Plan", style = LabType.title, color = c.ink, modifier = Modifier.semantics { heading() }) }
        item { LabSecondaryButton("Ask Trip chat", onChat, Modifier.fillMaxWidth()) }
        item {
            Column(Modifier.fillMaxWidth().background(c.surface, LabCardShape).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlaceField("From", from?.label, "Where are you starting?", Modifier.testTag("lab-plan-from")) { picker = true }
                        PlaceField("To", to?.label, "Where are you going?", Modifier.testTag("lab-plan-to")) { picker = false }
                    }
                    // Swap and add sit beside the fields, so the card is no taller than before.
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalIconButton(onClick = {
                            features.swapPlaces(); model.edit { it.copy(from = it.to, to = it.from) }
                        }, Modifier.size(LabTouch), enabled = from != null || to != null,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = c.chip, contentColor = c.ink)) {
                            Icon(Icons.Outlined.SwapVert, "Swap start and destination")
                        }
                        FilledTonalIconButton(
                            onClick = { planner.extraLegs.value = extraLegs + ExtraLeg(services = setOf(TransportService.PRASA)) },
                            modifier = Modifier.size(LabTouch).testTag("lab-add-stop"), enabled = extraLegs.size < 3,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = c.chip, contentColor = c.ink)) {
                            Icon(Icons.Outlined.Add, "Add a stop")
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(true, { datePicker = true }, label = { Text(if (state.date == today) "Today" else LabTiming.day(state.date)) },
                        leadingIcon = { Icon(Icons.Outlined.CalendarMonth, null, Modifier.size(18.dp)) }, modifier = Modifier.heightIn(min = LabTouch).testTag("lab-plan-date"))
                    val timeLabel = when (timeMode) {
                        "all" -> "All-day departures"
                        "depart" -> "Depart after ${state.time}"
                        else -> "Depart after $currentTime"
                    }
                    FilterChip(true, { timePicker = true }, label = { Text(timeLabel) },
                        leadingIcon = { Icon(Icons.Outlined.Schedule, null, Modifier.size(18.dp)) }, modifier = Modifier.heightIn(min = LabTouch).testTag("lab-time-depart"))
                }
                if (TransportService.PRASA in services && feature.destination == null) {
                    state.stations.firstOrNull { it.mapped && stationKey(it.name) == arrive?.let(::stationKey) }?.let { station ->
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StationChoices.nearbyPlaces(station, feature.extras.spots).take(3).forEach { spot ->
                                AssistChip(onClick = { features.place(WalkEndpoint("spot:${spot.id}", spot.name, spot.point), false, station.name) },
                                    label = { Text("Continue to ${spot.name}") }, modifier = Modifier.testTag("final-spot:${spot.id}"))
                            }
                        }
                    }
                }
                if (feature.access != null && !feature.access.id.startsWith("spot:"))
                    TextButton(onClick = { savePlace = true }) { Text("Save start as a place") }
                if (feature.destination != null && !feature.destination.id.startsWith("spot:"))
                    TextButton(onClick = { savePlace = false }) { Text("Save destination as a place") }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModeOrder.forEach { service ->
                        val on = feature.extras.beta.enabled(service) || service == TransportService.PRASA
                        FilterChip(selected = service.name in selected && on, onClick = {
                            when {
                                !on -> enable = service
                                service.name in selected && selected.size > 1 -> selected = selected - service.name
                                service.name !in selected -> selected = selected + service.name
                            }
                        }, label = { Text(if (on) service.labMode().label else "${service.labMode().label} · off") },
                            modifier = Modifier.heightIn(min = LabTouch).testTag("lab-mode-${service.name}"))
                    }
                    FilterChip(walking, { if (walking) walking = false else consent = true }, label = { Text(if (walking) "Walking times on" else "Walking times") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DirectionsWalk, null, Modifier.size(18.dp)) }, modifier = Modifier.heightIn(min = LabTouch))
                }
                extraLegs.forEachIndexed { index, leg ->
                    val startsAt = (if (index == 0) to else extraLegs[index - 1].to)?.label
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlaceField(startsAt?.let { "Then from $it to" } ?: "Then to", leg.to?.label, "Where next?",
                            Modifier.testTag("lab-leg-to-$index").weight(1f)) { legPicker = index }
                        IconButton({ planner.extraLegs.value = extraLegs.filterIndexed { i, _ -> i != index } }, Modifier.size(LabTouch)) {
                            Icon(Icons.Outlined.Close, "Remove stop ${index + 1}", tint = c.ink)
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ModeOrder.forEach { service ->
                            val on = feature.extras.beta.enabled(service) || service == TransportService.PRASA
                            FilterChip(selected = service in leg.services && on, onClick = {
                                when {
                                    !on -> enable = service
                                    service !in leg.services -> editLeg(index) { it.copy(services = it.services + service) }
                                    leg.services.size > 1 -> editLeg(index) { it.copy(services = it.services - service) }
                                }
                            }, label = { Text(if (on) service.labMode().label else "${service.labMode().label} · off") },
                                modifier = Modifier.heightIn(min = LabTouch).testTag("lab-leg-$index-mode-${service.name}"))
                        }
                    }
                }
                LabPrimaryButton(if (result.loading || chain.loading) "Finding trips…" else "Find trips", { search() }, Modifier.fillMaxWidth().testTag("lab-plan-search"), enabled = canSearch)
                LabSecondaryButton("Penelope · $departureLabel ${if (state.date == today) "today" else "this day"}", { timeMode = "all"; search(everyDeparture = true) },
                    Modifier.fillMaxWidth().testTag("lab-plan-penelope"), enabled = canSearch)
            }
        }
        if (allDay) item {
            Text("Penelope · All-day departures", style = LabType.bodyStrong, color = c.ink)
            Text("Published departures for the selected date, including past departures. Bus results cover direct trips where the timetable and route data support a match.", style = LabType.small, color = c.muted)
        }
        if (extraLegs.isNotEmpty() && chain.requests.isNotEmpty()) {
            chainResults(chain, chain.requests == wantedChain, if (allDay) null else if (timeMode == "depart") JourneyComparison.requestedAt(state.date, state.time)
                else if (state.date == today) now else null, visibleCount, { visibleCount += 12 }, onOpenTrip)
        }
        if (request == null && chain.requests.isEmpty() && !result.loading) {
            if (state.preferences.routes.isNotEmpty()) {
                item { LabSectionTitle("Your routes") }
                items(state.preferences.routes.take(4), key = { "r-${it.from}-${it.to}" }) { route ->
                    ActionRow(Icons.Outlined.Route, "${route.from} → ${route.to}", "Tap to fill in and search") {
                        features.place(null, true); features.place(null, false); model.useRoute(route); model.refreshPlanDate()
                    }
                }
            }
            item {
                Text("Published timetables, today to the end of next month. Sunday and public-holiday train services are not listed. " +
                    "Every time here is a schedule, not a live train position.", style = LabType.small, color = c.muted)
            }
        }
        if (result.loading) item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = c.ink)
                Text(result.progress.ifBlank { "Checking timetables…" }, style = LabType.body, color = c.muted)
            }
        }
        result.error?.let { error -> item { LabStateCard("Couldn’t plan", "This trip couldn’t be checked", error, "Try again" to { search() }) } }
        val byService = result.sections.mapValues { (_, section) ->
            val published = request?.let { query -> section.candidates.flatMap { it.options(query.date) } }.orEmpty()
                .distinctBy { it.bus?.trip?.calls }.sortedBy { it.estimate.departureAt }
            section.options + if (allDay) published else published.take(12)
        }
        val all = byService.values.flatten()
        val afternoon = request?.takeIf { it.allDay }?.let { BusStopReminders.afternoon(all, it.from, now) }.orEmpty()
        if (afternoon.isNotEmpty() && !result.loading) item {
            TextButton(onClick = {
                reminderDraft = afternoon
                if (notificationsAllowed(context)) armReminders()
                else if (android.os.Build.VERSION.SDK_INT >= 33) reminderPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else features.message("Allow notifications to get bus reminders.")
            }) { Text("Remind me about afternoon buses") }
        }
        if (remindersUntil > now) item {
            TextButton(onClick = { scope.launch { BusStopReminders.stop(context) } }) { Text("Stop bus reminders") }
        }
        val fastest = all.filter { !allDay }.filter { it.estimate.totalMinutes != null }.minByOrNull { it.estimate.totalMinutes!! }?.id
        fun hasDeparted(option: PlannerOption) = (option.busTiming != null || option.goldenReference?.boardingTimePublished != false) && option.estimate.departureAt <= now
        val comparison = compareOperators(all, ModeOrder)
        if (comparison.comparable && !result.loading) item(key = "compare") { OperatorCompareCard(comparison, allDay) }
        val byDeparture = compareBy<PlannerOption> { it.estimate.departureAt }.thenBy { it.id }
        val daySections = ModeOrder.mapNotNull { service -> byService[service]?.takeIf { it.isNotEmpty() }?.let { service to it.sortedWith(byDeparture) } }
        if (allDay && daySections.size <= 1) {
            val chronological = all.sortedWith(byDeparture)
            items(chronological.take(visibleCount), key = { it.id }) { option ->
                OptionCard(option, request?.from, false, past = hasDeparted(option), allDay = true) { onOpenTrip(option, null) }
            }
            if (chronological.size > visibleCount) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabPrimaryButton("Show all times (${chronological.size})", { visibleCount = Int.MAX_VALUE }, Modifier.fillMaxWidth().testTag("lab-all-times"))
                    LabSecondaryButton("Show 24 more", { visibleCount += 24 }, Modifier.fillMaxWidth().testTag("lab-more-departures"))
                }
            }
        } else if (allDay) {
            // A full day with several operators: one collapsible section each, so operators never interleave.
            daySections.forEach { (service, trips) ->
                val open = service !in closedSections
                val shown = sectionCounts[service] ?: 12
                item(key = "day-${service.name}") {
                    DaySectionHeader(service, trips.size, trips.first().estimate.departureAt, trips.last().estimate.departureAt, open) {
                        closedSections = if (open) closedSections + service else closedSections - service
                    }
                }
                if (open) {
                    items(trips.take(shown), key = { it.id }) { option ->
                        OptionCard(option, request?.from, false, past = hasDeparted(option), allDay = true) { onOpenTrip(option, null) }
                    }
                    if (trips.size > shown) item(key = "day-more-${service.name}") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LabPrimaryButton("Show all ${service.labMode().label} times (${trips.size})", { sectionCounts = sectionCounts + (service to Int.MAX_VALUE) },
                                Modifier.fillMaxWidth().testTag("lab-all-times-${service.name}"))
                            LabSecondaryButton("Show 24 more", { sectionCounts = sectionCounts + (service to shown + 24) },
                                Modifier.fillMaxWidth().testTag("lab-more-departures-${service.name}"))
                        }
                    }
                }
            }
        }
        ModeOrder.forEach { service ->
            val section = result.sections[service] ?: return@forEach
            val options = byService[service].orEmpty()
            if (!allDay) {
                if (result.sections.size > 1) item(key = "h-${service.name}") { LabSectionTitle(service.labMode().label) }
                items(options, key = { it.id }) { option ->
                    OptionCard(option, request?.from, option.id == fastest, past = hasDeparted(option)) { onOpenTrip(option, null) }
                }
            }
            if (options.isEmpty()) item(key = "e-${service.name}") {
                LabStateCard(service.labMode().label, "No ${service.labMode().label} trip found",
                    section.issue ?: if(allDay) "No journeys were returned for this date. Missing source coverage does not prove there is no service." else "Nothing you can catch is listed after ${request?.time ?: state.time}.",
                    "Choose another time" to { timePicker = true })
            } else section.issue?.let { note -> item(key = "n-${service.name}") { Text(note, style = LabType.small, color = c.muted) } }
        }
        if (result.sections.isNotEmpty()) item {
            val count = all.size
            Text(if(allDay) "Showing ${count} published options returned by this search. Timetable coverage and service calendars may be incomplete." else "Fastest counts only complete, timed trips. Times are published schedules; confirm platforms at the station.",
                style = LabType.small, color = c.muted)
        }
    }

    picker?.let { start ->
        val preferred = (if (start) feature.access else feature.destination)
            ?.takeIf { TransportService.PRASA in services }
        LabPlacePicker(state, model, feature, features, start, onDismiss = { picker = null },
            station = preferred?.let { (if (start) board else arrive) ?: "Automatic" },
            onStation = { picker = null; stationPicker = start }) { endpoint ->
            if (start) model.keepOrigin()
            if (endpoint.id.startsWith("station:")) {
                features.place(null, start)
                model.edit { if (start) it.copy(from = endpoint.label) else it.copy(to = endpoint.label) }
            } else {
                features.place(endpoint, start)
                val chosen = if(start) features.state.value.boardingStation else features.state.value.arrivalStation
                val suggestion = chosen ?: StationChoices.ranked(endpoint.point, state.stations, state.catalog.stations).firstOrNull()?.name
                suggestion?.let { name -> model.edit { if(start) it.copy(from = name) else it.copy(to = name) } }
                if (TransportService.PRASA in services && endpoint.id.startsWith("spot:") && chosen == null) stationPicker = start
            }
            picker = null
        }
    }
    legPicker?.let { index ->
        LabPlacePicker(state, model, feature, features, false, onDismiss = { legPicker = null }) { endpoint ->
            editLeg(index) { it.copy(to = endpoint) }
            legPicker = null
        }
    }
    stationPicker?.let { start ->
        (if(start) from else to)?.let { endpoint ->
            JourneyStationPicker(endpoint, state, feature, start, if(start) board else arrive, { stationPicker = null }) { name, remember ->
                features.chooseStation(name, start, remember)
                val suggestion = name ?: StationChoices.ranked(endpoint.point, state.stations, state.catalog.stations).firstOrNull()?.name
                suggestion?.let { value -> model.edit { if(start) it.copy(from = value) else it.copy(to = value) } }
                stationPicker = null
            }
        }
    }
    savePlace?.let { start ->
        (if(start) feature.access else feature.destination)?.let { endpoint ->
            SaveJourneyPlace(endpoint, feature.busy, { savePlace = null }) { name, tag ->
                features.saveJourneyPlace(endpoint, start, name, tag); savePlace = null
            }
        }
    }
    if (datePicker) TravelDatePicker(state.date, state.catalog.holidays, { datePicker = false }, trainOnly = services == setOf(TransportService.PRASA)) {
        model.chooseDate(it); datePicker = false
    }
    if (timePicker) PlanTimePicker(
        time = if (timeMode == "depart") LocalTime.parse(state.time) else currentTime,
        currentTime = currentTime,
        mode = timeMode,
        onDismiss = { timePicker = false },
        onAuto = { timeMode = "auto"; timePicker = false },
        onAllDay = { timeMode = "all"; timePicker = false },
        onSelected = { model.chooseTime(it); timeMode = "depart"; timePicker = false },
    )
    if (consent) AlertDialog(onDismissRequest = { consent = false }, title = { Text("Calculate walking times?") },
        text = { Text("FOSSGIS / OSRM receives your start, destination and nearby stop coordinates to check footpaths. Results are cached on this phone. Transit times stay published schedules.") },
        confirmButton = { TextButton(onClick = { walking = true; consent = false }) { Text("Calculate") } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text("Not now") } })
    enable?.let { service ->
        AlertDialog(onDismissRequest = { enable = null }, title = { Text("Turn on ${service.labMode().label}?") },
            text = { Text("${service.labMode().label} is a beta source of published bus timetables and stops. Bus times are schedules; confirm current operation and boarding points.") },
            confirmButton = { TextButton(onClick = {
                features.beta { if (service == TransportService.MYCITI) it.copy(myCiti = true) else it.copy(goldenArrow = true) }
                selected = selected + service.name; enable = null
            }) { Text("Turn on") } },
            dismissButton = { TextButton(onClick = { enable = null }) { Text("Cancel") } })
    }
}

@Composable
private fun PlaceField(label: String, value: String?, hint: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalLab.current
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = 56.dp), shape = LabControlShape, color = c.ground) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Text(label, style = LabType.small, color = c.muted)
            Text(value ?: hint, style = LabType.bodyStrong, color = if (value == null) c.muted else c.ink)
        }
    }
}

/** One trip. The whole card opens it; nothing on it needs a precise tap. */
@Composable
internal fun OptionCard(option: PlannerOption, from: WalkEndpoint?, fastest: Boolean, past: Boolean = false, allDay: Boolean = false, onOpen: () -> Unit) {
    val c = LocalLab.current
    val prediction = option.busTiming
    val dep = LabTiming.clock(option.estimate.departureAt)
    val arrival = option.estimate.arrivalAt?.let { LabTiming.clock(it) }
        ?: option.rail?.arrival ?: option.bus?.arrival?.time
    val bus = option.bus
    val reference = option.goldenReference.takeIf { prediction == null }
    val leave = option.leaveAt(from)
    if (prediction != null) {
        LabCard(Modifier.clickableRow("Open bus trip at $dep") { onOpen() }.testTag("lab-option"), emphasised = fastest) {
            ModeBadge(option.service.labMode())
            val pickup = if (prediction.boardingPublished) dep else "≈ $dep"
            val drop = LabTiming.clock(prediction.alightingAt)
            Text("$pickup → ${if (prediction.alightingPublished) drop else "≈ $drop"}", style = LabType.timeMedium, color = c.ink)
            Text("${prediction.board.label} → ${prediction.alight.label}", style = LabType.bodyStrong, color = c.ink)
            Text("${prediction.minutes} min on bus" + if (past) " · departures passed" else "", style = LabType.small, color = c.muted)
            if (!past && leave != null) Text("Leave by ${LabTiming.clock(leave)}", style = LabType.small, color = c.signal)
        }
        return
    }
    val actionLabel = if (reference != null) "Open bus trip with published time $dep at ${option.board}" else "Open trip leaving $dep"
    LabCard(Modifier.clickableRow(actionLabel) { onOpen() }.testTag("lab-option"), emphasised = fastest) {
        // Each timing item gets the card's width. A trailing unweighted duration used to
        // consume the Row first, squeezing arrival digits into a tall, overlapping column.
        Text(dep, modifier = Modifier.fillMaxWidth(), style = LabType.timeMedium, color = c.ink, softWrap = false)
        if (reference != null) Text("Published at ${option.board}", style = LabType.small, color = c.muted)
        arrival?.let {
            Text(if (reference != null) "Published at ${option.alight} · ${LabTiming.arrival(it)}" else "Arrive ${LabTiming.arrival(it)}",
                modifier = Modifier.fillMaxWidth(), style = LabType.small, color = c.muted)
        }
        if (reference == null) Text(listOfNotNull(option.estimate.totalMinutes?.takeUnless { allDay }?.let { LabTiming.duration(it) } ?: "${LabTiming.duration(option.rideMinutes)} on board",
            option.rail?.let { LabTiming.changes(it.transfers) }).joinToString(" · "), modifier = Modifier.fillMaxWidth(), style = LabType.bodyStrong, color = c.ink)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            option.accessMinutes(from)?.takeIf { it > 0 }?.let { ModeBadge(LabMode.WALK, "$it min") }
            val rail = option.rail
            if (rail != null) rail.legs.forEachIndexed { i, leg ->
                if (i > 0) Surface(shape = LabControlShape, color = c.ink) {
                    Text("Change · ${leg.departure.name}", Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = LabType.small, color = c.surface, fontWeight = FontWeight.Bold)
                }
                ModeBadge(LabMode.TRAIN, leg.line.ifBlank { null })
            } else bus?.let { ModeBadge(option.service.labMode(), it.trip.route) }
        }
        if (past) Text("Departed · scheduled time has passed", style = LabType.bodyStrong, color = c.signal)
        if (bus != null) Text("Bus runs ${bus.trip.calls.first().name} → ${bus.trip.calls.last().name}", style = LabType.bodyStrong, color = c.ink)
        if (reference == null) Text("${option.board} → ${option.alight}", style = LabType.small, color = c.muted)
        val timing = when {
            reference != null && (!reference.boardingTimePublished || !reference.alightingTimePublished) -> "Local stop times unavailable · view trip"
            reference != null -> "View stops and timetable"
            past -> "Past departure · view itinerary for reference"
            leave != null -> "Leave by ${LabTiming.clock(leave)}"
            else -> "Turn on walking times for a leave time"
        }
        Text(timing, style = LabType.small,
            color = if (leave != null) c.signal else c.muted, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
            Text(option.fares.firstOrNull()?.let { money(it.cents) } ?: "Fare: confirm", style = LabType.small, color = c.ink)
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = c.muted)
        }
        if (option.cached) StaleChip("Saved timetable · checked ${LabTiming.age(option.fetchedAt, System.currentTimeMillis())}")
    }
}

/** Where to: your places, current location, stations, stops and (optionally) addresses. */
@Composable
internal fun LabPlacePicker(state: TrainState, model: TrainViewModel, feature: FeatureState, features: FeatureViewModel, start: Boolean,
                            onDismiss: () -> Unit, station: String? = null, onStation: () -> Unit = {}, initialQuery: String = "", onSelect: (WalkEndpoint) -> Unit) {
    val pick: (WalkEndpoint) -> Unit = { endpoint -> features.recordStop(endpoint); onSelect(endpoint) }
    val c = LocalLab.current
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var online by rememberSaveable { mutableStateOf(true) }
    var suggestions by remember { mutableStateOf<List<PlaceSuggestion>>(emptyList()) }
    var issue by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.any { it }) model.locateOnce() else { waiting = false; issue = "Location is off. Search for where you are instead." }
    }
    LaunchedEffect(waiting, state.currentPosition) {
        val p = state.currentPosition
        if (waiting && p != null) { waiting = false; pick(WalkEndpoint("current", "Current location", GeoPoint(p.latitude, p.longitude))) }
    }
    val saved = remember(feature.extras.spots) { feature.extras.spots.map { WalkEndpoint("spot:${it.id}", it.name, it.point) } }
    val places = remember(state.stations, saved, feature.snapshots, feature.extras.beta) {
        val rail = state.stations.filter { it.mapped }.map(WalkingRoutes::endpoint)
        val bus = feature.snapshots.filterKeys(feature.extras.beta::enabled).flatMap { (service, source) ->
            source.stops.map { WalkEndpoint("bus:${service.name}:${it.id}", it.name, it.point) } }
        saved + rail + bus
    }
    // Nearest first when we know where you are (or, for the destination, where you're starting).
    val reference = state.currentPosition?.let { GeoPoint(it.latitude, it.longitude) } ?: if (!start) feature.access?.point else null
    val ranked = remember(places, query, reference) {
        if (query.isBlank()) emptyList() else StopChoices.rank(places.mapNotNull { p ->
            val note = feature.extras.spots.firstOrNull { p.id == "spot:${it.id}" }?.note.orEmpty()
            listOfNotNull(FuzzyPlaces.score(query, p.label), note.takeIf { it.isNotBlank() }?.let { FuzzyPlaces.score(query, it) })
                .maxOrNull()?.let { StopMatch(p, it, p.point, ownPlace = p.id.startsWith("spot:")) }
        }.distinctBy { it.item.id }, reference).map { it.item to it.score }
    }
    val choices = feature.extras.stopChoices
    val pinnedIds = remember(choices) { choices.filter { it.pinned }.map { it.id }.toSet() }
    val quickPicks = remember(choices, feature.extras.beta) {
        StopChoices.quickPicks(choices).filter { choice -> StopChoices.service(choice.id)?.let { it == TransportService.PRASA || feature.extras.beta.enabled(it) } ?: true }
            .map { WalkEndpoint(it.id, it.label, it.point) to it }
    }
    val pin = remember(query) { PrecisePlaces.parse(query) }
    val preciseInput = PrecisePlaces.looksLikePin(query)
    val exact = preciseInput || ranked.any { it.second >= 1000 }
    LaunchedEffect(query, online, exact) {
        suggestions = emptyList(); issue = null
        if (online && !exact && query.trim().length >= 3) {
            delay(450)
            try { suggestions = features.placeSuggestions(query) } catch (e: Exception) {
                if (e is CancellationException) throw e
                issue = "Address search is unavailable right now. Stations, stops and your places still work."
            }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.ground) {
        LazyColumn(Modifier.fillMaxWidth().imePadding(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(if (start) "Where are you starting?" else "Where are you going?", style = LabType.route, color = c.ink)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(query, { query = it.take(120) }, placeholder = { Text("Stop, address, coordinates or Plus Code") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, singleLine = true, shape = LabControlShape,
                    modifier = Modifier.fillMaxWidth().testTag("lab-place-search"))
            }
            if (station != null) item {
                ActionRow(Icons.Outlined.Train, if (start) "Boarding station" else "Arrival station", station,
                    modifier = Modifier.testTag(if (start) "boarding-station" else "arrival-station"), onClick = onStation)
            }
            if (start) item {
                ActionRow(Icons.Outlined.MyLocation, if (waiting) "Finding your location…" else "Current location", "Nearest stations and stops are chosen for you") {
                    val p = state.currentPosition
                    if (p != null) pick(WalkEndpoint("current", "Current location", GeoPoint(p.latitude, p.longitude)))
                    else { waiting = true; permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
                }
            }
            if (query.isBlank() && saved.isNotEmpty()) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    saved.forEach { p -> AssistChip(onClick = { pick(p) }, label = { Text(p.label) },
                        leadingIcon = { Icon(Icons.Outlined.Place, null, Modifier.size(18.dp)) }, modifier = Modifier.heightIn(min = LabTouch)) }
                }
            }
            if (query.isBlank()) item {
                val favourites = state.preferences.favoriteStations.mapNotNull { name -> state.stations.firstOrNull { it.mapped && stationKey(it.name) == stationKey(name) } }
                if (favourites.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    favourites.forEach { st -> AssistChip(onClick = { pick(WalkingRoutes.endpoint(st)) }, label = { Text(st.name) },
                        leadingIcon = { Icon(Icons.Outlined.Star, null, Modifier.size(18.dp)) }, modifier = Modifier.heightIn(min = LabTouch)) }
                }
            }
            if (query.isBlank() && quickPicks.isNotEmpty()) {
                item(key = "quick-title") { LabSectionTitle("Pinned & frequent") }
                items(quickPicks, key = { "q-${it.first.id}" }) { (p, choice) ->
                    val detail = if (choice.pinned) stopKind(p.id) else "${stopKind(p.id)} · chosen ${choice.count} times"
                    StopRow(p, detail, reference, choice.pinned, onPin = { features.pinStop(p, it) }, modifier = Modifier.testTag("lab-quick-${p.id}")) { pick(p) }
                }
            }
            if (pin != null) item {
                ActionRow(Icons.Outlined.Place, "Use exact location", pin.label, modifier = Modifier.testTag("lab-precise-location")) { pick(pin) }
            } else if (preciseInput) item {
                Text("Use valid latitude and longitude, a full Plus Code, or a short code with Cape Town.", style = LabType.small, color = c.muted)
            }
            issue?.let { item { Text(it, style = LabType.small, color = c.muted) } }
            items(ranked, key = { it.first.id }) { (p, _) ->
                StopRow(p, stopKind(p.id), reference, p.id in pinnedIds, onPin = { features.pinStop(p, it) }) { pick(p) }
            }
            items(suggestions, key = { "a-${it.id}" }) { p ->
                ActionRow(Icons.Outlined.Map, p.label, "Address") { pick(WalkEndpoint("place:${p.id}", p.label.take(100), p.point)) }
            }
            if (!preciseInput && query.trim().length >= 3 && ranked.isEmpty() && suggestions.isEmpty() && issue == null) item {
                Text(if (online) "Searching…" else "No station, stop or place matches.", style = LabType.small, color = c.muted)
            }
            item {
                TextButton(onClick = { online = !online }, Modifier.heightIn(min = LabTouch)) {
                    Text(if (online) "Address search is on · turn off" else "Turn on address search", color = c.ink)
                }
                if (online) Text("Typed addresses go to Photon (OpenStreetMap data), limited to the Cape Town area.", style = LabType.small, color = c.muted)
            }
        }
    }
}

/** "MyCiTi stop", "Golden Arrow stop", "Train station" or "Your place", from an endpoint id. */
internal fun stopKind(id: String) = when {
    id.startsWith("spot:") -> "Your place"
    else -> when (StopChoices.service(id)) {
        TransportService.MYCITI -> "MyCiTi stop"
        TransportService.GOLDEN_ARROW -> "Golden Arrow stop"
        TransportService.PRASA -> "Train station"
        null -> "Place"
    }
}

/** A stop, station or place in the picker, with its operator, distance and a pin toggle. */
@Composable
internal fun StopRow(endpoint: WalkEndpoint, kind: String, reference: GeoPoint?, pinned: Boolean, onPin: (Boolean) -> Unit,
                     modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalLab.current
    val service = StopChoices.service(endpoint.id)
    val icon = when {
        endpoint.id.startsWith("spot:") -> Icons.Outlined.Place
        service == TransportService.PRASA -> Icons.Outlined.Train
        service != null -> Icons.Outlined.DirectionsBus
        else -> Icons.Outlined.Map
    }
    val distance = reference?.let { NearbySuggestions.distance(it, endpoint.point) }?.let { m ->
        if (m < 1_000) "${(m / 10).toInt() * 10} m" else "%.1f km".format(java.util.Locale.ENGLISH, m / 1_000)
    }
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = 56.dp), shape = LabControlShape, color = c.surface) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = service?.let { labServiceColor(it, c) } ?: c.ink)
            Column(Modifier.weight(1f)) {
                Text(endpoint.label, style = LabType.bodyStrong, color = c.ink)
                Text(listOfNotNull(kind, distance).joinToString(" · "), style = LabType.small, color = c.muted)
            }
            IconToggleButton(checked = pinned, onCheckedChange = onPin, modifier = Modifier.size(LabTouch)) {
                Icon(if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                    contentDescription = if (pinned) "Unpin ${endpoint.label}" else "Pin ${endpoint.label}", tint = if (pinned) c.ink else c.muted)
            }
        }
    }
}

private fun labServiceColor(service: TransportService, c: LabColors) = when (service) {
    TransportService.PRASA -> c.train
    TransportService.MYCITI -> c.myCiti
    TransportService.GOLDEN_ARROW -> c.goldenArrow
}
