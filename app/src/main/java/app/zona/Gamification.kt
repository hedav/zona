package app.zona

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.*

/**
 * Gamificación basada en evidencia (Mazeas 2022, JMIR: g = 0,42; Patel 2019, STEP UP):
 * metas alcanzables que suben de a poco, semana nueva cada lunes, retroalimentación inmediata, niveles, logros y competir contra uno mismo.
 */
object Game {
    private val zone: ZoneId = ZoneId.systemDefault()
    fun dateOf(s: Session): LocalDate = Instant.ofEpochMilli(s.id).atZone(zone).toLocalDate()
    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** % del tiempo con objetivo que estuviste en la zona pedida (la "nota" de miCoach). Null si no hubo objetivo. */
    fun compliance(s: Session): Int? = if (s.targetSec < 60) null else (100.0 * s.inZone / s.targetSec).roundToInt()

    /** Puntos: 1 por minuto, +1 por minuto en la zona pedida, +10 por km. */
    fun xp(s: Session): Int = s.duration / 60 + s.inZone / 60 + (s.distM / 100).toInt()

    fun totalXp(all: List<Session>) = all.sumOf { xp(it) }

    /** Nivel n requiere 60·n·(n−1) puntos (curva suave: subir cuesta cada vez un poco más). */
    fun level(xp: Int): Int = ((1 + sqrt(1 + xp / 15.0)) / 2).toInt().coerceAtLeast(1)
    fun xpFor(level: Int) = 60 * level * (level - 1)

    data class Level(val n: Int, val xp: Int, val from: Int, val to: Int) { val progress get() = (xp - from).toFloat() / (to - from) }
    fun levelInfo(all: List<Session>): Level { val x = totalXp(all); val n = level(x); return Level(n, x, xpFor(n), xpFor(n + 1)) }

    fun weekMinutes(all: List<Session>, monday: LocalDate) =
        all.filter { monday(dateOf(it)) == monday }.sumOf { it.duration } / 60

    /** Reto semanal: superar la semana anterior en 5 % (meta alcanzable), mínimo 60′, o lo que pida el plan. */
    fun weeklyTarget(all: List<Session>, today: LocalDate, planMinutes: Int? = null): Int {
        planMinutes?.let { return it }
        val last = weekMinutes(all, monday(today).minusWeeks(1))
        return max(60, (last * 1.05 / 5).roundToInt() * 5)
    }

    /** Una semana "cumple" si sumó ≥ 2 entrenamientos y ≥ 60′ (o la meta del plan). */
    fun weekMet(all: List<Session>, monday: LocalDate, planMinutes: Int? = null): Boolean {
        val wk = all.filter { monday(dateOf(it)) == monday }
        return wk.size >= 2 && wk.sumOf { it.duration } / 60 >= (planMinutes?.let { (it * 0.8).toInt() } ?: 60)
    }

    /** Racha en semanas seguidas cumplidas. La semana actual suma si ya cumple; si no, no rompe la racha todavía. */
    fun streakWeeks(all: List<Session>, today: LocalDate): Int {
        var m = monday(today)
        var n = if (weekMet(all, m)) 1 else 0
        m = m.minusWeeks(1)
        while (weekMet(all, m)) { n++; m = m.minusWeeks(1) }
        return n
    }

    fun longestStreak(all: List<Session>): Int {
        if (all.isEmpty()) return 0
        val weeks = all.map { monday(dateOf(it)) }.toSortedSet()
        var best = 0; var cur = 0; var prev: LocalDate? = null
        for (w in weeks) {
            cur = if (weekMet(all, w) && prev != null && w == prev.plusWeeks(1) && cur > 0) cur + 1 else if (weekMet(all, w)) 1 else 0
            best = max(best, cur); prev = w
        }
        return best
    }

    // ---------- récords ----------

    /** Mejor tiempo (s) para cubrir [meters] dentro de una sesión (ventana deslizante sobre la distancia acumulada). */
    fun bestEffort(s: Session, meters: Double): Int? {
        if (s.distM < meters || s.dist.size != s.t.size) return null
        var best = Int.MAX_VALUE; var j = 0
        for (i in s.dist.indices) {
            while (j < i && s.dist[i] - s.dist[j + 1] >= meters) j++
            if (s.dist[i] - s.dist[j] >= meters) best = min(best, s.t[i] - s.t[j])
        }
        return best.takeIf { it < Int.MAX_VALUE && it > 0 }
    }

    data class Record(val label: String, val value: String, val sessionId: Long)

    fun records(all: List<Session>): List<Record> {
        val out = mutableListOf<Record>()
        listOf(1000.0 to "1 km", 5000.0 to "5K", 10000.0 to "10K", 21097.5 to "Media maratón", 42195.0 to "Maratón").forEach { (m, l) ->
            all.mapNotNull { s -> bestEffort(s, m)?.let { s to it } }.minByOrNull { it.second }
                ?.let { (s, sec) -> out += Record("Mejor $l", fmtTime(sec), s.id) }
        }
        all.maxByOrNull { it.distM }?.takeIf { it.distM > 0 }?.let { out += Record("Más larga", "%.2f km".format(it.distM / 1000), it.id) }
        return out
    }

    // ---------- logros ----------

    data class Badge(val id: String, val name: String, val desc: String, val earned: (List<Session>) -> Boolean)

    private fun km(all: List<Session>) = all.sumOf { it.distM } / 1000
    private fun runs(all: List<Session>) = all.count { it.duration >= 300 }

    val badges = listOf(
        Badge("first", "Primer paso", "Completa tu primer entrenamiento") { runs(it) >= 1 },
        Badge("test", "Calibrado", "Haz el test de evaluación") { l -> l.any { it.workout.startsWith("Test de evaluación") && it.duration >= 585 } },
        Badge("zone", "En la zona", "Cumple la zona ≥ 80 % en un entrenamiento de 20′ o más") { l -> l.any { it.targetSec >= 1200 && (compliance(it) ?: 0) >= 80 } },
        Badge("5k", "5K", "Corre 5 km en un entrenamiento") { l -> l.any { it.distM >= 5000 } },
        Badge("10k", "10K", "Corre 10 km en un entrenamiento") { l -> l.any { it.distM >= 10000 } },
        Badge("21k", "Media maratón", "Corre 21,1 km en un entrenamiento") { l -> l.any { it.distM >= 21097 } },
        Badge("42k", "Maratonista", "Corre 42,2 km en un entrenamiento") { l -> l.any { it.distM >= 42195 } },
        Badge("10runs", "Constancia", "Completa 10 entrenamientos") { runs(it) >= 10 },
        Badge("50runs", "Hábito", "Completa 50 entrenamientos") { runs(it) >= 50 },
        Badge("100km", "100 km", "Suma 100 km") { km(it) >= 100 },
        Badge("500km", "500 km", "Suma 500 km") { km(it) >= 500 },
        Badge("1000km", "1000 km", "Suma 1000 km") { km(it) >= 1000 },
        Badge("streak4", "Un mes firme", "4 semanas seguidas cumpliendo") { longestStreak(it) >= 4 },
        Badge("streak12", "Imparable", "12 semanas seguidas cumpliendo") { longestStreak(it) >= 12 },
        Badge("early", "Madrugador", "Entrena antes de las 7:00") { l -> l.any { Instant.ofEpochMilli(it.id).atZone(zone).hour < 7 && it.duration >= 600 } },
        Badge("long", "Fondista", "Entrena 90′ o más de una vez") { l -> l.any { it.duration >= 5400 } },
    )

    fun earned(all: List<Session>): Set<String> = badges.filter { it.earned(all) }.map { it.id }.toSet()

    /** Resumen post-entreno: lo nuevo que logró esta sesión. */
    data class Summary(val xp: Int, val compliance: Int?, val newBadges: List<Badge>, val newRecords: List<Record>, val levelUp: Boolean, val level: Level)

    fun summary(all: List<Session>, s: Session): Summary {
        val before = all.filter { it.id != s.id }
        val nb = earned(all) - earned(before)
        val oldRec = records(before).associate { it.label to it.value }
        val newRec = records(all).filter { it.sessionId == s.id && oldRec[it.label] != it.value }
        val lvl = levelInfo(all)
        return Summary(xp(s), compliance(s), badges.filter { it.id in nb }, newRec, level(totalXp(before)) < lvl.n, lvl)
    }
}
