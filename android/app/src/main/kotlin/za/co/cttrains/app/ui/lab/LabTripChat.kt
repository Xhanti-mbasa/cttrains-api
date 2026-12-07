package za.co.cttrains.app.ui.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import za.co.cttrains.app.*
import za.co.cttrains.core.LabTiming
import za.co.cttrains.core.TransportService
import za.co.cttrains.core.WalkEndpoint

@Composable
internal fun LabTripChat(
    chat: TripChatModel, planner: JourneyPlannerModel, train: TrainState, trains: TrainViewModel,
    feature: FeatureState, features: FeatureViewModel, onOpen: (PlannerOption, PlannerRequest) -> Unit,
    onCollection: () -> Unit,
) {
    val state by chat.state.collectAsStateWithLifecycle()
    val colors = LocalLab.current
    var input by rememberSaveable { mutableStateOf("") }
    var followUp by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPhoneText by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    var focusInput by remember { mutableStateOf(false) }
    val names = state.legs.flatMap { listOf(it.from, it.to) }.distinct()

    LaunchedEffect(state.turns) {
        if (pendingPhoneText != null && state.turns.isNotEmpty()) {
            if (input == pendingPhoneText) input = ""
            followUp = null
            pendingPhoneText = null
            listState.scrollToItem(state.turns.size)
        }
    }
    LaunchedEffect(state.results.isEmpty()) {
        if (state.results.isNotEmpty()) listState.scrollToItem(state.turns.size + 2)
    }
    LaunchedEffect(state.busy, state.error) {
        if (state.busy == null && state.error != null) pendingPhoneText = null
    }
    LaunchedEffect(focusInput) {
        if (focusInput) {
            focus.requestFocus()
            focusInput = false
        }
    }

    Column(Modifier.fillMaxSize().background(colors.ground).imePadding()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("Plan a day with buses and trains", style = LabType.title, color = colors.ink)
                if (!chat.configured) Text("Trip chat needs a configured transit server.", color = colors.signal)
                Text("Your chat messages are sent to Google Gemini. Confirmed places are used by the timetable and walking searches.",
                    style = LabType.small, color = colors.muted)
                Row {
                    TextButton(onClick = onCollection) { Text("Saved options & itineraries") }
                    if (state.turns.isNotEmpty()) TextButton(onClick = {
                        chat.clear()
                        input = ""
                        followUp = null
                        pendingPhoneText = null
                    }) { Text("New chat") }
                }
            }
            if (state.turns.isEmpty() && chat.configured) item {
                Text("Try “I’m going to campus, then I need to be in Newlands at 13:00. I finish at 21:00. What are my options?”",
                    color = colors.muted)
            }
            itemsIndexed(state.turns) { _, turn ->
                LabCard {
                    Text(if (turn.role == "user") "You" else "Trip chat", style = LabType.small, color = colors.muted)
                    Text(if (turn.role == "user") turn.text else turn.text.substringBefore("\nCurrent draft:"), color = colors.ink)
                }
            }
            if (state.legs.isNotEmpty()) {
                item {
                    Text("Confirm places", style = LabType.route, color = colors.ink)
                    names.forEach { name ->
                        val chosen = state.places[name]
                        OutlinedButton(onClick = { picking = name }, enabled = state.busy == null, modifier = Modifier.fillMaxWidth()) {
                            Text(chosen?.let { "$name · ${it.label}" } ?: "Choose $name")
                        }
                    }
                    val disabled = listOf(TransportService.MYCITI, TransportService.GOLDEN_ARROW).filterNot(feature.extras.beta::enabled)
                    disabled.forEach { service ->
                        TextButton(enabled = state.busy == null, onClick = {
                            features.beta {
                                when (service) {
                                    TransportService.MYCITI -> it.copy(myCiti = true)
                                    TransportService.GOLDEN_ARROW -> it.copy(goldenArrow = true)
                                    TransportService.PRASA -> it
                                }
                            }
                        }) { Text("Enable ${service.title} timetables") }
                    }
                    Button(onClick = { chat.lookup(train, planner) }, enabled = state.busy == null &&
                        state.legs.any { state.places[it.from] != null && state.places[it.to] != null }) {
                        Text("Check departures")
                    }
                }
                state.legs.forEachIndexed { index, leg ->
                    item {
                        Text("${index + 1}. ${leg.from} → ${leg.to}", style = LabType.route, color = colors.ink)
                        Text(listOfNotNull(leg.date, leg.departAfter.takeIf(String::isNotBlank)?.let { "Leave after $it" },
                            leg.arriveBy.takeIf(String::isNotBlank)?.let { "Arrive by $it" }).joinToString(" · "), color = colors.muted)
                        if (state.results[index] == null) {
                            val mapped = state.places[leg.from] != null && state.places[leg.to] != null
                            Text(if (mapped) "Check the date and time if this leg returns no results." else "Confirm both places to search this leg.", color = colors.muted)
                        }
                    }
                    state.results[index]?.let { result ->
                        result.sections.forEach { section ->
                            val references = if (leg.arriveBy.isBlank()) section.candidates.flatMap { it.options(leg.date) } else emptyList()
                            val options = section.options.ifEmpty { references }.distinctBy { it.id }.take(4)
                            item {
                                Text(section.service.title, style = LabType.bodyStrong, color = colors.ink)
                                section.issue?.let { Text(it, style = LabType.small, color = colors.muted) }
                                if (options.isEmpty()) Text("No option with timings that meet this search was found.", color = colors.muted)
                            }
                            options.forEach { option ->
                                item(key = "leg:$index:${option.id}") {
                                    val snapshot = chatOption(state.plan, index, result.request, option)
                                    Column {
                                        OptionCard(option, result.request.from, fastest = false, allDay = result.request.allDay) {
                                            onOpen(option, result.request)
                                        }
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            var menu by remember { mutableStateOf(false) }
                                            Box {
                                                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.Add, "Options for this trip") }
                                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                                    DropdownMenuItem(text = { Text("Save option") }, onClick = {
                                                        menu = false
                                                        chat.save(snapshot, add = false)
                                                    })
                                                    DropdownMenuItem(text = { Text("Continue conversation") }, onClick = {
                                                        menu = false
                                                        followUp = "Selected option: ${snapshot.service}, ${snapshot.from} to ${snapshot.to} on ${snapshot.date}" +
                                                            (snapshot.departure?.let { ", boards at ${LabTiming.clock(it)}" } ?: "") + "."
                                                        focusInput = true
                                                    })
                                                    DropdownMenuItem(text = { Text("Add to itinerary") },
                                                        enabled = snapshot.leave != null && snapshot.arrival != null, onClick = {
                                                            menu = false
                                                            chat.save(snapshot, add = true)
                                                        })
                                                }
                                            }
                                            if (state.collection.saved.any { it.id == snapshot.id } || state.collection.itinerary.any { it.id == snapshot.id }) {
                                                Text(if (state.collection.itinerary.any { it.id == snapshot.id }) "Added" else "Saved",
                                                    Modifier.align(Alignment.CenterVertically).padding(end = 8.dp), color = colors.ink)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        state.busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(it, Modifier.padding(horizontal = 16.dp), color = colors.muted) }
        state.error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = colors.signal) }
        followUp?.let { selected ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(selected, Modifier.weight(1f), style = LabType.small, color = colors.muted)
                TextButton(onClick = { followUp = null }) { Text("Clear") }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it.take(1200) }, Modifier.weight(1f).focusRequester(focus),
                label = { Text("Ask about a trip") }, enabled = chat.configured, maxLines = 4)
            Button(enabled = chat.configured && input.isNotBlank() && state.busy == null, onClick = {
                val message = listOfNotNull(followUp, input.trim()).joinToString("\n")
                pendingPhoneText = input
                chat.send(message, feature.extras.spots.map { WalkEndpoint("spot:${it.id}", it.name, it.point) })
            }) { Text("Send") }
        }
    }
    picking?.let { name ->
        LabPlacePicker(train, trains, feature, features, start = true, onDismiss = { picking = null }, initialQuery = name) {
            chat.place(name, it)
            picking = null
        }
    }
}

private fun chatOption(plan: String, index: Int, request: PlannerRequest, option: PlannerOption): ChatOption {
    val reference = option.goldenReference.takeIf { option.busTiming == null }
    val timing = option.busTiming
    val note = listOfNotNull(
        option.notice.takeIf(String::isNotBlank),
        "Timetable reference · check local stop times".takeIf { reference != null },
        "Estimated stop times".takeIf { timing != null && (!timing.boardingPublished || !timing.alightingPublished) },
        "Cached timetable".takeIf { option.cached },
    ).joinToString(" · ")
    return ChatOption(
        "$plan:$index:${option.id}", plan, index, request.from.label, request.to.label, request.date,
        option.service.title, option.board, option.alight,
        option.bus?.trip?.route ?: option.rail?.legs.orEmpty().joinToString(" → ") { "${it.line} ${it.train}".trim() },
        option.estimate.departureAt.takeIf { reference?.boardingTimePublished != false },
        option.estimate.arrivalAt, option.leaveAt(request.from), note,
    )
}

@Composable
internal fun LabChatCollection(chat: TripChatModel) {
    val state by chat.state.collectAsStateWithLifecycle()
    val colors = LocalLab.current
    LazyColumn(Modifier.fillMaxSize().background(colors.ground), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Itineraries", style = LabType.route, color = colors.ink)
            if (state.collection.itinerary.isEmpty()) Text("Add a departure from Trip chat to start an itinerary.", color = colors.muted)
            state.error?.let { Text(it, color = colors.signal) }
        }
        state.collection.itinerary.groupBy { it.plan }.values.forEach { trip ->
            item {
                LabCard {
                    trip.sortedBy { it.leg }.forEach { option ->
                        Text("Leg ${option.leg + 1}", style = LabType.small, color = colors.muted)
                        ChatSavedRow(option) { chat.remove(option, itinerary = true) }
                    }
                }
            }
        }
        item {
            Text("Saved options", style = LabType.route, color = colors.ink)
            if (state.collection.saved.isEmpty()) Text("Save an option from its + menu.", color = colors.muted)
        }
        state.collection.saved.forEach { option ->
            item(key = option.id) { LabCard { ChatSavedRow(option) { chat.remove(option, itinerary = false) } } }
        }
    }
}

@Composable
private fun ChatSavedRow(option: ChatOption, onRemove: () -> Unit) {
    val colors = LocalLab.current
    Text("${option.from} → ${option.to}", style = LabType.bodyStrong, color = colors.ink)
    Text(listOf(option.date, option.service, option.route).filter(String::isNotBlank).joinToString(" · "), color = colors.muted)
    Text("${option.board} → ${option.alight}", color = colors.ink)
    option.leave?.let { Text("Leave by ${LabTiming.clock(it)}", color = colors.ink) }
    option.departure?.let { Text("Board ${LabTiming.clock(it)}", color = colors.ink) }
    option.arrival?.let { Text("Arrive ${LabTiming.clock(it)}", color = colors.ink) }
    if (option.note.isNotBlank()) Text(option.note, style = LabType.small, color = colors.muted)
    TextButton(onClick = onRemove) { Text("Remove") }
}
