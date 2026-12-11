package app.zona

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class Session(
    val id: Long, val workout: String, val hrMax: Int,
    val duration: Int, val distM: Double, val avgHr: Int, val maxHr: Int,
    val zoneSec: IntArray,
    val t: List<Int>, val hr: List<Int>, val spd: List<Double>, val cad: List<Int>, val dist: List<Double>,
    val track: List<Triple<Double, Double, Int>>,
    /** Segundos dentro de la zona pedida / segundos con zona pedida (cumplimiento). */
    val inZone: Int = 0, val targetSec: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("app", "zona"); put("v", 1)
        put("id", id); put("start", iso(id)); put("workout", workout); put("hrMax", hrMax)
        put("duration", duration); put("distM", distM); put("avgHr", avgHr); put("maxHr", maxHr)
        put("zoneSec", JSONArray(zoneSec.toList()))
        put("t", JSONArray(t)); put("hr", JSONArray(hr)); put("spd", JSONArray(spd.map { r2(it) }))
        put("cad", JSONArray(cad)); put("dist", JSONArray(dist.map { r2(it) }))
        put("track", JSONArray(track.map { JSONArray(listOf(it.first, it.second, it.third)) }))
        put("inZone", inZone); put("targetSec", targetSec)
    }

    companion object {
        private fun r2(d: Double) = Math.round(d * 100) / 100.0
        fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

        fun fromJson(o: JSONObject): Session {
            fun ints(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getInt(it) } } ?: emptyList()
            fun dbls(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getDouble(it) } } ?: emptyList()
            val tr = o.optJSONArray("track")
            return Session(
                o.getLong("id"), o.optString("workout"), o.optInt("hrMax"),
                o.optInt("duration"), o.optDouble("distM", 0.0), o.optInt("avgHr"), o.optInt("maxHr"),
                ints("zoneSec").toIntArray().copyOf(4),
                ints("t"), ints("hr"), dbls("spd"), ints("cad"), dbls("dist"),
                if (tr == null) emptyList() else List(tr.length()) { i ->
                    tr.getJSONArray(i).let { Triple(it.getDouble(0), it.getDouble(1), it.getInt(2)) }
                },
                o.optInt("inZone"), o.optInt("targetSec"),
            )
        }
    }

    /** TCX con pulso, distancia y cadencia: se importa en Strava, Garmin Connect, etc. */
    fun toTcx(): String = buildString {
        val trackAt = track.associateBy { it.third }
        append("""<?xml version="1.0" encoding="UTF-8"?>
<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2">
<Activities><Activity Sport="Running"><Id>${iso(id)}</Id>
<Lap StartTime="${iso(id)}"><TotalTimeSeconds>$duration</TotalTimeSeconds><DistanceMeters>${r2(distM)}</DistanceMeters>
<Calories>0</Calories>""")
        if (avgHr > 0) append("<AverageHeartRateBpm><Value>$avgHr</Value></AverageHeartRateBpm><MaximumHeartRateBpm><Value>$maxHr</Value></MaximumHeartRateBpm>")
        append("<Intensity>Active</Intensity><TriggerMethod>Manual</TriggerMethod><Track>\n")
        t.indices.forEach { i ->
            append("<Trackpoint><Time>${iso(id + t[i] * 1000L)}</Time>")
            trackAt[t[i]]?.let { append("<Position><LatitudeDegrees>${it.first}</LatitudeDegrees><LongitudeDegrees>${it.second}</LongitudeDegrees></Position>") }
            append("<DistanceMeters>${r2(dist[i])}</DistanceMeters>")
            if (hr[i] > 0) append("<HeartRateBpm><Value>${hr[i]}</Value></HeartRateBpm>")
            if (cad[i] > 0) append("<Cadence>${cad[i] / 2}</Cadence>")
            append("</Trackpoint>\n")
        }
        append("</Track></Lap></Activity></Activities></TrainingCenterDatabase>\n")
    }
}

object Storage {
    private fun dir(c: Context) = File(c.filesDir, "sessions").apply { mkdirs() }

    fun save(c: Context, s: Session) = File(dir(c), "${s.id}.json").writeText(s.toJson().toString())

    fun all(c: Context): List<Session> = dir(c).listFiles().orEmpty()
        .mapNotNull { f -> runCatching { Session.fromJson(JSONObject(f.readText())) }.getOrNull() }
        .sortedByDescending { it.id }

    fun delete(c: Context, id: Long) = File(dir(c), "$id.json").delete()

    fun exportFile(c: Context, name: String, text: String): File =
        File(c.cacheDir, "export").apply { mkdirs() }.let { File(it, name).apply { writeText(text) } }

    fun exportAllJson(c: Context): File =
        exportFile(c, "zona-sesiones.json", JSONArray(all(c).map { it.toJson() }).toString())
}
