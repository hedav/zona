package app.zona

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.*

/** Las 4 zonas de color. Por debajo de azul está la "blanca" (nivel -1). */
enum class Zone(val label: String, val argb: Long) {
    BLUE("azul", 0xFF2F80ED), GREEN("verde", 0xFF27AE60), YELLOW("amarilla", 0xFFE2B33C), RED("roja", 0xFFEB5757);
}
const val WHITE_ARGB = 0xFFE8ECF1

enum class Mode { HR, PACE }

/** Umbrales ascendentes: blanca|azul, azul|verde, verde|amarilla, amarilla|roja. HR en ppm, PACE en m/s. */
data class ZoneSet(val mode: Mode, val t: List<Double>) {
    init { require(t.size == 4) }

    /** -1 = blanca, 0..3 = azul..roja, null = sin dato. */
    fun level(v: Double): Int? = if (v <= 0) null else t.count { v >= it } - 1

    fun lo(z: Zone) = t[z.ordinal]
    fun hi(z: Zone): Double? = t.getOrNull(z.ordinal + 1)

    fun rangeText(z: Zone): String = when (mode) {
        Mode.HR -> "${lo(z).roundToInt()}–${hi(z)?.roundToInt() ?: "máx"} ppm"
        Mode.PACE -> "${fmtPace(lo(z))}–${hi(z)?.let { fmtPace(it) } ?: "más rápido"} /km"
    }

    fun encode() = mode.name + ":" + t.joinToString(",")

    companion object {
        fun decode(s: String?): ZoneSet? = runCatching {
            val (m, v) = s!!.split(":"); ZoneSet(Mode.valueOf(m), v.split(",").map { it.toDouble() })
        }.getOrNull()

        /** %FCmáx: blanca <60, azul 60–70, verde 70–86 (fácil a maratón), amarilla 86–92 (umbral), roja ≥92 (VO2max) — %FCmáx de Daniels. */
        fun fromHrMax(max: Int) = ZoneSet(Mode.HR, listOf(.60, .70, .86, .92).map { it * max })

        /**
         * Zonas de ritmo desde VDOT, en % de VO2max (Daniels): azul 59–66 (recuperación), verde 66–84 (fácil a maratón;
         * la parte alta es el ritmo de maratón, como en miCoach), amarilla 84–92 (umbral y 10K), roja ≥ 92 (5K, I y R).
         */
        fun fromVdot(vdot: Double) = ZoneSet(Mode.PACE, listOf(.59, .66, .84, .92).map { Vdot.speed(vdot, it) })

        /**
         * Zonas desde el test de evaluación: [e] = valor medio de las etapas de esfuerzo 5..9 de 10.
         * Azul ≈ esfuerzo 5–6, verde ≈ 7, amarilla ≈ 8, roja ≈ 9.
         */
        fun fromAssessment(mode: Mode, e: List<Double>): ZoneSet? {
            if (e.size != 5 || e.any { it <= 0 }) return null
            val t = listOf(e[0] * 0.97, (e[1] + e[2]) / 2, (e[2] + e[3]) / 2, (e[3] + e[4]) / 2)
            if (t.zipWithNext().any { (a, b) -> b <= a }) return null
            return ZoneSet(mode, t)
        }
    }
}

data class Step(val zone: Zone?, val seconds: Int, val name: String)

data class Workout(val id: String, val name: String, val steps: List<Step>) {
    val totalSeconds get() = steps.sumOf { it.seconds }
    val isFree get() = steps.isEmpty()
    val isAssessment get() = id.startsWith(ASSESSMENT)

    /** Paso activo y segundos que le quedan, o null si es libre o ya terminó. */
    fun stepAt(elapsed: Int): Triple<Int, Step, Int>? {
        var end = 0
        steps.forEachIndexed { i, s ->
            end += s.seconds
            if (elapsed < end) return Triple(i, s, end - elapsed)
        }
        return null
    }
}

const val ASSESSMENT = "evaluacion"

object Workouts {
    fun free() = Workout("libre", "Carrera libre", emptyList())

    /** Test de 12′ como el del manual: de caminar a esfuerzo 9/10 por etapas y 2′15″ de enfriamiento. */
    fun assessment(id: String = ASSESSMENT) = Workout(id, "Test de evaluación (12′)", listOf(
        Step(null, 120, "Camina a paso rápido. Esfuerzo 4 de 10"),
        Step(null, 120, "Trote muy suave. Esfuerzo 5 de 10"),
        Step(null, 90, "Trote cómodo. Esfuerzo 6 de 10"),
        Step(null, 90, "Ritmo moderado. Esfuerzo 7 de 10"),
        Step(null, 90, "Ritmo fuerte. Esfuerzo 8 de 10"),
        Step(null, 75, "Casi al máximo. Esfuerzo 9 de 10"),
        Step(null, 135, "Enfriamiento. Camina y recupera"),
    ))

    val singles by lazy {
        listOf(free(), assessment(), Plans.recovery("s-rec", 20), Plans.easy("s-easy", 30), Plans.easyStrides("s-str", 35),
            Plans.fartlek("s-fart", 40), Plans.threshold("s-tempo", 200, 1.0), Plans.intervals("s-int", 250), Plans.reps("s-rep", 200),
            Plans.long("s-long", 60))
    }
}

// ---------------- VDOT (Daniels & Gilbert, "Oxygen Power", 1979) ----------------

object Vdot {
    /** Costo de O2 (ml/kg/min) a una velocidad v en m/min. */
    fun vo2(v: Double) = -4.60 + 0.182258 * v + 0.000104 * v * v
    /** Fracción de VO2max sostenible durante t minutos. */
    fun frac(t: Double) = 0.8 + 0.1894393 * exp(-0.012778 * t) + 0.2989558 * exp(-0.1932605 * t)
    fun of(distM: Double, sec: Int): Double { val t = sec / 60.0; return vo2(distM / t) / frac(t) }
    /** Velocidad (m/s) que cuesta [f]·VDOT de oxígeno. */
    fun speed(vdot: Double, f: Double): Double {
        val o = vdot * f
        return (-0.182258 + sqrt(0.182258 * 0.182258 + 4 * 0.000104 * (4.60 + o))) / (2 * 0.000104) / 60
    }
    /** Tiempo de carrera predicho (s) por bisección. */
    fun raceSec(vdot: Double, distM: Double): Int {
        var lo = 60.0; var hi = 60.0 * 600
        repeat(60) { val m = (lo + hi) / 2; if (of(distM, m.toInt()) > vdot) lo = m else hi = m }
        return hi.roundToInt()
    }
}

// ---------------- Objetivo y plan ----------------

/** Tipos de plan, como en miCoach (Learn to Run, Be Fit, Lose Weight, Run a Race / Finish Faster). */
enum class GoalType(val label: String, val desc: String) {
    START("Empezar a correr", "De caminar a 30′ seguidos en 9 semanas"),
    FIT("Estar en forma", "Llegar a 150–300′ de ejercicio por semana"),
    WEIGHT("Bajar de peso", "Más tiempo en verde: hasta 250′+ por semana"),
    RACE("Correr una carrera", "5K, 10K, media maratón o maratón con tiempo objetivo"),
}

/** Semanas de plan estándar, tope de volumen semanal (min) y tope de tirada larga (min) por distancia. */
enum class Distance(val km: Double, val label: String, val weeks: Int, val peakMin: Int, val longMax: Int) {
    K5(5.0, "5K", 8, 240, 75), K10(10.0, "10K", 10, 270, 90),
    HALF(21.0975, "Media maratón", 12, 330, 120), FULL(42.195, "Maratón", 16, 420, 150),
}

/**
 * Asistente como el de miCoach (tipo, distancia, tiempo/ritmo, fecha de carrera o de inicio, días) + lo que la evidencia pide:
 * volumen actual (para progresar sin lesionarse) y una marca reciente opcional (para entrenar a tu nivel actual, no al objetivo).
 */
data class Goal(
    val dist: Distance, val targetSec: Int, val date: LocalDate, val byRaceDate: Boolean, val days: Set<DayOfWeek>,
    val currentMin: Int = 0, val recentDist: Distance? = null, val recentSec: Int = 0, val type: GoalType = GoalType.RACE,
    val strength: Boolean = false,
) {
    /** Semanas de afinamiento: maratón 3 (Smyth & Lawlor 2021), resto 2 (Bosquet 2007). */
    val taperWeeks get() = if (!isRace) 0 else if (dist == Distance.FULL) 3 else 2
    val isRace get() = type == GoalType.RACE
    val weeks get() = when (type) { GoalType.START -> 9; GoalType.FIT, GoalType.WEIGHT -> 10; GoalType.RACE -> dist.weeks }
    val speedMs get() = if (targetSec > 0) dist.km * 1000 / targetSec else 0.0
    val goalVdot: Double? get() = if (isRace && targetSec > 0) Vdot.of(dist.km * 1000, targetSec) else null
    val currentVdot: Double? get() = recentDist?.takeIf { recentSec > 0 }?.let { Vdot.of(it.km * 1000, recentSec) }
    /** Los ritmos se calculan con tu forma actual si la diste; si no, con el objetivo. */
    val trainingVdot: Double? get() = currentVdot ?: goalVdot
    val firstMonday: LocalDate get() =
        if (isRace && byRaceDate) date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(weeks - 1L)
        else date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val title get() = if (isRace) "${dist.label} en ${fmtTime(targetSec)}" else type.label

    fun encode() = listOf(dist.name, targetSec, date, byRaceDate, days.sorted().joinToString("+") { it.value.toString() },
        currentMin, recentDist?.name ?: "", recentSec, type.name, strength).joinToString(";")

    companion object {
        fun decode(s: String?): Goal? = runCatching {
            val p = s!!.split(";")
            Goal(Distance.valueOf(p[0]), p[1].toInt(), LocalDate.parse(p[2]), p[3].toBoolean(),
                p[4].split("+").map { DayOfWeek.of(it.toInt()) }.toSet(),
                p.getOrNull(5)?.toIntOrNull() ?: 0, p.getOrNull(6)?.takeIf { it.isNotEmpty() }?.let { Distance.valueOf(it) },
                p.getOrNull(7)?.toIntOrNull() ?: 0, p.getOrNull(8)?.let { GoalType.valueOf(it) } ?: GoalType.RACE,
                p.getOrNull(9)?.toBoolean() ?: false)
        }.getOrNull()
    }
}

data class Planned(val date: LocalDate, val week: Int, val workout: Workout)

object Plans {
    private fun r5(x: Double) = (x / 5).roundToInt() * 5
    private fun m(x: Int) = x * 60
    private fun warm() = Step(Zone.BLUE, m(10), "Calentamiento suave")
    private fun cool() = Step(Zone.BLUE, m(5), "Enfriamiento")
    private fun walk(sec: Int, name: String = "Camina") = Step(null, sec, name)

    // ---------- sesiones (tiempo en zonas, como miCoach) ----------

    fun easy(id: String, min: Int) = Workout(id, "Fácil $min′", listOf(Step(Zone.GREEN, m(min), "Carrera fácil en verde")))

    fun recovery(id: String, min: Int) = Workout(id, "Recuperación $min′", listOf(Step(Zone.BLUE, m(min), "Trote muy suave")))

    /** Fácil con 6 aceleraciones de 20″ (ritmo R, técnica y economía). */
    fun easyStrides(id: String, min: Int) = Workout(id, "Fácil $min′ + 6 aceleraciones",
        listOf(Step(Zone.GREEN, m(max(10, min - 8)), "Carrera fácil")) +
            (1..6).flatMap { listOf(Step(Zone.RED, 20, "Aceleración $it de 6"), Step(Zone.BLUE, 60, "Trota")) })

    /** Repeticiones R (velocidad y economía): ≤ 5 % del volumen semanal, 1′ en roja con 2′ de trote (Daniels). */
    fun reps(id: String, weekMin: Int): Workout {
        val n = (weekMin * 0.05).roundToInt().coerceIn(6, 12)
        return Workout(id, "Velocidad $n×1′", listOf(warm()) +
            (1..n).flatMap { listOf(Step(Zone.RED, 60, "Rápido $it de $n"), Step(Zone.BLUE, 120, "Trota")) } + cool())
    }

    /** Intervalos VO2max 4′ en roja con 3′ suaves (Helgerud 2007, 4×4′). ≤ 8 % del volumen (Daniels). */
    fun intervals(id: String, weekMin: Int): Workout {
        val n = (weekMin * 0.08 / 4).roundToInt().coerceIn(2, 6)
        return Workout(id, "Intervalos $n×4′", listOf(warm()) +
            (1..n).flatMap { listOf(Step(Zone.RED, m(4), "Serie $it de $n"), Step(Zone.BLUE, m(3), "Recupera trotando")) } + cool())
    }

    /** Umbral T ≤ 10 % del volumen: "cruise intervals" de 8′ con 1′ al principio, tempo continuo (hasta 20′) al final. */
    fun threshold(id: String, weekMin: Int, progress: Double): Workout {
        val t = (weekMin * 0.10).roundToInt().coerceIn(8, 30)
        val main = if (progress < 0.5 || t < 16) {
            val n = max(1, t / 8)
            Pair("Umbral $n×8′", (1..n).flatMap { listOf(Step(Zone.YELLOW, m(8), "Bloque $it de $n a umbral"), Step(Zone.BLUE, 60, "Pausa trotando")) }.dropLast(1))
        } else {
            val tempo = min(20, t)
            val rest = (t - tempo) / 5 * 5
            Pair("Tempo $tempo′" + (if (rest > 0) " + $rest′" else ""),
                listOf(Step(Zone.YELLOW, m(tempo), "Tempo continuo a umbral")) +
                    (if (rest > 0) listOf(Step(Zone.BLUE, m(3), "Trota"), Step(Zone.YELLOW, m(rest), "Umbral")) else emptyList()))
        }
        return Workout(id, main.first, listOf(warm()) + main.second + cool())
    }

    /** Sesión a ritmo de carrera (fase específica), ≤ 10 % del volumen. */
    fun racePace(id: String, d: Distance, weekMin: Int): Workout {
        val budget = (weekMin * 0.10).roundToInt()
        val (name, steps) = when (d) {
            Distance.K5 -> { val n = (budget / 3).coerceIn(3, 6); "Ritmo 5K $n×3′" to (1..n).flatMap { listOf(Step(Zone.RED, m(3), "A ritmo de 5K, $it de $n"), Step(Zone.BLUE, m(2), "Trota")) } }
            Distance.K10 -> { val n = (budget / 6).coerceIn(2, 4); "Ritmo 10K $n×6′" to (1..n).flatMap { listOf(Step(Zone.YELLOW, m(6), "A ritmo de 10K, $it de $n"), Step(Zone.BLUE, m(2), "Trota")) } }
            Distance.HALF -> { val n = (budget / 10).coerceIn(1, 3); "Ritmo media $n×10′" to (1..n).flatMap { listOf(Step(Zone.YELLOW, m(10), "A ritmo de media maratón, $it de $n"), Step(Zone.BLUE, m(3), "Trota")) } }
            Distance.FULL -> { val mp = r5(weekMin * 0.15).coerceIn(20, 45); "Ritmo maratón $mp′" to listOf(Step(Zone.GREEN, m(mp), "A ritmo de maratón, parte alta de verde")) }
        }
        return Workout(id, name, listOf(warm()) + steps.let { if (it.last().zone == Zone.BLUE && it.last().name == "Trota") it.dropLast(1) else it } + cool())
    }

    /** Tirada larga en verde; en fase específica con un bloque final a ritmo de carrera (media: amarilla; maratón: verde alto). */
    fun long(id: String, min: Int, d: Distance? = null, racePart: Int = 0): Workout {
        if (racePart <= 0 || d == null) return Workout(id, "Largo $min′", listOf(Step(Zone.GREEN, m(min), "Tirada larga en verde")))
        val z = if (d == Distance.FULL) Zone.GREEN else Zone.YELLOW
        val what = if (d == Distance.FULL) "ritmo maratón" else "ritmo de carrera"
        return Workout(id, "Largo $min′ con $racePart′ a $what",
            listOf(Step(Zone.GREEN, m(min - racePart), "Tirada larga en verde"), Step(z, m(racePart), "Final a $what")))
    }

    /** Fartlek de forma física: bloques verde / amarilla. */
    fun fartlek(id: String, min: Int): Workout {
        val n = ((min - 15) / 5).coerceIn(3, 8)
        return Workout(id, "Fartlek $n×(2′+3′)", listOf(warm()) +
            (1..n).flatMap { listOf(Step(Zone.YELLOW, m(2), "Fuerte $it de $n"), Step(Zone.GREEN, m(3), "Suave")) } + cool())
    }

    /**
     * Fuerza + pliometría (Blagrove 2018; Llanos-Lagos 2024): cargas pesadas 3×5–6, saltos y core. ~25′, guiado por voz.
     * [light] = afinamiento: 2 series.
     */
    fun strength(id: String, light: Boolean = false): Workout {
        val sets = if (light) 2 else 3
        val ex = listOf(
            "Sentadilla con peso: 5 a 6 repeticiones pesadas, controladas",
            "Peso muerto rumano: 6 repeticiones pesadas",
            "Sentadilla búlgara: 6 por pierna",
            "Elevación de talones con peso: 10 lentas",
            "Saltos en el sitio, rebote rápido de tobillos",
            "Plancha frontal",
        )
        val work = listOf(45, 45, 60, 45, 20, 30)
        return Workout(id, if (light) "Fuerza suave 15′" else "Fuerza y saltos 25′",
            listOf(Step(null, 300, "Movilidad y activación")) +
                ex.indices.flatMap { e -> (1..sets).flatMap { k -> listOf(Step(null, work[e], "${ex[e]}. Serie $k de $sets"), Step(null, if (e < 3) 90 else 45, "Descansa")) } })
    }

    /** Tanda 2011: ritmo de maratón (s/km) a partir de km/semana [k] y ritmo medio de entrenamiento [p] (s/km). */
    fun tandaPaceSecKm(k: Double, p: Double) = 17.1 + 140.0 * exp(-0.0053 * k) + 0.55 * p

    /** Estimación de maratón con las 8 semanas previas al afinamiento del plan y el ritmo verde medio. */
    fun tandaMarathonSec(g: Goal): Int? {
        val v = g.trainingVdot ?: return null
        val vol = weeklyMinutes(g).dropLast(g.taperWeeks).takeLast(8)
        val speed = Vdot.speed(v, 0.72) // ritmo medio de entrenamiento ≈ mitad de la zona verde
        val km = vol.average() * 60 * speed / 1000
        return (tandaPaceSecKm(km, 1000 / speed) * 42.195).roundToInt()
    }

    // ---------- Empezar a correr: Couch to 5K (NHS), 9 semanas × 3 días ----------

    private val c25k: List<List<Pair<Int, Int>>> = listOf( // (seg corriendo, seg caminando) por bloque
        List(8) { 60 to 90 }, List(6) { 90 to 120 }, List(2) { listOf(90 to 90, 180 to 180) }.flatten(),
        listOf(180 to 90, 300 to 150, 180 to 90, 300 to 0),
    )

    private fun startWorkout(id: String, week: Int, session: Int): Workout {
        val zone = if (week <= 5) Zone.BLUE else Zone.GREEN
        val blocks: List<Pair<Int, Int>> = when (week) {
            in 1..4 -> c25k[week - 1]
            5 -> listOf(listOf(300 to 180, 300 to 180, 300 to 0), listOf(480 to 300, 480 to 0), listOf(1200 to 0))[session]
            6 -> listOf(listOf(300 to 180, 480 to 180, 300 to 0), listOf(600 to 180, 600 to 0), listOf(1500 to 0))[session]
            7 -> listOf(1500 to 0); 8 -> listOf(1680 to 0); else -> listOf(1800 to 0)
        }
        val steps = listOf(walk(300, "Camina rápido para calentar")) +
            blocks.flatMap { (run, w) -> listOfNotNull(Step(zone, run, "Corre suave"), if (w > 0) walk(w) else null) } +
            walk(300, "Camina para enfriar")
        val runMin = blocks.sumOf { it.first } / 60.0
        return Workout(id, "Semana $week · día ${session + 1}: corre %s′".format(if (runMin % 1 == 0.0) "${runMin.toInt()}" else "%.1f".format(runMin)), steps)
    }

    // ---------- volumen ----------

    /**
     * Minutos por semana: semana 1 = tu volumen actual; +10 %/semana máx. (Nielsen 2014); descarga 80 % cada 4ª semana;
     * carrera: afinamiento 65 % y 45 % del pico (Bosquet 2007). Forma física: meta 150–300′ (OMS 2020); peso: 250′+ (ACSM 2009).
     */
    fun weeklyMinutes(g: Goal): List<Int> {
        val w = g.weeks
        val cap = when (g.type) { GoalType.FIT -> 200; GoalType.WEIGHT -> 280; GoalType.START -> 120; GoalType.RACE -> g.dist.peakMin }
        val start = (if (g.currentMin > 0) g.currentMin else 30 * g.days.size.coerceAtLeast(2)).coerceIn(60, cap)
        var build = start.toDouble(); var peak = build
        return (1..w).map { k ->
            val toEnd = w - k // 0 = semana de carrera
            when {
                g.isRace && toEnd < g.taperWeeks -> peak * (if (g.taperWeeks == 3) listOf(0.45, 0.60, 0.80) else listOf(0.45, 0.65))[toEnd]
                k == 1 -> build
                k % 4 == 0 -> build * 0.8
                else -> { build = min(build * 1.10, cap.toDouble()); peak = max(peak, build); build }
            }.let { r5(it) }
        }
    }

    /** Fase de carrera: 1 base, 2 desarrollo, 3 específica (la más dura), 4 afinamiento. */
    fun phase(week: Int, weeks: Int, taper: Int = 2) = when {
        week > weeks - taper -> 4
        week <= max(1, weeks / 4) -> 1
        week <= weeks / 2 -> 2
        else -> 3
    }

    /** Sesiones de calidad por distancia y fase (Daniels: R en desarrollo, I y T en específica, ritmo de carrera al final). */
    private fun qualities(d: Distance, ph: Int, count: Int, id: String, v: Int, prog: Double): List<Workout?> {
        val list: List<Workout?> = when (ph) {
            1 -> listOf(null, null) // base: aceleraciones dentro de un fácil
            2 -> when (d) {
                Distance.K5, Distance.K10 -> listOf(reps("$id-a", v), threshold("$id-b", v, prog))
                Distance.HALF -> listOf(threshold("$id-a", v, prog), reps("$id-b", v))
                Distance.FULL -> listOf(threshold("$id-a", v, prog), null)
            }
            3 -> when (d) {
                Distance.K5 -> listOf(intervals("$id-a", v), threshold("$id-b", v, prog))
                Distance.K10 -> listOf(intervals("$id-a", v), threshold("$id-b", v, prog))
                Distance.HALF -> listOf(threshold("$id-a", v, prog), intervals("$id-b", v))
                Distance.FULL -> listOf(threshold("$id-a", v, prog), racePace("$id-b", d, v))
            }
            else -> listOf(racePace("$id-a", d, v), null)
        }
        return list.take(count)
    }

    fun build(g: Goal): List<Planned> {
        val days = g.days.sorted().ifEmpty { listOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY) }
        val n = days.size
        val weeks = g.weeks
        val vol = weeklyMinutes(g)
        val out = mutableListOf<Planned>()
        val raceDay = if (!g.isRace) null
        else if (g.byRaceDate) g.date else g.firstMonday.plusWeeks(weeks - 1L).with(TemporalAdjusters.nextOrSame(days.last()))
        fun gap(a: DayOfWeek, b: DayOfWeek) = abs(a.value - b.value).let { min(it, 7 - it) }

        for (w in 1..weeks) {
            val v = vol[w - 1]
            val slots = MutableList<Workout?>(n) { null }
            when (g.type) {
                GoalType.START -> days.take(3).indices.forEach { i -> slots[i] = startWorkout("g$w-$i", w, i) }
                GoalType.FIT, GoalType.WEIGHT -> {
                    val each = r5(v.toDouble() / n).coerceAtLeast(20)
                    val longMin = r5(each * (if (g.type == GoalType.WEIGHT) 1.6 else 1.4)).coerceAtMost(90)
                    val rest = r5((v - longMin).toDouble() / max(1, n - 1)).coerceAtLeast(20)
                    for (i in 0 until n) slots[i] = when {
                        i == n - 1 -> long("g$w-l", longMin)
                        i == 1 && w > 2 -> fartlek("g$w-f", rest)
                        w > 2 && n >= 5 && i == 3 -> recovery("g$w-r", min(rest, 30))
                        else -> easy("g$w-e$i", rest)
                    }
                }
                GoalType.RACE -> {
                    val d = g.dist
                    val ph = phase(w, weeks, g.taperWeeks)
                    val lateSpecific = ph == 3 && w > weeks - g.taperWeeks - 2
                    val prog = (w - 1).toDouble() / max(1, weeks - 3)
                    val qCount = when { n >= 4 && ph in 2..3 -> 2; n >= 2 -> 1; else -> 0 }
                    val qs = qualities(d, ph, qCount, "g$w-q", v, prog).let { l ->
                        // más ritmo de carrera al acercarse la competencia (Haugen 2022; Casado 2022)
                        if (lateSpecific && l.size == 2 && d != Distance.FULL) listOf(l[0], racePace("g$w-q-c", d, v)) else l
                    }
                    // tirada larga: ≤ 30 % del volumen y tope por distancia (≤ 150′, Daniels)
                    val longMin = if (n == 1) v else r5(min(v * 0.30, d.longMax.toDouble())).coerceAtLeast(20)
                    val racePart = if (ph == 3 && (d == Distance.HALF || d == Distance.FULL) && w % 2 == 0) r5(longMin * if (d == Distance.FULL) 0.3 else 0.2) else 0
                    val medLong = d == Distance.FULL && n >= 5 && ph in 2..3
                    val qTotal = qs.sumOf { (it?.totalSeconds ?: 0) / 60 }
                    val medMin = if (medLong) r5(longMin * 0.65) else 0
                    val easyCount = max(1, n - 1 - qs.count { it != null } - (if (medLong) 1 else 0))
                    val easyMin = r5((v - longMin - qTotal - medMin).toDouble() / easyCount).coerceIn(20, 60)

                    slots[n - 1] = long("g$w-l", longMin, d, racePart)
                    // días de calidad lo más separados posible entre sí y de la tirada larga
                    // se prueba cada combinación de días y se queda la de mayor separación mínima (día duro / día fácil)
                    fun combos(k: Int, from: Int): List<List<Int>> =
                        if (k == 0) listOf(emptyList()) else (from until n - 1).flatMap { i -> combos(k - 1, i + 1).map { listOf(i) + it } }
                    val qPos = combos(min(qs.size, n - 1), 0).maxByOrNull { c ->
                        val pts = c.map { days[it] } + days[n - 1]
                        pts.flatMapIndexed { i, x -> pts.drop(i + 1).map { y -> gap(x, y) } }.minOrNull() ?: 7
                    } ?: emptyList()
                    qs.forEachIndexed { i, q -> qPos.getOrNull(i)?.let { pos -> slots[pos] = q ?: easyStrides("g$w-s$i", easyMin) } }
                    if (medLong) slots.indexOfFirst { it == null }.takeIf { it >= 0 }?.let { slots[it] = long("g$w-m", medMin).copy(name = "Medio-largo $medMin′") }
                    for (i in 0 until n) if (slots[i] == null) slots[i] = if (n >= 5 && i == 0) recovery("g$w-r", min(easyMin, 40)) else easy("g$w-e$i", easyMin)
                    // aceleraciones todo el año en un fácil (Haugen 2022), salvo semana de carrera
                    if (ph != 1 && w < weeks && slots.none { it?.name?.contains("aceleraciones") == true }) slots.indexOfFirst { it?.name?.startsWith("Fácil") == true && it.id.contains("-e") }
                        .takeIf { it >= 0 }?.let { slots[it] = easyStrides("g$w-s", easyMin) }
                }
            }
            days.forEachIndexed { i, day ->
                val date = g.firstMonday.plusWeeks(w - 1L).with(TemporalAdjusters.nextOrSame(day))
                val toRace = raceDay?.let { it.toEpochDay() - date.toEpochDay() }
                val wk = when {
                    g.type != GoalType.START && i == 0 && (w == 1 || w == weeks / 2 + 1) -> Workouts.assessment("$ASSESSMENT-g$w")
                    toRace != null && toRace in 1..2 -> easy("g$w-e$i", 20) // nada duro los 2 días antes de la carrera
                    else -> slots[i]
                }
                if (wk != null && (raceDay == null || date < raceDay)) out += Planned(date, w, wk)
            }
            // fuerza 2×/semana en días fáciles (1× en afinamiento, 0 en semana de carrera)
            if (g.strength && g.type != GoalType.START) {
                val inTaper = g.isRace && w > weeks - g.taperWeeks
                val count = if (g.isRace && w == weeks) 0 else if (inTaper) 1 else 2
                val easyDays = out.filter { it.week == w && (it.workout.name.startsWith("Fácil") || it.workout.name.startsWith("Recuperación")) }
                    .map { it.date }.distinct()
                easyDays.take(count).forEachIndexed { k, date -> out += Planned(date, w, strength("g$w-fz$k", inTaper)) }
            }
        }
        if (raceDay != null) out += Planned(raceDay, weeks, Workout("carrera", "Día de carrera: ${g.dist.label} en ${fmtTime(g.targetSec)}", emptyList()))
        return out.filter { it.date >= g.firstMonday }.sortedBy { it.date }
    }

    fun byId(g: Goal?, id: String): Workout? =
        Workouts.singles.firstOrNull { it.id == id } ?: g?.let { build(it) }?.firstOrNull { it.workout.id == id }?.workout
}

/** Media de [values] (índice = segundo-1) en los últimos 40 s de las etapas de esfuerzo 5..9 del test. */
fun assessmentStages(w: Workout, values: List<Double>): List<Double> {
    val ends = w.steps.runningFold(0) { a, s -> a + s.seconds }.drop(1)
    return (1..5).map { i ->
        val end = ends[i]
        val xs = (end - 40 until end).mapNotNull { values.getOrNull(it)?.takeIf { v -> v > 0 } }
        if (xs.size < 10) 0.0 else xs.average()
    }
}

// ---------------- Coach ----------------

/** Coach por voz: decide qué decir en cada segundo. Sin dependencias de Android para poder testearlo. */
class Coach(private val graceSec: Int = 15, private val repeatSec: Int = 40) {
    private var lastStep = -2
    private var lastZone: Zone? = null
    private var outSince = -1
    private var lastWarn = -10_000
    private var warned = false
    private var kmDone = 0
    private var kmStartT = 0
    private var finished = false
    private var halfSaid = false
    private var lastMinSaid = false
    private var preSaidFor = -1

    /** [level] = nivel de zona actual (-1 blanca, 0..3, null sin dato). */
    fun tick(t: Int, w: Workout, level: Int?, distM: Double, hr: Int = 0, kmAlerts: Boolean = true): List<String> {
        val out = mutableListOf<String>()
        val cur = w.stepAt(t)
        if (!w.isFree) {
            val idx = cur?.first ?: -1
            if (idx != lastStep) {
                lastStep = idx
                outSince = -1; warned = false; lastWarn = -10_000
                if (cur != null) {
                    val s = cur.second
                    val z = s.zone
                    val prev = lastZone
                    out += when {
                        z == null -> "${s.name}. ${spokenDuration(s.seconds)}."
                        prev == null || prev == z -> "${s.name}. Zona ${z.label}, ${spokenDuration(s.seconds)}."
                        z.ordinal > prev.ordinal -> "Acelera a zona ${z.label}. ${spokenDuration(s.seconds)}."
                        else -> "Baja a zona ${z.label}. ${spokenDuration(s.seconds)}."
                    }
                    lastZone = z ?: lastZone
                } else if (!finished) {
                    finished = true
                    out += "Entrenamiento completado. Buen trabajo."
                }
            }
        }
        // avisos como miCoach: 10″ antes de cada cambio de zona, mitad y último minuto
        if (!w.isFree && cur != null) {
            val (idx, step, left) = cur
            val next = w.steps.getOrNull(idx + 1)
            if (left == 10 && step.seconds >= 60 && next?.zone != null && next.zone != step.zone && preSaidFor != idx) {
                preSaidFor = idx
                out += "En 10 segundos, zona ${next.zone.label}."
            }
            val total = w.totalSeconds
            if (!halfSaid && total >= 600 && t == total / 2) { halfSaid = true; out += "Mitad del entrenamiento. Sigue así." }
            if (!lastMinSaid && total >= 600 && t == total - 60) { lastMinSaid = true; out += "Último minuto." }
        }
        val target = cur?.second?.zone
        if (target != null && level != null) {
            if (level == target.ordinal) {
                if (warned) out += "Bien, estás en zona ${target.label}."
                outSince = -1; warned = false; lastWarn = -10_000
            } else {
                if (outSince < 0) outSince = t
                if (t - outSince >= graceSec && t - lastWarn >= repeatSec) {
                    lastWarn = t; warned = true
                    out += if (level < target.ordinal) "Acelera. Sube a zona ${target.label}." else "Baja el ritmo a zona ${target.label}."
                }
            }
        }
        val km = (distM / 1000).toInt()
        if (km > kmDone) {
            val split = t - kmStartT
            kmDone = km; kmStartT = t
            if (kmAlerts) out += "Kilómetro $km. Ritmo ${spokenDuration(split)}." + (if (hr > 0) " Pulso $hr." else "")
        }
        return out
    }
}

// ---------------- utilidades ----------------

fun spokenDuration(sec: Int): String {
    val m = sec / 60; val s = sec % 60
    return when {
        m == 0 -> "$s segundos"
        s == 0 -> if (m == 1) "1 minuto" else "$m minutos"
        else -> "${if (m == 1) "1 minuto" else "$m minutos"} $s"
    }
}

fun fmtTime(sec: Int): String {
    val h = sec / 3600; val m = sec % 3600 / 60; val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

/** Ritmo en min/km a partir de m/s. */
fun fmtPace(speedMs: Double): String {
    if (speedMs < 0.5) return "--:--"
    val secKm = (1000 / speedMs).roundToInt()
    return "%d:%02d".format(secKm / 60, secKm % 60)
}

/** "1:45:00", "45:00" o "4:48" → segundos. */
fun parseClock(s: String): Int? {
    val p = s.trim().split(":").map { it.toIntOrNull() ?: return null }
    return when (p.size) { 2 -> p[0] * 60 + p[1]; 3 -> p[0] * 3600 + p[1] * 60 + p[2]; else -> null }?.takeIf { it > 0 }
}

fun hrMaxFromAge(age: Int) = (208 - 0.7 * age).roundToInt() // Tanaka

fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(lat2 - lat1); val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
    return 2 * r * asin(sqrt(a))
}

/** Parsers de los perfiles Bluetooth estándar (GATT). */
object Gatt {
    const val HR_SERVICE = "0000180d-0000-1000-8000-00805f9b34fb"
    const val HR_MEASUREMENT = "00002a37-0000-1000-8000-00805f9b34fb"
    const val RSC_SERVICE = "00001814-0000-1000-8000-00805f9b34fb"
    const val RSC_MEASUREMENT = "00002a53-0000-1000-8000-00805f9b34fb"
    const val CCC = "00002902-0000-1000-8000-00805f9b34fb"

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun u32(b: ByteArray, i: Int) = u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)

    fun parseHr(b: ByteArray): Int? {
        if (b.size < 2) return null
        return if (u8(b, 0) and 1 == 1) { if (b.size < 3) null else u16(b, 1) } else u8(b, 1)
    }

    data class Rsc(val speedMs: Double, val cadence: Int, val strideM: Double?, val totalM: Double?, val running: Boolean)

    fun parseRsc(b: ByteArray): Rsc? {
        if (b.size < 4) return null
        val f = u8(b, 0)
        var i = 4
        var stride: Double? = null
        var total: Double? = null
        if (f and 1 != 0 && b.size >= i + 2) { stride = u16(b, i) / 100.0; i += 2 }
        if (f and 2 != 0 && b.size >= i + 4) { total = u32(b, i) / 10.0 }
        return Rsc(u16(b, 1) / 256.0, u8(b, 3), stride, total, f and 4 != 0)
    }
}
