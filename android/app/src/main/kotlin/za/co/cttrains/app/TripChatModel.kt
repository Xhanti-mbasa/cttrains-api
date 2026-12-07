package za.co.cttrains.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import za.co.cttrains.app.data.HttpStatusException
import za.co.cttrains.app.data.LocalTransitStore
import za.co.cttrains.app.data.SourceHttp
import za.co.cttrains.core.CapeTownZone
import za.co.cttrains.core.JourneyComparison
import za.co.cttrains.core.PrecisePlaces
import za.co.cttrains.core.TransportService
import za.co.cttrains.core.WalkEndpoint
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

@Serializable
data class ChatTurn(val role: String, val text: String)

@Serializable
data class ChatLeg(val from: String, val to: String, val date: String, val departAfter: String, val arriveBy: String)

@Serializable
data class ChatDraft(val question: String, val legs: List<ChatLeg>)

@Serializable
data class ChatOption(
    val id: String, val plan: String, val leg: Int, val from: String, val to: String, val date: String,
    val service: String, val board: String, val alight: String, val route: String,
    val departure: Long?, val arrival: Long?, val leave: Long?, val note: String,
)

@Serializable
data class ChatCollection(val saved: List<ChatOption> = emptyList(), val itinerary: List<ChatOption> = emptyList())

data class ChatResult(val request: PlannerRequest, val sections: List<PlannerSection>)

data class TripChatState(
    val plan: String = UUID.randomUUID().toString(),
    val turns: List<ChatTurn> = emptyList(),
    val legs: List<ChatLeg> = emptyList(),
    val places: Map<String, WalkEndpoint> = emptyMap(),
    val results: Map<Int, ChatResult> = emptyMap(),
    val busy: String? = null,
    val error: String? = null,
    val collection: ChatCollection = ChatCollection(),
)

class TripChatModel(app: Application) : AndroidViewModel(app) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = SourceHttp(redirects = false)
    private val local = LocalTransitStore.get(app)
    private val mutable = MutableStateFlow(TripChatState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    val configured = BuildConfig.TRANSIT_BASE_URL.isNotBlank()

    init {
        viewModelScope.launch {
            local.observeLocal(STORAGE).catch {
                mutable.update { it.copy(error = "Saved plans could not be opened.") }
            }.collect { stored ->
                val collection = stored?.let { runCatching { json.decodeFromString<ChatCollection>(it) }.getOrNull() }
                mutable.update { it.copy(collection = collection ?: ChatCollection()) }
            }
        }
    }

    fun clear() {
        job?.cancel()
        mutable.update { TripChatState(collection = it.collection) }
    }

    fun send(text: String, savedPlaces: List<WalkEndpoint>) {
        if (!configured || mutable.value.busy != null || text.isBlank() || text.length > 1600) return
        val previous = mutable.value
        val turns = (previous.turns + ChatTurn("user", text.trim())).takeLast(12).dropWhile { it.role != "user" }
        mutable.update { it.copy(busy = "Reading your trip…", error = null) }
        job = viewModelScope.launch {
            try {
                val url = "${BuildConfig.TRANSIT_BASE_URL}/mobile/v1/trip-chat".toHttpUrl()
                val request = Request.Builder().url(url).post(json.encodeToString(mapOf("turns" to turns))
                    .toRequestBody("application/json".toMediaType())).build()
                val draft = json.decodeFromString<ChatDraft>(http.bytes(request, 20_000, setOf(url.host)).decodeToString())
                val names = draft.legs.flatMap { listOf(it.from, it.to) }.distinct()
                val places = names.mapNotNull { name ->
                    val point = previous.places[name] ?: savedPlaces.filter { it.label.equals(name, ignoreCase = true) }.singleOrNull()
                        ?: PrecisePlaces.parse(name)
                    point?.let { name to it }
                }.toMap()
                val reply = draft.question.ifBlank {
                    if (draft.legs.isEmpty()) "Where are you travelling from and to?" else "Check the places and times below, then look up departures."
                }
                val context = if (draft.legs.isEmpty()) reply else reply + "\nCurrent draft: " + json.encodeToString(draft.legs)
                mutable.update { it.copy(
                    turns = turns + ChatTurn("model", context),
                    plan = if (draft.legs == previous.legs && previous.places == places) previous.plan else UUID.randomUUID().toString(),
                    legs = draft.legs, places = places,
                    results = if (draft.legs == previous.legs && previous.places == places) previous.results else emptyMap(),
                    busy = null,
                ) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when ((e as? HttpStatusException)?.status) {
                    404, 503 -> "Trip chat is unavailable on this server."
                    429 -> "Trip chat is busy. Try again in a minute."
                    else -> "Your message could not be sent. Try again."
                }
                mutable.update { it.copy(error = message, busy = null) }
            }
        }
    }

    fun place(name: String, endpoint: WalkEndpoint) {
        if (mutable.value.busy != null) return
        mutable.update {
            it.copy(plan = UUID.randomUUID().toString(), places = it.places + (name to endpoint),
                results = it.results.filterKeys { index -> name !in listOf(it.legs[index].from, it.legs[index].to) })
        }
    }

    fun lookup(train: TrainState, planner: JourneyPlannerModel) {
        val current = mutable.value
        if (current.busy != null || current.legs.isEmpty()) return
        val now = ZonedDateTime.now(CapeTownZone)
        val today = now.toLocalDate()
        val clock = now.format(DateTimeFormatter.ofPattern("HH:mm"))
        mutable.update { it.copy(busy = "Checking bus and train timetables…", results = emptyMap(), error = null) }
        job = viewModelScope.launch {
            try {
                for ((index, leg) in current.legs.withIndex()) {
                    val from = current.places[leg.from] ?: continue
                    val to = current.places[leg.to] ?: continue
                    val day = LocalDate.parse(leg.date)
                    if (day < today || from.point == to.point) continue
                    val after = maxOf(leg.departAfter.ifBlank { "00:00" }, if (day == today) clock else "00:00")
                    val deadline = leg.arriveBy.takeIf(String::isNotBlank)
                    if (deadline != null && deadline < after) continue
                    val request = PlannerRequest(from, to, leg.date, after, TransportService.entries.toSet(),
                        walking = true, allDay = deadline != null, nextAvailable = true,
                        arriveBy = deadline?.let { JourneyComparison.requestedAt(leg.date, it) },
                        earliestStart = JourneyComparison.requestedAt(leg.date, after))
                    val sections = planner.compare(request, train)
                    mutable.update { it.copy(results = it.results + (index to ChatResult(request, sections))) }
                }
                mutable.update {
                    it.copy(busy = null, error = if (it.results.isEmpty()) "Choose different mapped places and check the dates and times." else null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.update { it.copy(busy = null, error = "The search stopped. Try checking departures again.") }
            }
        }
    }

    fun save(option: ChatOption, add: Boolean) = changeCollection { current ->
        if (!add) return@changeCollection current.copy(saved = (listOf(option) + current.saved).distinctBy { it.id })
        require(option.leave != null && option.arrival != null) { "This option needs complete timings before it can be added." }
        val others = current.itinerary.filterNot { it.plan == option.plan && it.leg == option.leg }
        val conflict = others.filter { it.plan == option.plan }.any {
            if (it.leg < option.leg) (it.arrival ?: Long.MAX_VALUE) > option.leave
            else option.arrival > (it.leave ?: Long.MIN_VALUE)
        }
        require(!conflict) { "This option overlaps another leg of your itinerary." }
        current.copy(itinerary = others + option)
    }

    fun remove(option: ChatOption, itinerary: Boolean) = changeCollection { current ->
        if (itinerary) current.copy(itinerary = current.itinerary.filterNot { it.id == option.id })
        else current.copy(saved = current.saved.filterNot { it.id == option.id })
    }

    private fun changeCollection(change: (ChatCollection) -> ChatCollection) {
        viewModelScope.launch {
            try {
                local.updateLocal(STORAGE, "{}") { raw ->
                    json.encodeToString(change(json.decodeFromString<ChatCollection>(raw)))
                }
                mutable.update { it.copy(error = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                mutable.update { it.copy(error = e.message ?: "This option could not be added.") }
            } catch (_: Exception) {
                mutable.update { it.copy(error = "The saved plans could not be updated.") }
            }
        }
    }

    private companion object { const val STORAGE = "trip-chat-plans" }
}
