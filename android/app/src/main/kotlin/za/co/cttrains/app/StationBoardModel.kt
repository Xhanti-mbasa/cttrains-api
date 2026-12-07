package za.co.cttrains.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import za.co.cttrains.app.data.BoardResult
import za.co.cttrains.app.data.TrainRepository
import za.co.cttrains.app.data.stationBoard
import za.co.cttrains.core.*

data class TrainLookup(val number: String, val station: String, val wholeDay: Boolean, val found: StationDeparture?, val message: String?)

data class StationBoardState(
    val station: String? = null,
    val board: BoardResult? = null,
    /** Scheduled departures in the next hour; null until the first board loads. */
    val nextHour: List<StationDeparture>? = null,
    val loading: Boolean = false,
    val issue: String? = null,
    val searching: Boolean = false,
    val lookup: TrainLookup? = null,
)

/** Station departure board, next-hour counter and train-number lookup, built from published schedules only. */
class StationBoardModel(app: Application) : AndroidViewModel(app) {
    private val trains = TrainRepository(app)
    private val mutable = MutableStateFlow(StationBoardState())
    val state = mutable.asStateFlow()
    private var boardJob: Job? = null
    private var lookupJob: Job? = null
    private var requestedBoard: Triple<String, String, String>? = null

    private fun closed(catalog: StationCatalog, date: LocalDate): String? =
        if (date.dayOfWeek.value == 7 || date.toString() in catalog.holidays) "No trains are listed on Sundays or public holidays." else null

    /** Loads trains leaving [station] in the next hour; reuses a board under 5 minutes old. */
    fun load(station: String, catalog: StationCatalog, sourceId: String, force: Boolean = false) {
        val current = mutable.value
        if (station !in catalog.stations) return
        val clock = LocalDateTime.now(CapeTownZone)
        val date = clock.toLocalDate().toString()
        val key = Triple(station, date, sourceId)
        val previous = current.board?.takeIf { it.station == station && it.date == date && it.sourceId == sourceId }
        val fresh = previous != null && StationBoard.reusable(previous.loadedAt, System.currentTimeMillis())
        if (!force && current.loading && requestedBoard == key) return
        if (!force && fresh) {
            // Reusing the board must still drop trains that have left since it loaded.
            mutable.update { it.copy(nextHour = StationBoard.within(previous!!.departures, clock.toLocalTime())) }
            return
        }
        boardJob?.cancel()
        requestedBoard = key
        mutable.update { it.copy(station = station, loading = true, issue = null, board = previous,
            nextHour = previous?.let { b -> StationBoard.within(b.departures, clock.toLocalTime()) }) }
        closed(catalog, clock.toLocalDate())?.let { reason -> mutable.update { it.copy(loading = false, board = null, nextHour = emptyList(), issue = reason) }; return }
        boardJob = viewModelScope.launch {
            try {
                val now = clock.toLocalTime()
                val start = RailDay.slotAtOrBefore(now.toString().take(5))
                val until = StationBoard.counterUntil(now)
                val board = trains.stationBoard(station, catalog, date, sourceId, start, until)
                val next = StationBoard.within(board.departures, now)
                mutable.update { it.copy(board = board, nextHour = next, loading = false,
                    issue = when {
                        board.checked.isEmpty() -> "Train times for $station couldn’t be checked. Try again."
                        board.failed.isNotEmpty() || board.incomplete.isNotEmpty() -> "Some timetable pages couldn’t be checked. The count may be low."
                        else -> null
                    }) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                mutable.update { it.copy(loading = false, issue = "Train times for $station couldn’t be checked. Try again.") }
            }
        }
    }

    /** Finds a train by number among trains leaving [station] today, from now or across the whole day. */
    fun findTrain(number: String, station: String, catalog: StationCatalog, sourceId: String, wholeDay: Boolean) {
        clearLookup()
        val key = StationBoard.trainKey(number)
        if (key == null) { mutable.update { it.copy(lookup = TrainLookup(number, station, wholeDay, null, "Enter a train number, such as 2501.")) }; return }
        if (station !in catalog.stations) { mutable.update { it.copy(lookup = TrainLookup(number, station, wholeDay, null, "Choose a station first.")) }; return }
        val clock = LocalDateTime.now(CapeTownZone)
        val date = clock.toLocalDate().toString()
        closed(catalog, clock.toLocalDate())?.let { reason -> mutable.update { it.copy(lookup = TrainLookup(key, station, wholeDay, null, reason)) }; return }
        // Already on the loaded board: no new requests.
        mutable.value.board?.takeIf { it.station == station && it.date == date && it.sourceId == sourceId }?.let { board ->
            val departures = if (wholeDay) board.departures else board.departures.filter { it.time >= clock.toLocalTime().toString().take(5) }
            StationBoard.find(key, departures)?.let { hit -> mutable.update { it.copy(lookup = TrainLookup(key, station, wholeDay, hit, null)) }; return }
        }
        mutable.update { it.copy(searching = true, lookup = null) }
        lookupJob = viewModelScope.launch {
            try {
                val now = clock.toLocalTime().toString().take(5)
                val start = if (wholeDay) RailDay.FIRST_SLOT else RailDay.slotAtOrBefore(now)
                fun find(departures: List<StationDeparture>) = StationBoard.find(key,
                    if (wholeDay) departures else departures.filter { it.time >= now })
                val board = trains.stationBoard(station, catalog, date, sourceId, start, "23:59", pagesPerEnd = 30) { find(it) != null }
                val hit = find(board.departures)
                mutable.update { it.copy(searching = false, lookup = TrainLookup(key, station, wholeDay, hit, when {
                    hit != null -> null
                    board.checked.isEmpty() -> "Train times for $station couldn’t be checked. Try again."
                    board.failed.isNotEmpty() || board.incomplete.isNotEmpty() -> "The timetable check was incomplete. Train $key may be on a page we couldn’t check."
                    wholeDay -> "Train $key isn’t listed as leaving $station today. Check the number, or try the station where it starts."
                    else -> "Train $key isn’t listed as leaving $station from $now. Try “Whole day” or another station."
                })) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                mutable.update { it.copy(searching = false, lookup = TrainLookup(key, station, wholeDay, null, "Train times couldn’t be checked. Try again.")) }
            }
        }
    }

    fun clearLookup() {
        lookupJob?.cancel()
        mutable.update { it.copy(lookup = null, searching = false) }
    }
}
