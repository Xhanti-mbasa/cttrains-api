package za.co.cttrains.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.ceil

/** A personal confirmation binds a published timed call to one survey point, never a guessed name match. */
@Serializable data class BusStopLink(val service: TransportService,val routeId: String,val callId: String,val stopId: String,val confirmedAt: Long)
data class RouteFare(val cents: Long,val label: String,val personal: Boolean=false)
data class TripEstimate(val departureAt: Long,val arrivalAt: Long?,val totalMinutes: Int?,val walkingMinutes: Int?,val waitingMinutes: Int?,val canCatch: Boolean?)

object JourneyComparison {
    fun requestedAt(date: String,time: String)=LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(CapeTownZone).toInstant().toEpochMilli()
    fun estimate(requestedAt: Long,date: String,departure: String,rideMinutes: Int,access: Int?,egress: Int?,buffer: Int=5): TripEstimate =
        estimate(requestedAt, JourneyComparison.requestedAt(date, departure), rideMinutes, access, egress, buffer)

    fun estimate(requestedAt: Long, depart: Long, rideMinutes: Int, access: Int?, egress: Int?, buffer: Int=5): TripEstimate {
        require(rideMinutes in 0..1440 && buffer in 0..120)
        require(access==null || access in 0..480);require(egress==null || egress in 0..480)
        val arrive=egress?.let { depart+(rideMinutes+it)*60_000L }
        val wait=access?.let { ((depart-requestedAt)/60_000L-it-buffer).toInt() }
        val catch=wait?.let { it>=0 && depart>=requestedAt+(access!!+buffer)*60_000L }
        return TripEstimate(depart,arrive,if(catch==true && arrive!=null) ceil((arrive-requestedAt)/60_000.0).toInt() else null,
            if(access!=null && egress!=null) access+egress else null,wait?.takeIf { it>=0 },catch)
    }
    /** Cash / one-way fares only. Weekly passes are not silently divided into daily fares. */
    fun singleFares(rows: List<BusFareRow>,route: BusRouteDocument,corrections: Map<Pair<String,String>,Long> = emptyMap()): List<RouteFare> {
        val key=stationKey(route.title)
        return rows.filter { stationKey(it.title)==key || stationKey(it.title.substringAfter("→").trim())==key }.flatMap { row ->
            row.products.filterKeys { Regex("\\b(cash|single|one[ -]way)\\b",RegexOption.IGNORE_CASE).containsMatchIn(it) && !Regex("weekly|monthly|ride",RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .map { product -> val correction=corrections[row.id to product.key];RouteFare(correction ?: product.value,"${if(correction!=null) "Your correction · " else ""}${row.title} · ${product.key}",correction!=null) }
        }
    }
}

data class GoldenCorridor(val document: BusRouteDocument,val departureArea: String="",val arrivalArea: String="",val surveyed: Boolean=false,val paths: List<List<GeoPoint>> = emptyList())

data class GoldenDeparture(val journey: BusJourney, val boardingTimePublished: Boolean, val alightingTimePublished: Boolean)

object BusDiscovery {
    // PRASA locates Unibell station in Belhar. Area names help find PDFs without assigning a boarding pin.
    private fun goldenArea(name: String): String {
        val key=stationKey(name)
        return when {
            key=="unibell" -> "belhar"
            key=="city" || key=="goldenacreterminus" || key.startsWith("citygoldenacre") -> "capetown"
            else -> key
        }
    }

    // These labels are used to associate corridor names, never to assign an individual stop time.
    private fun goldenCorridorArea(name: String): String = when (val area = goldenArea(name)) {
        "electriccity", "bluedowns" -> "bluedowns"
        else -> area
    }

    private data class CorridorMatch(val areas: List<String>, val path: List<GeoPoint>, val distance: Double)

    /** Find published corridor documents by known area names or nearby survey geometry. */
    fun goldenCandidates(snapshot: BusSnapshot,from: GeoPoint,to: GeoPoint,date: LocalDate,radius: Double=1500.0,fromName: String="",toName: String=""): List<GoldenCorridor> {
        if(snapshot.service!=TransportService.GOLDEN_ARROW) return emptyList()
        val start=goldenArea(fromName)
        val end=goldenArea(toName)
        val corridors=snapshot.shapes.mapNotNull { shape ->
            val names=shape.name.substringAfter(":",shape.name).split(Regex("\\s+to\\s+",RegexOption.IGNORE_CASE))
                .map { it.split(Regex("\\s+via\\s+", RegexOption.IGNORE_CASE), limit=2).first() }
                .map(::goldenCorridorArea)
            if(names.size!=2 || names.any { it.isBlank() } || names[0]==names[1]) return@mapNotNull null
            val line=BusRouteLine(shape.points)
            val a=line.project(from) ?: return@mapNotNull null
            val b=line.project(to) ?: return@mapNotNull null
            if(a.distance>radius || b.distance>radius || kotlin.math.abs(a.along-b.along)<75.0) return@mapNotNull null
            if(a.along<b.along) CorridorMatch(names,shape.points,a.distance+b.distance)
            else CorridorMatch(names.asReversed(),shape.points.asReversed(),a.distance+b.distance)
        }.groupBy { it.areas.toSet() }
        return snapshot.routes.filter { it.validFor(date) }.mapNotNull { route ->
            val names=route.title.split(Regex("\\s*[-–—]\\s*"))
            val areas=names.map(::goldenArea)
            val ends=names.map(::goldenCorridorArea)
            val shapes=corridors.entries.filter { (key, _) -> ends.firstOrNull() in key && ends.lastOrNull() in key }
                .flatMap { it.value }.sortedBy { it.distance }
            val match=shapes.firstOrNull()
            val paths=shapes.filter { it.areas == match?.areas }.take(4).map { it.path }
            if(start.isNotBlank() && end.isNotBlank() && start!=end && start in areas && end in areas)
                return@mapNotNull GoldenCorridor(route,start,end,paths=paths) to -1.0
            if (match==null) return@mapNotNull null
            GoldenCorridor(route,match.areas.first(),match.areas.last(),surveyed=true,paths=paths) to match.distance
        }.sortedBy { it.second }.map { it.first }.distinctBy { it.document.url }.take(8)
    }

    /** PDF times belong to published points. Survey geometry can limit direction but never supplies a time. */
    fun goldenMatches(timetable: BusTimetable, fromName: String, toName: String, date: LocalDate, after: String,
                      corridor: GoldenCorridor?=null): List<GoldenDeparture> {
        if(timetable.service!=TransportService.GOLDEN_ARROW || !timetable.day.equals(date.dayOfWeek.name,true) || !timetable.route.validFor(date))
            return emptyList()
        return timetable.trips.mapNotNull { trip ->
            if (trip.validFrom != null && date < LocalDate.parse(trip.validFrom)) return@mapNotNull null
            val requestedBoard=trip.calls.indexOfFirst { goldenArea(it.name)==goldenArea(fromName) }
            val requestedAlight=trip.calls.indexOfLast { goldenArea(it.name)==goldenArea(toName) }
            if (requestedBoard>=0 && requestedAlight>=0 && requestedAlight<=requestedBoard) return@mapNotNull null
            if ((requestedBoard<0 || requestedAlight<0) && corridor?.surveyed!=true) return@mapNotNull null
            val start=if(requestedBoard>=0) requestedBoard else trip.calls.indexOfFirst { goldenCorridorArea(it.name)==corridor?.departureArea }
            val end=if(requestedAlight>=0) requestedAlight else trip.calls.indexOfLast { goldenCorridorArea(it.name)==corridor?.arrivalArea }
            if(start<0 || end<=start) return@mapNotNull null
            val board=trip.calls[start]
            val alight=trip.calls[end]
            if ((if(requestedBoard>=0) board.time else alight.time) < after) return@mapNotNull null
            GoldenDeparture(BusJourney(timetable,trip,start,end,null,null),
                requestedBoard>=0 && stationKey(board.name)==stationKey(fromName),
                requestedAlight>=0 && stationKey(alight.name)==stationKey(toName))
        }.distinctBy { it.journey.trip.calls }
            .sortedWith(compareBy({ it.journey.departure.time }, { it.journey.arrival.time }))
    }

    /** Builds local stop estimates only for a pair of survey pins on the same directed route. */
    fun goldenStopTimings(
        matches: List<GoldenDeparture>, corridor: GoldenCorridor, snapshot: BusSnapshot, date: LocalDate,
        from: WalkEndpoint, to: WalkEndpoint, maxWalk: Int, samples: List<BusTimingSample>, now: Long,
    ): Map<String, BusStopTiming> {
        val prefix = "bus:${TransportService.GOLDEN_ARROW.name}:"
        fun nearby(endpoint: WalkEndpoint): List<BusStopPoint> {
            val requested = endpoint.id.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
            return if (requested != null) snapshot.stops.filter { it.id == requested }
            else snapshot.stops.asSequence().map { it to NearbySuggestions.distance(endpoint.point, it.point) }
                .filter { it.second <= minOf(maxWalk, 750) }.sortedBy { it.second }.take(24).map { it.first }.toList()
        }
        fun nearestOn(line: BusRouteLine, stops: List<BusStopPoint>) =
            stops.firstOrNull { line.project(it.point)?.distance?.let { distance -> distance <= 50 } == true }
        fun BusStopPoint.endpoint() = WalkEndpoint(prefix + id, name, point)
        val fromStops = nearby(from)
        val toStops = nearby(to)
        val namedStops = snapshot.stops.groupBy { goldenArea(it.name) }
        val corridors = corridor.paths.mapNotNull { points ->
            val line = BusRouteLine(points)
            val a = nearestOn(line, fromStops) ?: return@mapNotNull null
            val b = nearestOn(line, toStops) ?: return@mapNotNull null
            Triple(line, a.endpoint(), b.endpoint())
        }
        fun anchor(line: BusRouteLine, call: BusCall, first: Boolean, surveyedEnd: String): GeoPoint? {
            val area = goldenArea(call.name)
            val pin = namedStops[area].orEmpty().mapNotNull { stop ->
                val projected = line.project(stop.point)?.takeIf { it.distance <= 120 } ?: return@mapNotNull null
                stop.point to projected.distance
            }.minByOrNull { it.second }?.first
            if (pin != null) return pin
            // A survey endpoint can stand in only for the same named area as the timed point.
            if (goldenCorridorArea(call.name) != goldenCorridorArea(surveyedEnd)) return null
            return if (first) line.points.first() else line.points.last()
        }
        return matches.mapNotNull { match ->
            val j = match.journey
            val timing = corridors.firstNotNullOfOrNull { (line, a, b) ->
                val boardPublished = match.boardingTimePublished && stationKey(a.label) == stationKey(j.departure.name)
                val alightPublished = match.alightingTimePublished && stationKey(b.label) == stationKey(j.arrival.name)
                val first = if (boardPublished) a.point else anchor(line, j.departure, true, corridor.departureArea)
                val last = if (alightPublished) b.point else anchor(line, j.arrival, false, corridor.arrivalArea)
                if (first == null || last == null) null
                else BusTiming.estimate(j, line, date, a, b, first, last, boardPublished, alightPublished, samples, now)
            }
            timing?.let { j.trip.id to it }
        }.toMap()
    }

    fun goldenDepartures(timetable: BusTimetable, fromName: String, toName: String, date: LocalDate, after: String, corridor: GoldenCorridor?=null): List<BusJourney> =
        goldenMatches(timetable, fromName, toName, date, after, corridor).map { it.journey }

    fun routes(snapshot: BusSnapshot,from: GeoPoint,to: GeoPoint,date: LocalDate,links: List<BusStopLink>,radius: Double=1500.0): List<BusRouteDocument> {
        val a=snapshot.stops.mapNotNull { stop -> NearbySuggestions.distance(from,stop.point).takeIf { it<=radius }?.let { stop to it } }
        val b=snapshot.stops.mapNotNull { stop -> NearbySuggestions.distance(to,stop.point).takeIf { it<=radius }?.let { stop to it } }
        if(snapshot.service==TransportService.MYCITI) {
            fun byRoute(stops: List<Pair<BusStopPoint,Double>>) =
                stops.sortedBy { it.second }.flatMap { entry -> entry.first.routes.map { it to entry } }.groupBy({ it.first },{ it.second })
            val origins=byRoute(a)
            val destinations=byRoute(b)
            return snapshot.routes.filter { it.validFor(date) }.mapNotNull { route ->
                val start=origins[route.id]?.take(2) ?: return@mapNotNull null
                val end=destinations[route.id]?.take(2) ?: return@mapNotNull null
                val distance=start.minOfOrNull { (board,access) ->
                    end.firstOrNull { (alight,_) -> alight.id!=board.id }?.let { access+it.second } ?: Double.POSITIVE_INFINITY
                }
                distance?.takeIf { it.isFinite() }?.let { route to it }
            }.sortedBy { it.second }.map { it.first }
        }
        val originIds=a.map { it.first.id }.toSet()
        val destinationIds=b.map { it.first.id }.toSet()
        val valid=links.filter { it.service==snapshot.service && it.confirmedAt>0 }
        val ar=valid.filter { it.stopId in originIds }.map { it.routeId }.toSet()
        val br=valid.filter { it.stopId in destinationIds }.map { it.routeId }.toSet()
        return snapshot.routes.filter { it.id in ar && it.id in br && it.validFor(date) }
    }
    fun journeys(t: BusTimetable,snapshot: BusSnapshot,from: GeoPoint,to: GeoPoint,date: LocalDate,after: String,links: List<BusStopLink>,radius: Double=1500.0,limit: Int=30): List<BusJourney> {
        if(!t.day.equals(date.dayOfWeek.name,true) || !t.route.validFor(date)) return emptyList()
        val stops=snapshot.stops.associateBy { it.id }
        val access=mutableMapOf<String,Double>()
        val egress=mutableMapOf<String,Double>()
        fun accessTo(stop: BusStopPoint)=access.getOrPut(stop.id) { NearbySuggestions.distance(from,stop.point) }
        fun egressFrom(stop: BusStopPoint)=egress.getOrPut(stop.id) { NearbySuggestions.distance(to,stop.point) }
        val mapping=links.filter { it.service==t.service && it.routeId==t.route.id && it.confirmedAt>0 }.associateBy { it.callId }
        fun stop(call: BusCall)=if(t.service==TransportService.MYCITI) stops[call.id] else mapping[call.id]?.let { stops[it.stopId] }
        return t.trips.filter { it.validFrom==null || date>=LocalDate.parse(it.validFrom) }.flatMap { trip ->
            val a=trip.calls.mapIndexedNotNull { i,c -> stop(c)?.takeIf { accessTo(it)<=radius && c.time>=after }?.let { i to it } }
            val b=trip.calls.mapIndexedNotNull { i,c -> stop(c)?.takeIf { egressFrom(it)<=radius }?.let { i to it } }
            a.flatMap { (i,board) -> b.filter { it.first>i && it.second.id!=board.id }.map { (j,alight) -> BusJourney(t,trip,i,j,board,alight,t.service==TransportService.GOLDEN_ARROW) } }
        }.distinctBy { "${it.trip.id}:${it.boardIndex}:${it.alightIndex}" }.sortedWith(compareBy({ it.arrival.time },{ accessTo(it.board!!)+egressFrom(it.alight!!) })).take(limit)
    }
}
