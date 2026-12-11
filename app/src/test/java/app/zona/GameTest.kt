package app.zona

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class GameTest {
    private fun at(d: LocalDate, hour: Int = 18) = d.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Sesión a ritmo constante [secKm] durante [min] minutos. */
    private fun run(d: LocalDate, min: Int, secKm: Int = 360, inZone: Int = 0, target: Int = 0, name: String = "Fácil", hour: Int = 18): Session {
        val n = min * 60
        val t = (1..n).toList()
        val dist = t.map { it * 1000.0 / secKm }
        return Session(at(d, hour), name, 190, n, dist.last(), 140, 160, intArrayOf(0, n, 0, 0), t, List(n) { 140 }, List(n) { 1000.0 / secKm },
            List(n) { 0 }, dist, emptyList(), inZone, target)
    }

    private val mon = LocalDate.of(2027, 1, 4)

    @Test fun levelsAndXp() {
        assertEquals(1, Game.level(0))
        assertEquals(2, Game.level(120))
        assertEquals(1, Game.level(119))
        assertEquals(3, Game.level(360))
        val s = run(mon, 30, 360, inZone = 1200, target = 1500) // 5 km
        assertEquals(30 + 20 + 50, Game.xp(s))
        assertEquals(80, Game.compliance(s))
    }

    @Test fun weeklyStreakAndChallenge() {
        val all = (0..3).flatMap { w -> listOf(run(mon.plusWeeks(w.toLong()), 35), run(mon.plusWeeks(w.toLong()).plusDays(2), 35)) }
        val today = mon.plusWeeks(3).plusDays(4)
        assertEquals(4, Game.streakWeeks(all, today))
        // semana actual sin cumplir todavía no rompe la racha
        assertEquals(4, Game.streakWeeks(all, mon.plusWeeks(4).plusDays(1)))
        assertEquals(4, Game.longestStreak(all))
        // reto: +5 % sobre la semana anterior (70′ → 75′)
        assertEquals(75, Game.weeklyTarget(all, mon.plusWeeks(4), null))
        assertEquals(200, Game.weeklyTarget(all, mon.plusWeeks(4), 200))
        assertEquals(60, Game.weeklyTarget(emptyList(), mon, null))
    }

    @Test fun recordsFromSlidingWindow() {
        val s = run(mon, 40, 300) // 8 km a 5:00/km
        assertEquals(300, Game.bestEffort(s, 1000.0))
        assertEquals(1500, Game.bestEffort(s, 5000.0))
        assertNull(Game.bestEffort(s, 10000.0))
        val labels = Game.records(listOf(s)).map { it.label }
        assertTrue("Mejor 5K" in labels && "Más larga" in labels && "Mejor 10K" !in labels)
    }

    @Test fun badgesAndSummary() {
        val first = run(mon, 30, 360)
        assertEquals(setOf("first", "5k"), Game.earned(listOf(first)))
        val second = run(mon.plusDays(2), 70, 330, inZone = 3500, target = 4000, hour = 6) // 12,7 km, 88 %, temprano
        val sum = Game.summary(listOf(first, second), second)
        val ids = sum.newBadges.map { it.id }.toSet()
        assertTrue(ids.containsAll(listOf("10k", "zone", "early")))
        assertFalse("first" in ids)
        assertTrue(sum.newRecords.any { it.label == "Mejor 10K" })
        assertTrue(sum.newRecords.any { it.label == "Mejor 1 km" }) // más rápido que la primera
        assertEquals(88, sum.compliance)
    }
}
