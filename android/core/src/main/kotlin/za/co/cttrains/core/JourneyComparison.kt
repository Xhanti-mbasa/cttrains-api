package za.co.cttrains.core

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot

/** A personal confirmation binds a published timed call to one survey point, never a guessed name match. */
@Serializable data class BusStopLink(val service: TransportService,val routeId: String,val callId: String,val stopId: String,val confirmedAt: Long)
data class RouteFare(val cents: Long,val label: String,val personal: Boolean=false)
data class TripEstimate(val departureAt: Long,val arrivalAt: Long?,val totalMinutes: Int?,val walkingMinutes: Int?,val waitingMinutes: Int?,val canCatch: Boolean?)

object JourneyComparison {
    fun requestedAt(date: String,time: String)=LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(CapeTownZone).toInstant().toEpochMilli()
    fun estimate(requestedAt: Long,date: String,departure: String,rideMinutes: Int,access: Int?,egress: Int?,buffer: Int=5): TripEstimate {
        require(rideMinutes in 0..1440 && buffer in 0..120)
        require(access==null || access in 0..480);require(egress==null || egress in 0..480)
        val depart=JourneyComparison.requestedAt(date,departure)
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

data class GoldenCorridor(val document: BusRouteDocument,val departureArea: String="",val arrivalArea: String="",val surveyed: Boolean=false)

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

    private data class Projection(val distance: Double, val along: Double)

    private fun project(point: GeoPoint, path: List<GeoPoint>): Projection? {
        val metresLat = 111_195.0
        val metresLon = metresLat * cos(Math.toRadians(point.latitude))
        var passed = 0.0
        var best: Projection? = null
        for ((a, b) in path.zipWithNext()) {
            val ax = (a.longitude - point.longitude) * metresLon
            val ay = (a.latitude - point.latitude) * metresLat
            val dx = (b.longitude - a.longitude) * metresLon
            val dy = (b.latitude - a.latitude) * metresLat
            val length = hypot(dx, dy)
            if (length == 0.0) continue
            val fraction = (-(ax * dx + ay * dy) / (length * length)).coerceIn(0.0, 1.0)
            val distance = hypot(ax + fraction * dx, ay + fraction * dy)
            if (best == null || distance < best.distance) best = Projection(distance, passed + fraction * length)
            passed += length
        }
        return best
    }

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
            val a=project(from,shape.points) ?: return@mapNotNull null
            val b=project(to,shape.points) ?: return@mapNotNull null
            if(a.distance>radius || b.distance>radius || kotlin.math.abs(a.along-b.along)<75.0) return@mapNotNull null
            val direction=if(a.along<b.along) names else names.asReversed()
            Triple(names.toSet(),direction,a.distance+b.distance)
        }.groupBy { it.first }
        return snapshot.routes.filter { it.validFor(date) }.mapNotNull { route ->
            val names=route.title.split(Regex("\\s*[-–—]\\s*"))
            val areas=names.map(::goldenArea)
            if(start.isNotBlank() && end.isNotBlank() && start!=end && start in areas && end in areas)
                return@mapNotNull GoldenCorridor(route,start,end) to -1.0
            val ends=names.map(::goldenCorridorArea)
            val shapes=corridors.entries.filter { (key, _) -> ends.firstOrNull() in key && ends.lastOrNull() in key }
                .flatMap { it.value }
            val match=shapes.minByOrNull { it.third } ?: return@mapNotNull null
            GoldenCorridor(route,match.second.first(),match.second.last(),surveyed=true) to match.third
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
