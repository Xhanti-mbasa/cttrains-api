package za.co.cttrains.core

import com.google.openlocationcode.OpenLocationCode
import java.util.Locale

object PrecisePlaces {
    private val coordinates = Regex("""^([+-]?\d{1,3}(?:\.\d+)?)\s*,\s*([+-]?\d{1,3}(?:\.\d+)?)$""")
    private val plusCode = Regex("""^([23456789CFGHJMPQRVWX0]{2,8}\+[23456789CFGHJMPQRVWX]{2,7})(?:\s+(.*))?$""", RegexOption.IGNORE_CASE)

    fun looksLikePin(text: String): Boolean = coordinates.matches(text.trim()) || plusCode.matches(text.trim())

    fun parse(text: String): WalkEndpoint? {
        val input = text.trim()
        val point = coordinates.matchEntire(input)?.let { match ->
            GeoPoint(match.groupValues[1].toDouble(), match.groupValues[2].toDouble())
        } ?: plusCode.matchEntire(input)?.let { match ->
            runCatching {
                val code = OpenLocationCode(match.groupValues[1].uppercase(Locale.ROOT))
                val reference = match.groupValues[2]
                val full = when {
                    code.isFull -> code
                    code.code.indexOf('+') == 4 && reference.contains("Cape Town", ignoreCase = true) ->
                        code.recover(-33.925, 18.425)
                    else -> return null
                }
                full.decode().let { GeoPoint(it.centerLatitude, it.centerLongitude) }
            }.getOrNull()
        } ?: return null
        if (!point.valid) return null
        val label = String.format(Locale.ROOT, "%.6f, %.6f", point.latitude, point.longitude)
        return WalkEndpoint("pin:${point.latitude}:${point.longitude}", label, point)
    }
}
