package app.zona

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.DayOfWeek.*
import java.time.LocalDate

class TrainingTest {
    private val hr = ZoneSet.fromHrMax(200) // 120 / 140 / 172 / 184

    @Test fun zoneLevelsIncludingWhite() {
        assertEquals(-1, hr.level(110.0))
        assertEquals(0, hr.level(130.0))
        assertEquals(1, hr.level(165.0))
        assertEquals(2, hr.level(175.0))
        assertEquals(3, hr.level(190.0))
        assertNull(hr.level(0.0))
        assertEquals(hr, ZoneSet.decode(hr.encode()))
    }

    @Test fun vdotMatchesDanielsTables() {
        assertEquals(38.3, Vdot.of(5000.0, 25 * 60), 0.15)   // 5K 25:00 ≈ VDOT 38.3
        assertEquals(50.0, Vdot.of(10000.0, 2481), 0.3)       // tabla Daniels: VDOT 50 ≈ 10K 41:21
        val v = Vdot.of(10000.0, 55 * 60)
        assertEquals(55 * 60.0, Vdot.raceSec(v, 10000.0).toDouble(), 3.0)
        val z = ZoneSet.fromVdot(v)
        assertTrue(z.t.zipWithNext().all { (a, b) -> b > a })
        // la carrera de 10K (≈ 90-92 % VO2max) cae en roja/amarilla alta, el trote fácil en verde
        assertTrue(z.level(10000.0 / (55 * 60))!! >= 2)
        assertEquals(1, z.level(Vdot.speed(v, 0.70)))
    }

    @Test fun assessmentIs12MinAndCalibrates() {
        val w = Workouts.assessment()
        assertEquals(720, w.totalSeconds)
        assertTrue(w.isAssessment)
        // pulso por etapa: 100,120,135,150,165,180,130
        val stageHr = listOf(100, 120, 135, 150, 165, 180, 130)
        val perSec = w.steps.flatMapIndexed { i, s -> List(s.seconds) { stageHr[i].toDouble() } }
        val e = assessmentStages(w, perSec)
        assertEquals(listOf(120.0, 135.0, 150.0, 165.0, 180.0), e)
        val z = ZoneSet.fromAssessment(Mode.HR, e)!!
        assertEquals(listOf(116.4, 142.5, 157.5, 172.5), z.t.map { Math.round(it * 10) / 10.0 })
        assertNull(ZoneSet.fromAssessment(Mode.HR, listOf(0.0, 1.0, 2.0, 3.0, 4.0)))
    }

    private fun intenseShare(ws: List<Workout>): Double {
        val all = ws.sumOf { it.totalSeconds }.toDouble()
        val hard = ws.sumOf { w -> w.steps.filter { it.zone == Zone.YELLOW || it.zone == Zone.RED || it.name.contains("maratón") }.sumOf { it.seconds } }
        return hard / all
    }

    @Test fun planByRaceDateEndsOnRaceDayOnChosenDays() {
        val race = LocalDate.of(2027, 3, 14) // domingo
        val g = Goal(Distance.K10, 55 * 60, race, true, setOf(TUESDAY, THURSDAY, SATURDAY), currentMin = 120)
        val p = Plans.build(g)
        assertEquals(race, p.last().date)
        assertTrue(p.last().workout.name.startsWith("Día de carrera"))
        assertTrue(p.first().workout.isAssessment)
        assertEquals(2, p.count { it.workout.isAssessment })
        assertTrue(p.dropLast(1).all { it.date.dayOfWeek in g.days })
        assertEquals(10, p.map { it.week }.distinct().size)
        assertEquals(p.size, p.map { it.workout.id }.toSet().size)
        assertEquals(Goal.decode(g.encode()), g)
        // los 2 días antes de la carrera, solo trote suave
        assertTrue(p.filter { it.date >= race.minusDays(2) && it.date < race }.all { it.workout.name.startsWith("Fácil") })
        // ninguna sesión dura el día antes de la tirada larga
        val byDate = p.associateBy { it.date }
        p.filter { it.workout.id.endsWith("-l") }.forEach { l ->
            val prev = byDate[l.date.minusDays(1)]?.workout?.name ?: ""
            assertFalse(prev, prev.startsWith("Umbral") || prev.startsWith("Intervalos"))
        }
    }

    @Test fun evidenceRules() {
        for (d in Distance.entries) for (n in 2..6) for (cur in listOf(0, 90, 200)) {
            val days = DayOfWeek.entries.take(n).toSet()
            val g = Goal(d, (d.km * 330).toInt(), LocalDate.of(2027, 1, 4), false, days, cur)
            val vol = Plans.weeklyMinutes(g)
            // progresión ≤ 10 % semana a semana (salvo vuelta de descarga, que compara con 2 semanas antes)
            vol.zipWithNext().forEachIndexed { i, (a, b) ->
                if (b > a) assertTrue("$d $n $cur sem ${i + 2}: $a→$b", b <= maxOf(a * 1.10, vol.getOrElse(i - 1) { a } * 1.10) + 5)
            }
            // afinamiento: semana de carrera ≤ 50 % del pico; maratón 3 semanas de bajada estricta
            val peak = vol.dropLast(g.taperWeeks).max()
            val taper = vol.takeLast(g.taperWeeks)
            assertTrue("$d taper $taper", taper.zipWithNext().all { (a, b) -> b < a } && taper.first() < peak)
            assertTrue(vol.last() <= peak * 0.5)
            val plan = Plans.build(g).map { it.workout }.filter { !it.isFree && !it.isAssessment && !it.name.startsWith("Fuerza") }
            // ~80/20: ≤ 20 % del tiempo en amarilla/roja
            assertTrue("$d $n $cur: ${intenseShare(plan)}", intenseShare(plan) <= 0.20)
            // tirada larga ≤ 150′
            assertTrue(plan.filter { it.id.endsWith("-l") }.all { it.totalSeconds <= 150 * 60 })
        }
    }

    @Test fun marathonPlanIsProfessional() {
        val g = Goal(Distance.FULL, 4 * 3600, LocalDate.of(2027, 1, 6), false, setOf(MONDAY, WEDNESDAY, FRIDAY, SATURDAY, SUNDAY), 200)
        val p = Plans.build(g)
        assertEquals(LocalDate.of(2027, 1, 4), p.first().date) // lunes de esa semana
        assertEquals(16, p.last().week)
        assertNotNull(Plans.byId(g, p[5].workout.id))
        val names = p.map { it.workout.name }
        assertTrue(names.any { it.startsWith("Umbral") || it.startsWith("Tempo") })
        assertTrue(names.any { it.startsWith("Ritmo maratón") })
        assertTrue(names.any { it.startsWith("Medio-largo") })
        assertTrue(names.any { it.contains("a ritmo maratón") })
        assertTrue(p.filter { it.workout.id.endsWith("-l") }.maxOf { it.workout.totalSeconds / 60 } in 120..150)
    }

    @Test fun shortRacePlansHaveSpeedWork() {
        for (d in listOf(Distance.K5, Distance.K10)) {
            val g = Goal(d, (d.km * 330).toInt(), LocalDate.of(2027, 1, 4), false, setOf(TUESDAY, THURSDAY, SATURDAY, SUNDAY), 150)
            val names = Plans.build(g).map { it.workout.name }
            assertTrue(d.label, names.any { it.startsWith("Intervalos") })
            assertTrue(d.label, names.any { it.startsWith("Velocidad") })
            assertTrue(d.label, names.any { it.startsWith("Ritmo ${d.label}") })
            assertTrue(d.label, names.any { it.contains("aceleraciones") })
        }
    }

    @Test fun researchDrivenAdditions() {
        val g = Goal(Distance.FULL, 4 * 3600, LocalDate.of(2027, 5, 2), true, setOf(TUESDAY, THURSDAY, SATURDAY, SUNDAY), 180, strength = true)
        assertEquals(3, g.taperWeeks)
        assertEquals(Goal.decode(g.encode()), g)
        val p = Plans.build(g)
        val strength = p.filter { it.workout.name.startsWith("Fuerza") }
        assertTrue(strength.isNotEmpty())
        assertTrue(strength.groupBy { it.week }.values.all { it.size <= 2 })
        assertTrue(strength.none { it.week == 16 })                    // nada en semana de carrera
        assertTrue(strength.filter { it.week in 14..15 }.all { it.workout.name.startsWith("Fuerza suave") })
        // ningún par de sesiones duras en días seguidos si hay alternativa (5 días: ma, mi, ju, sá, do)
        val g5 = Goal(Distance.FULL, 4 * 3600, LocalDate.of(2027, 5, 2), true, setOf(TUESDAY, WEDNESDAY, THURSDAY, SATURDAY, SUNDAY), 200)
        val hard = Plans.build(g5).filter { it.workout.name.let { n -> n.startsWith("Tempo") || n.startsWith("Umbral") || n.startsWith("Ritmo") || n.startsWith("Largo") } }
        val dates = hard.map { it.date }.toSet()
        assertTrue(hard.filter { it.week in 9..13 }.none { it.date.plusDays(1) in dates })
        assertTrue(Plans.build(g5).groupBy { it.week }.values.all { wk -> wk.count { it.workout.name.contains("aceleraciones") } <= 1 })
        // aceleraciones fuera de la fase base
        assertTrue(p.any { it.week > 6 && it.workout.name.contains("aceleraciones") })
        // Tanda 2011: 80 km/sem a 5:30 → 4:50/km
        assertEquals(290.0, Plans.tandaPaceSecKm(80.0, 330.0), 1.0)
        assertNotNull(Plans.tandaMarathonSec(g))
        // 10K: ritmo de carrera en el final de la fase específica
        val k10 = Goal(Distance.K10, 50 * 60, LocalDate.of(2027, 3, 14), true, setOf(TUESDAY, THURSDAY, SATURDAY, SUNDAY), 150)
        assertTrue(Plans.build(k10).filter { it.week in 7..8 }.any { it.workout.name.startsWith("Ritmo 10K") })
    }

    @Test fun couchTo5k() {
        val g = Goal(Distance.K5, 0, LocalDate.of(2027, 1, 4), false, setOf(MONDAY, WEDNESDAY, FRIDAY), type = GoalType.START)
        val p = Plans.build(g)
        assertEquals(27, p.size) // 9 semanas × 3
        assertTrue(p.none { it.workout.isAssessment })
        val w1 = p.first().workout
        assertEquals(8, w1.steps.count { it.zone == Zone.BLUE && it.seconds == 60 })
        val last = p.last().workout
        assertEquals(1800, last.steps.filter { it.zone != null }.sumOf { it.seconds })
        assertEquals(Goal.decode(g.encode()), g)
    }

    @Test fun fitnessAndWeightReachGuidelines() {
        val fit = Goal(Distance.K5, 0, LocalDate.of(2027, 1, 4), false, setOf(TUESDAY, THURSDAY, SATURDAY, SUNDAY), 120, type = GoalType.FIT)
        assertTrue(Plans.weeklyMinutes(fit).max() >= 150) // OMS
        val wl = Goal(Distance.K5, 0, LocalDate.of(2027, 1, 4), false, DayOfWeek.entries.take(5).toSet(), 180, type = GoalType.WEIGHT)
        assertTrue(Plans.weeklyMinutes(wl).max() >= 250) // ACSM
        val p = Plans.build(wl)
        assertTrue(p.any { it.workout.name.startsWith("Fartlek") })
        assertTrue(intenseShare(p.map { it.workout }.filter { !it.isAssessment }) <= 0.20)
        assertNull(fit.goalVdot)
    }

    @Test fun coachAnnouncesZoneChangesAndWarns() {
        val c = Coach(graceSec = 5, repeatSec = 30)
        val w = Workout("x", "x", listOf(Step(Zone.BLUE, 10, "Calentamiento"), Step(Zone.GREEN, 100, "Base"), Step(Zone.BLUE, 60, "Enfriamiento")))
        assertEquals("Calentamiento. Zona azul, 10 segundos.", c.tick(1, w, 0, 0.0).single())
        (2..9).forEach { c.tick(it, w, 0, 0.0) }
        assertEquals("Acelera a zona verde. 1 minuto 40.", c.tick(10, w, 0, 0.0).single())
        val warns = (11..16).flatMap { c.tick(it, w, 0, 0.0) }
        assertEquals(listOf("Acelera. Sube a zona verde."), warns)
        assertEquals(listOf("Bien, estás en zona verde."), c.tick(17, w, 1, 0.0))
        val down = (18..24).flatMap { c.tick(it, w, 3, 0.0) }
        assertTrue(down.single().startsWith("Baja el ritmo"))
        assertEquals("Baja a zona azul. 1 minuto.", c.tick(110, w, 0, 0.0).first())
        // blanca (-1) también pide subir
        val white = (111..120).flatMap { c.tick(it, w, -1, 0.0) }
        assertEquals(listOf("Acelera. Sube a zona azul."), white)
    }

    @Test fun coachMiCoachCues() {
        val c = Coach()
        val w = Workout("x", "x", listOf(Step(Zone.GREEN, 300, "Base"), Step(Zone.RED, 240, "Serie"), Step(Zone.BLUE, 300, "Suave")))
        val said = (1..840).associateWith { c.tick(it, w, null, 0.0) }.filterValues { it.isNotEmpty() }
        assertEquals(listOf("En 10 segundos, zona roja."), said[290])
        assertEquals(listOf("En 10 segundos, zona azul."), said[530])
        assertEquals(listOf("Mitad del entrenamiento. Sigue así."), said[420])
        assertEquals(listOf("Último minuto."), said[780])
    }

    @Test fun coachKmAndFinish() {
        val c = Coach()
        val w = Workout("x", "x", listOf(Step(null, 10, "A")))
        c.tick(1, w, null, 0.0)
        assertEquals(listOf("Entrenamiento completado. Buen trabajo.", "Kilómetro 1. Ritmo 5 minutos 30."), c.tick(330, w, null, 1001.0))
        assertTrue(c.tick(331, w, null, 1100.0).isEmpty())
    }

    @Test fun formats() {
        assertEquals("5:00", fmtPace(1000.0 / 300))
        assertEquals("--:--", fmtPace(0.0))
        assertEquals("1:02:03", fmtTime(3723))
        assertEquals(3300, parseClock("55:00"))
        assertEquals(6300, parseClock("1:45:00"))
        assertNull(parseClock("abc"))
        assertEquals(183, hrMaxFromAge(36))
        assertEquals(111.2, haversineM(0.0, 0.0, 0.001, 0.0), 0.5)
    }

    @Test fun gattHeartRate() {
        assertEquals(72, Gatt.parseHr(byteArrayOf(0, 72)))
        assertEquals(300, Gatt.parseHr(byteArrayOf(1, 0x2C, 0x01)))
        assertNull(Gatt.parseHr(byteArrayOf(0)))
    }

    @Test fun gattRsc() {
        val b = byteArrayOf(7, 0x00, 0x03, 170.toByte(), 120, 0, 0x39, 0x30, 0, 0)
        val r = Gatt.parseRsc(b)!!
        assertEquals(3.0, r.speedMs, 1e-9)
        assertEquals(170, r.cadence)
        assertEquals(1.2, r.strideM!!, 1e-9)
        assertEquals(1234.5, r.totalM!!, 1e-9)
        assertTrue(r.running)
        assertNull(Gatt.parseRsc(byteArrayOf(0, 1)))
    }
}
