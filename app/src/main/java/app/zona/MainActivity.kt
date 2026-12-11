package app.zona

import android.Manifest
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.*

private val Bg = Color(0xFF0E1116)
private val Card = Color(0xFF181C23)
private val Dim = Color(0xFF8A93A3)
private val White = Color(WHITE_ARGB)
fun Zone.color() = Color(argb)
fun levelColor(l: Int?) = when (l) { null -> Color(0xFF2A2F38); -1 -> White; else -> Zone.entries[l].color() }
fun levelLabel(l: Int?) = when (l) { null -> "sin dato"; -1 -> "blanca"; else -> Zone.entries[l].label }
private val es = Locale("es")

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Zone.GREEN.color(), background = Bg, surface = Card)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { App() }
            }
        }
    }
}

private fun perms(): Array<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    if (Build.VERSION.SDK_INT >= 29) add(Manifest.permission.ACTIVITY_RECOGNITION)
    if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

@Composable
fun App() {
    val ctx = LocalContext.current
    val live by Run.live.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf("") }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    LaunchedEffect(Unit) { ask.launch(perms()) }

    if (live != null) { RunningScreen(live!!); return }
    val pending by Run.pendingSummary.collectAsState()
    pending?.let { id -> SummaryScreen(id) { Run.pendingSummary.value = null }; return }

    Scaffold(containerColor = Bg, bottomBar = {
        NavigationBar(containerColor = Card) {
            listOf("Hoy", "Plan", "Historial", "Logros", "Ajustes").forEachIndexed { i, s ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = {}, label = { Text(s) })
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad).padding(16.dp)) {
            when (tab) {
                0 -> StartScreen(selected, { selected = it }, { tab = 1 }) { id -> ask.launch(perms()); RunService.send(ctx, RunService.START, id) }
                1 -> PlanScreen { selected = it; tab = 0 }
                2 -> HistoryScreen()
                3 -> AchievementsScreen()
                else -> SettingsScreen { selected = ASSESSMENT; tab = 0 }
            }
        }
    }
}

@Composable
fun Title(s: String) = Text(s, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(bottom = 12.dp))

@Composable
fun Box2(mod: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(mod.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card).padding(14.dp), content = content)

private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", es)

/** Próximo entrenamiento del plan que no esté hecho (hoy o después; si no, el primero pendiente). */
fun nextPlanned(ctx: Context): Planned? {
    val g = Prefs.goal(ctx) ?: return null
    val done = Prefs.planDone(ctx).map { it.substringBefore('@') }.toSet()
    val todo = Plans.build(g).filter { it.workout.id !in done }
    return todo.firstOrNull { it.date >= LocalDate.now() } ?: todo.firstOrNull()
}

/** Minutos que pide el plan esta semana (si hay plan activo). */
fun planMinutesThisWeek(g: Goal?): Int? {
    g ?: return null
    if (g.type == GoalType.START) return null
    val w = ((LocalDate.now().toEpochDay() - g.firstMonday.toEpochDay()) / 7).toInt()
    return Plans.weeklyMinutes(g).getOrNull(w)
}

@Composable
fun ProgressBar(f: Float, color: Color, h: Int = 10) =
    Box(Modifier.fillMaxWidth().height(h.dp).clip(RoundedCornerShape(h.dp)).background(Color(0xFF262C36))) {
        Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).fillMaxHeight().clip(RoundedCornerShape(h.dp)).background(color))
    }

@Composable
fun StartScreen(selected: String, onSelect: (String) -> Unit, toPlan: () -> Unit, onStart: (String) -> Unit) {
    val ctx = LocalContext.current
    val sd by Sensors.data.collectAsState()
    val saved by Run.lastSaved.collectAsState()
    val all = remember(saved) { Storage.all(ctx) }
    val next = remember(saved) { nextPlanned(ctx) }
    val goal = remember { Prefs.goal(ctx) }
    val today = LocalDate.now()
    val lvl = remember(all) { Game.levelInfo(all) }
    val streak = remember(all) { Game.streakWeeks(all, today) }
    val planMin = remember(goal) { planMinutesThisWeek(goal) }
    val target = remember(all) { Game.weeklyTarget(all, today, planMin) }
    val done = remember(all) { Game.weekMinutes(all, Game.monday(today)) }
    val id = selected.ifEmpty { next?.workout?.id ?: "libre" }
    val w = Plans.byId(goal, id) ?: Workouts.free()
    var showOthers by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Hoy", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                Text("🔥 $streak sem", color = if (streak > 0) Zone.YELLOW.color() else Dim, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(12.dp))
                Text("Nivel ${lvl.n}", color = Zone.GREEN.color(), fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            ProgressBar(lvl.progress, Zone.GREEN.color(), 6)
            Text("${lvl.xp - lvl.from} / ${lvl.to - lvl.from} puntos para el nivel ${lvl.n + 1}", color = Dim, fontSize = 12.sp)
            Spacer(Modifier.height(12.dp))
            Box2 {
                Text(if (planMin != null) "Meta de la semana (plan)" else "Reto semanal: supera tu semana anterior", color = Dim, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("$done′", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text(" de $target′", color = Dim, fontSize = 16.sp, modifier = Modifier.padding(bottom = 4.dp))
                    Spacer(Modifier.weight(1f))
                    if (done >= target) Text("¡Cumplido!", color = Zone.GREEN.color(), fontWeight = FontWeight.Bold)
                }
                ProgressBar(done.toFloat() / target, if (done >= target) Zone.GREEN.color() else Zone.BLUE.color())
            }
            Spacer(Modifier.height(12.dp))
            // tarjeta principal: lo que toca hoy
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFF1B2A21)).padding(16.dp)) {
                Text(when {
                    selected.isNotEmpty() && selected != next?.workout?.id -> "Elegido"
                    next != null -> "Siguiente del plan · ${next.date.format(dayFmt)} · semana ${next.week}"
                    else -> "Sin plan · carrera libre"
                }, color = Dim, fontSize = 13.sp)
                Text(w.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                if (!w.isFree) {
                    Text("${w.totalSeconds / 60} min · ${w.steps.mapNotNull { it.zone }.distinct().joinToString(" · ") { it.label }}", color = Dim, fontSize = 13.sp)
                    WorkoutBar(w)
                }
                Spacer(Modifier.height(12.dp))
                Button({ onStart(w.id) }, Modifier.fillMaxWidth().height(60.dp), shape = RoundedCornerShape(14.dp)) {
                    Text("EMPEZAR", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                if (next == null) TextButton(toPlan) { Text("Pon tu objetivo y crea tu plan →") }
            }
            Spacer(Modifier.height(10.dp))
            Text("❤ ${Prefs.deviceName(ctx, Kind.HR) ?: "Sin banda"} (${sd.hrStatus}) · 👟 ${Prefs.deviceName(ctx, Kind.RSC) ?: "GPS + pasos"}", color = Dim, fontSize = 12.sp)
            TextButton({ showOthers = !showOthers }) { Text(if (showOthers) "Ocultar otros entrenamientos" else "Otros entrenamientos ▾") }
        }
        if (showOthers) items(Workouts.singles) { x -> WorkoutRow(x, x.id == id) { onSelect(x.id) } }
    }
}

@Composable
fun SummaryScreen(id: Long, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val all = remember(id) { Storage.all(ctx) }
    val s = all.firstOrNull { it.id == id } ?: run { onDone(); return }
    val sum = remember(id) { Game.summary(all, s) }
    Column(Modifier.fillMaxSize().background(Bg).verticalScroll(rememberScrollState()).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("¡Entrenamiento completado!", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(s.workout, color = Dim)
        Spacer(Modifier.height(16.dp))
        sum.compliance?.let { c ->
            val col = when { c >= 80 -> Zone.GREEN; c >= 60 -> Zone.YELLOW; else -> Zone.RED }.color()
            Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    drawArc(Color(0xFF262C36), -90f, 360f, false, style = androidx.compose.ui.graphics.drawscope.Stroke(26f))
                    drawArc(col, -90f, 360f * c / 100, false, style = androidx.compose.ui.graphics.drawscope.Stroke(26f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                }
                Text("$c %", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Black)
            }
            Text("del tiempo en la zona pedida", color = Dim)
            Text(when { c >= 90 -> "¡Perfecto, coach orgulloso!"; c >= 80 -> "Muy bien controlado"; c >= 60 -> "Bien, afina el ritmo"; else -> "Hoy costó: escucha al coach" }, color = col, fontWeight = FontWeight.Bold)
        } ?: Text("Carrera libre", color = Dim)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Metric("Km", "%.2f".format(s.distM / 1000)); Metric("Tiempo", fmtTime(s.duration))
            Metric("Ritmo", if (s.distM > 50) fmtPace(s.distM / s.duration) else "--")
        }
        ZoneBar(s.zoneSec)
        Spacer(Modifier.height(16.dp))
        Box2 {
            Text("+${sum.xp} puntos", color = Zone.GREEN.color(), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (sum.levelUp) Text("¡Subiste a nivel ${sum.level.n}!", color = Zone.YELLOW.color(), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            ProgressBar(sum.level.progress, Zone.GREEN.color(), 6)
            Text("Nivel ${sum.level.n}", color = Dim, fontSize = 12.sp)
        }
        sum.newRecords.forEach { r ->
            Spacer(Modifier.height(8.dp))
            Box2 { Text("🏅 Récord personal: ${r.label}", color = Zone.YELLOW.color(), fontWeight = FontWeight.Bold); Text(r.value, color = Color.White, fontSize = 20.sp) }
        }
        sum.newBadges.forEach { b ->
            Spacer(Modifier.height(8.dp))
            Box2 { Text("🏆 Nuevo logro: ${b.name}", color = Zone.GREEN.color(), fontWeight = FontWeight.Bold); Text(b.desc, color = Dim) }
        }
        Spacer(Modifier.height(20.dp))
        Button(onDone, Modifier.fillMaxWidth().height(56.dp)) { Text("Listo", fontSize = 18.sp) }
    }
}

@Composable
fun AchievementsScreen() {
    val ctx = LocalContext.current
    val saved by Run.lastSaved.collectAsState()
    val all = remember(saved) { Storage.all(ctx) }
    val lvl = remember(all) { Game.levelInfo(all) }
    val earned = remember(all) { Game.earned(all) }
    val recs = remember(all) { Game.records(all) }
    LazyColumn {
        item {
            Title("Logros")
            Box2 {
                Text("Nivel ${lvl.n}", color = Zone.GREEN.color(), fontSize = 28.sp, fontWeight = FontWeight.Black)
                ProgressBar(lvl.progress, Zone.GREEN.color())
                Text("${lvl.xp} puntos · ${lvl.to - lvl.xp} para el siguiente", color = Dim, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Text("🔥 Racha: ${Game.streakWeeks(all, LocalDate.now())} semanas · mejor ${Game.longestStreak(all)}", color = Color.White)
                Text("${all.size} entrenamientos · ${"%.1f".format(all.sumOf { it.distM } / 1000)} km", color = Dim, fontSize = 13.sp)
            }
            Spacer(Modifier.height(12.dp))
            Text("Récords personales", color = Color.White, fontWeight = FontWeight.Bold)
            if (recs.isEmpty()) Text("Aparecerán al correr.", color = Dim)
            recs.forEach { r -> Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) { Text(r.label, color = Dim, modifier = Modifier.weight(1f)); Text(r.value, color = Color.White, fontWeight = FontWeight.Bold) } }
            Spacer(Modifier.height(12.dp))
            Text("Insignias · ${earned.size} de ${Game.badges.size}", color = Color.White, fontWeight = FontWeight.Bold)
        }
        items(Game.badges.chunked(2)) { pair ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { b ->
                    val on = b.id in earned
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (on) Color(0xFF1B2A21) else Card).padding(12.dp)) {
                        Text((if (on) "🏆 " else "🔒 ") + b.name, color = if (on) Color.White else Dim, fontWeight = FontWeight.Bold)
                        Text(b.desc, color = Dim, fontSize = 12.sp)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun WorkoutRow(w: Workout, sel: Boolean, done: Boolean = false, sub: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp))
        .background(if (sel) Color(0xFF223127) else Card).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text((if (done) "✓ " else "") + w.name, color = if (done) Dim else Color.White, fontWeight = FontWeight.SemiBold)
            Text(sub ?: if (w.isFree) "Sin objetivo, solo registro" else "${w.totalSeconds / 60} min", color = Dim, fontSize = 13.sp)
            if (!w.isFree) WorkoutBar(w)
        }
    }
}

/** Barra de pasos coloreada por zona (gris = esfuerzo libre del test). */
@Composable
fun WorkoutBar(w: Workout, progress: Int = -1) {
    if (w.isFree) return
    Canvas(Modifier.fillMaxWidth().padding(top = 4.dp).height(14.dp).clip(RoundedCornerShape(4.dp))) {
        var x = 0f
        w.steps.forEachIndexed { i, s ->
            val sw = size.width * s.seconds / w.totalSeconds
            val c = s.zone?.color() ?: Color.Gray.copy(alpha = 0.3f + 0.1f * i)
            drawRect(c, Offset(x, 0f), Size(sw - 1f, size.height))
            x += sw
        }
        if (progress >= 0) {
            val px = size.width * progress.coerceAtMost(w.totalSeconds) / w.totalSeconds
            drawRect(Color.Black, Offset(px - 2f, 0f), Size(4f, size.height))
        }
    }
}

@Composable
fun RunningScreen(l: Live) {
    val ctx = LocalContext.current
    val cur = l.workout.stepAt(l.elapsed)
    val bg = levelColor(l.level)
    val ink = if (l.level == -1) Color(0xFF11151B) else Color.White
    var confirm by remember { mutableStateOf(false) }
    val big = if (l.zones?.mode == Mode.PACE) fmtPace(l.speedMs) else if (l.hr > 0) "${l.hr}" else "--"
    Column(Modifier.fillMaxSize().background(bg).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(l.workout.name, color = ink, fontSize = 16.sp)
        Text(big, color = ink, fontSize = 100.sp, fontWeight = FontWeight.Black)
        Text((if (l.zones?.mode == Mode.PACE) "min/km" else "ppm") + " · zona ${levelLabel(l.level)}", color = ink, fontSize = 18.sp)
        Spacer(Modifier.height(10.dp))
        if (cur != null) {
            val tz = cur.second.zone
            Text("${cur.second.name} · ${fmtTime(cur.third)}", color = ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (tz != null && l.zones != null) Text("Objetivo: zona ${tz.label} (${l.zones.rangeText(tz)})", color = ink)
        } else if (!l.workout.isFree) Text("¡Completado! Puedes seguir o terminar.", color = ink, fontSize = 18.sp)
        Spacer(Modifier.height(8.dp))
        WorkoutBar(l.workout, l.elapsed)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Metric("Tiempo", fmtTime(l.elapsed), ink); Metric("Km", "%.2f".format(l.distM / 1000), ink)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (l.zones?.mode == Mode.PACE) Metric("Pulso", if (l.hr > 0) "${l.hr}" else "--", ink) else Metric("Ritmo", fmtPace(l.speedMs), ink)
            Metric("Pasos/min", if (l.cadence > 0) "${l.cadence}" else "--", ink)
        }
        Spacer(Modifier.height(8.dp))
        Text((if (l.gpsOk) "GPS ✓" else "Buscando GPS…") + (if (l.paused) " · EN PAUSA" else ""), color = ink)
        Text(l.lastSaid, color = ink.copy(alpha = 0.8f), fontSize = 14.sp)
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({ RunService.send(ctx, if (l.paused) RunService.RESUME else RunService.PAUSE) }, Modifier.weight(1f).height(60.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = 0.35f))) { Text(if (l.paused) "Seguir" else "Pausa", fontSize = 18.sp) }
            Button({ confirm = true }, Modifier.weight(1f).height(60.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = 0.6f))) { Text("Terminar", fontSize = 18.sp) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        confirmButton = { TextButton({ confirm = false; RunService.send(ctx, RunService.STOP) }) { Text("Terminar y guardar") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Seguir corriendo") } },
        title = { Text("¿Terminar el entrenamiento?") })
}

@Composable
fun Metric(label: String, v: String, ink: Color = Color.White) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(v, color = ink, fontSize = 34.sp, fontWeight = FontWeight.Bold)
    Text(label, color = ink.copy(alpha = 0.8f), fontSize = 13.sp)
}

// ---------------- Plan: asistente de objetivo + calendario ----------------

@Composable
fun PlanScreen(onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    var goal by remember { mutableStateOf(Prefs.goal(ctx)) }
    var editing by remember { mutableStateOf(goal == null) }
    if (editing) {
        GoalWizard(goal) { g -> Prefs.set(ctx) { putString("goal", g.encode()) }; goal = g; editing = false }
        return
    }
    val g = goal!!
    val done = remember { Prefs.planDone(ctx).map { it.substringBefore('@') }.toSet() }
    val plan = remember(g) { Plans.build(g) }
    val next = plan.firstOrNull { it.workout.id !in done && it.date >= LocalDate.now() }
    LazyColumn {
        item {
            Title(g.title)
            Text("${g.weeks} semanas · ${plan.size} entrenamientos" + if (g.isRace) " · ritmo objetivo ${fmtPace(g.speedMs)} /km" else "", color = Dim)
            Text(if (g.isRace && g.byRaceDate) "Carrera: ${g.date.format(dayFmt)}" else "Inicio: ${g.firstMonday.format(dayFmt)}", color = Dim)
            Box2(Modifier.padding(vertical = 8.dp)) {
                val now = g.currentVdot
                g.goalVdot?.let { gv ->
                    Text("VDOT objetivo %.1f".format(gv) + (now?.let { " · actual %.1f (hoy harías %s)".format(it, fmtTime(Vdot.raceSec(it, g.dist.km * 1000))) } ?: ""), color = Color.White)
                    if (now != null && gv - now > 3) Text("Objetivo ambicioso: más de 3 puntos sobre tu forma actual.", color = Zone.YELLOW.color(), fontSize = 13.sp)
                }
                val vol = Plans.weeklyMinutes(g)
                if (g.dist == Distance.FULL && g.isRace) Plans.tandaMarathonSec(g)?.let {
                    Text("Con este volumen, la fórmula de Tanda (2011) estima ${fmtTime(it)} (±4′)", color = Color.White, fontSize = 13.sp)
                }
                if (g.type != GoalType.START) Text("Volumen: ${vol.first()}′ → pico ${vol.max()}′ por semana" + if (g.isRace) " → afinamiento ${vol.last()}′" else "", color = Dim, fontSize = 13.sp)
                g.trainingVdot?.let { v -> val z = ZoneSet.fromVdot(v); Zone.entries.forEach { zn -> Text("● ${zn.label}: ${z.rangeText(zn)}", color = zn.color(), fontSize = 13.sp) } }
                Text(when (g.type) {
                    GoalType.START -> "Programa Couch to 5K (NHS): 9 semanas alternando caminar y correr hasta 30′ seguidos."
                    GoalType.FIT -> "Meta OMS 2020: 150–300′ semanales de actividad moderada. Fáciles en verde, un fartlek y un largo."
                    GoalType.WEIGHT -> "ACSM (Donnelly 2009): más de 250′ semanales para bajar de peso de forma notable, junto con la alimentación."
                    GoalType.RACE -> "≥80 % suave (Haugen 2022, Esteve-Lanao 2007) · piramidal → polarizado (Casado 2022) · ritmos VDOT (Daniels) · +10 %/sem máx. (Nielsen 2014, Damsted 2019) · afinamiento ${g.taperWeeks} semanas (Bosquet 2007; maratón: Smyth & Lawlor 2021) · intervalos 4′ (Helgerud 2007) · fuerza (Blagrove 2018)"
                }, color = Dim, fontSize = 12.sp)
            }
            TextButton({ editing = true }) { Text("Cambiar objetivo") }
        }
        plan.groupBy { it.week }.forEach { (w, list) ->
            item { Text("Semana $w", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp)) }
            items(list) { p ->
                WorkoutRow(p.workout, p == next, p.workout.id in done,
                    p.date.format(dayFmt) + if (p.workout.isFree) "" else " · ${p.workout.totalSeconds / 60} min") { onPick(p.workout.id) }
            }
        }
    }
}

@Composable
fun GoalWizard(old: Goal?, onDone: (Goal) -> Unit) {
    val ctx = LocalContext.current
    var type by remember { mutableStateOf(old?.type ?: GoalType.RACE) }
    var strength by remember { mutableStateOf(old?.strength ?: true) }
    var dist by remember { mutableStateOf(old?.dist ?: Distance.K10) }
    var byPace by remember { mutableStateOf(false) }
    var time by remember { mutableStateOf(old?.let { fmtTime(it.targetSec) } ?: "") }
    var pace by remember { mutableStateOf(old?.let { fmtPace(it.speedMs) } ?: "") }
    var byRace by remember { mutableStateOf(old?.byRaceDate ?: true) }
    var date by remember { mutableStateOf(old?.date ?: LocalDate.now().plusWeeks(Distance.K10.weeks.toLong())) }
    var days by remember { mutableStateOf(old?.days ?: setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY)) }
    var weekly by remember { mutableStateOf(old?.currentMin?.takeIf { it > 0 }?.toString() ?: "") }
    var recentDist by remember { mutableStateOf(old?.recentDist) }
    var recentTime by remember { mutableStateOf(old?.recentSec?.takeIf { it > 0 }?.let { fmtTime(it) } ?: "") }
    val race = type == GoalType.RACE
    val target: Int? = if (!race) 0 else if (byPace) parseClock(pace)?.let { (it * dist.km).toInt() } else parseClock(time)
    val recentSec = parseClock(recentTime)

    Column(Modifier.verticalScroll(rememberScrollState())) {
        Title("Tu objetivo")
        Text("¿Qué quieres lograr?", color = Color.White, fontWeight = FontWeight.SemiBold)
        GoalType.entries.forEach { t ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp))
                .background(if (type == t) Color(0xFF223127) else Card).clickable { type = t; if (t != GoalType.RACE) { byRace = false; date = LocalDate.now() } }.padding(12.dp)) {
                Column { Text(t.label, color = Color.White, fontWeight = FontWeight.SemiBold); Text(t.desc, color = Dim, fontSize = 13.sp) }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (race) {
        Text("1. ¿Para qué distancia entrenas?", color = Color.White, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Distance.entries.forEach { d -> FilterChip(dist == d, { dist = d; if (byRace && old == null) date = LocalDate.now().plusWeeks(d.weeks.toLong()) }, { Text(d.label) }) }
        }
        Spacer(Modifier.height(14.dp))
        Text("2. ¿Tiempo final o ritmo medio?", color = Color.White, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!byPace, { byPace = false }, { Text("Tiempo final") })
            FilterChip(byPace, { byPace = true }, { Text("Ritmo medio") })
        }
        if (byPace) OutlinedTextField(pace, { pace = it.take(5) }, label = { Text("Ritmo min:seg por km (ej. 5:30)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        else OutlinedTextField(time, { time = it.take(8) }, label = { Text("Tiempo h:mm:ss o mm:ss (ej. 55:00)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        target?.takeIf { it > 0 }?.let { Text("= ${fmtTime(it)} · ${fmtPace(dist.km * 1000 / it)} /km", color = Zone.GREEN.color()) }
        Spacer(Modifier.height(14.dp))
        Text("3. Programar por", color = Color.White, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(byRace, { byRace = true }, { Text("Fecha de carrera") })
            FilterChip(!byRace, { byRace = false; date = LocalDate.now() }, { Text("Fecha de inicio") })
        }
        } else Text("Fecha de inicio", color = Color.White, fontWeight = FontWeight.SemiBold)
        OutlinedButton({
            DatePickerDialog(ctx, { _, y, m, d -> date = LocalDate.of(y, m + 1, d) }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }) { Text(date.format(DateTimeFormatter.ofPattern("EEEE d 'de' MMMM yyyy", es))) }
        if (race && byRace && date < LocalDate.now().plusWeeks(dist.weeks - 1L))
            Text("Faltan menos de ${dist.weeks} semanas: el plan empieza a mitad de camino.", color = Zone.YELLOW.color(), fontSize = 13.sp)
        Spacer(Modifier.height(14.dp))
        Text("4. ¿Qué días entrenas?", color = Color.White, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            DayOfWeek.entries.forEach { d ->
                val on = d in days
                Box(Modifier.size(42.dp).clip(RoundedCornerShape(21.dp)).background(if (on) Zone.GREEN.color() else Card)
                    .clickable { days = if (on) days - d else days + d }, contentAlignment = Alignment.Center) {
                    Text("LMXJVSD"[d.ordinal].toString(), color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
        Text("${days.size} días por semana (" + (if (type == GoalType.START) "este plan usa 3" else "recomendado 3–5") + ")", color = Dim, fontSize = 13.sp)
        Spacer(Modifier.height(14.dp))
        Text("5. ¿Cuánto corres hoy por semana?", color = Color.White, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(weekly, { weekly = it.filter(Char::isDigit).take(3) }, label = { Text("Minutos por semana (0 si empiezas)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        Text("El plan arranca desde aquí y sube máx. 10 % por semana.", color = Dim, fontSize = 13.sp)
        Spacer(Modifier.height(14.dp))
        if (race) {
        Text("6. Marca reciente (opcional, últimos 2 meses)", color = Color.White, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Distance.entries.forEach { d -> FilterChip(recentDist == d, { recentDist = if (recentDist == d) null else d }, { Text(d.label) }) }
        }
        if (recentDist != null) OutlinedTextField(recentTime, { recentTime = it.take(8) }, label = { Text("Tiempo (ej. 27:30)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        Text("Con tu marca los ritmos salen de tu forma actual (VDOT); sin ella, del objetivo.", color = Dim, fontSize = 13.sp)
        }
        if (type != GoalType.START) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Añadir plan de fuerza", color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text("2×/semana, 25′: pesas, saltos y core. Mejora la economía de carrera.", color = Dim, fontSize = 13.sp)
                }
                Switch(strength, { strength = it })
            }
        }
        Spacer(Modifier.height(18.dp))
        Button({ onDone(Goal(dist, target!!, date, byRace, days, weekly.toIntOrNull() ?: 0,
            recentDist.takeIf { race && recentSec != null }, if (race) recentSec ?: 0 else 0, type, strength && type != GoalType.START)) }, Modifier.fillMaxWidth().height(56.dp),
            enabled = target != null && days.isNotEmpty()) { Text("Crear plan", fontSize = 18.sp) }
        if (type != GoalType.START) Text("El plan empieza con el test de evaluación de 12′ para calibrar tus zonas, y lo repite a mitad del plan.", color = Dim, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

// ---------------- Historial ----------------

private val dateFmt = SimpleDateFormat("EEE d MMM · HH:mm", es)

@Composable
fun HistoryScreen() {
    val ctx = LocalContext.current
    val saved by Run.lastSaved.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    val sessions = remember(saved, refresh) { Storage.all(ctx) }
    var open by remember { mutableStateOf<Session?>(null) }
    open?.let { s -> SessionDetail(s, { open = null }) { Storage.delete(ctx, s.id); open = null; refresh++ }; return }
    LazyColumn {
        item {
            Title("Historial")
            val week = sessions.filter { it.id > System.currentTimeMillis() - 7 * 86_400_000L }
            Box2 {
                Text("Últimos 7 días", color = Dim, fontSize = 13.sp)
                Text("${week.size} sesiones · ${"%.1f".format(week.sumOf { it.distM } / 1000)} km · ${fmtTime(week.sumOf { it.duration })}", color = Color.White, fontSize = 18.sp)
            }
            TextButton({ share(ctx, Storage.exportAllJson(ctx), "application/json") }) { Text("Exportar todo (JSON para la web)") }
        }
        if (sessions.isEmpty()) item { Text("Aún no hay entrenamientos.", color = Dim) }
        items(sessions) { s ->
            Box2(Modifier.padding(vertical = 4.dp).clickable { open = s }) {
                Text(dateFmt.format(Date(s.id)), color = Dim, fontSize = 13.sp)
                Text(s.workout, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text("${"%.2f".format(s.distM / 1000)} km · ${fmtTime(s.duration)}" + (if (s.avgHr > 0) " · ${s.avgHr} ppm" else "") +
                    (Game.compliance(s)?.let { " · $it % en zona" } ?: ""), color = Color.White)
                ZoneBar(s.zoneSec)
            }
        }
    }
}

@Composable
fun ZoneBar(z: IntArray) {
    val total = z.sum()
    if (total == 0) return
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(8.dp).clip(RoundedCornerShape(4.dp))) {
        Zone.entries.forEach { zn -> if (z[zn.ordinal] > 0) Box(Modifier.weight(z[zn.ordinal].toFloat()).fillMaxHeight().background(zn.color())) }
    }
}

@Composable
fun SessionDetail(s: Session, back: () -> Unit, delete: () -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.verticalScroll(rememberScrollState())) {
        TextButton(back) { Text("← Volver") }
        Title(s.workout)
        Text(dateFmt.format(Date(s.id)), color = Dim)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Metric("Km", "%.2f".format(s.distM / 1000)); Metric("Tiempo", fmtTime(s.duration))
            Metric("Ritmo", if (s.distM > 50) fmtPace(s.distM / s.duration) else "--")
        }
        if (s.avgHr > 0) Text("Pulso medio ${s.avgHr} · máx ${s.maxHr} ppm", color = Color.White, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(12.dp))
        Text("Pulso", color = Dim, fontSize = 13.sp)
        HrChart(s)
        Spacer(Modifier.height(12.dp))
        Text("Tiempo en zonas", color = Dim, fontSize = 13.sp)
        Zone.entries.forEach { z ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(z.color()))
                Text("  ${z.label.replaceFirstChar { it.uppercase() }}: ${fmtTime(s.zoneSec[z.ordinal])}", color = Color.White)
            }
        }
        Spacer(Modifier.height(16.dp))
        Button({ share(ctx, Storage.exportFile(ctx, "zona-${s.id}.tcx", s.toTcx()), "application/vnd.garmin.tcx+xml") }, Modifier.fillMaxWidth()) {
            Text("Compartir TCX (Strava / Garmin)")
        }
        OutlinedButton({ share(ctx, Storage.exportFile(ctx, "zona-${s.id}.json", s.toJson().toString()), "application/json") }, Modifier.fillMaxWidth()) {
            Text("Compartir JSON (web Zona)")
        }
        TextButton(delete) { Text("Borrar", color = Zone.RED.color()) }
    }
}

@Composable
fun HrChart(s: Session) {
    val ctx = LocalContext.current
    val zones = remember { Prefs.hrZones(ctx) }
    val pts = s.hr.withIndex().filter { it.value > 0 }
    if (pts.size < 2) { Text("Sin datos de pulso", color = Dim); return }
    val lo = (pts.minOf { it.value } - 5).toFloat(); val hi = (pts.maxOf { it.value } + 5).toFloat()
    Canvas(Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(8.dp)).background(Card)) {
        val n = s.hr.size.toFloat()
        var prev: Offset? = null
        pts.forEach { (i, v) ->
            val p = Offset(size.width * i / n, size.height * (1 - (v - lo) / (hi - lo)))
            prev?.let { drawLine(levelColor(zones.level(v.toDouble())), it, p, strokeWidth = 4f) }
            prev = p
        }
    }
}

// ---------------- Ajustes ----------------

@Composable
fun SettingsScreen(doAssessment: () -> Unit) {
    val ctx = LocalContext.current
    var age by remember { mutableStateOf(Prefs.age(ctx).toString()) }
    var manual by remember { mutableStateOf(Prefs.hrMaxManual(ctx).takeIf { it > 0 }?.toString() ?: "") }
    var voice by remember { mutableStateOf(Prefs.voice(ctx)) }
    var km by remember { mutableStateOf(Prefs.kmAlerts(ctx)) }
    var mode by remember { mutableStateOf(Prefs.mode(ctx)) }
    var rev by remember { mutableIntStateOf(0) }
    val found by Sensors.found.collectAsState()
    val scanning by Sensors.scanning.collectAsState()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Title("Ajustes")
        Box2 {
            Text("Coaching por", color = Color.White, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("auto" to "Automático", "hr" to "Pulso", "pace" to "Ritmo").forEach { (k, l) ->
                    FilterChip(mode == k, { mode = k; Prefs.set(ctx) { putString("mode", k) } }, { Text(l) })
                }
            }
            Text("Automático: pulso si la banda está conectada; si no, ritmo con el GPS del teléfono.", color = Dim, fontSize = 13.sp)
        }
        Spacer(Modifier.height(12.dp))
        Box2 {
            key(rev) {
                val hz = Prefs.hrZones(ctx); val pz = Prefs.paceZones(ctx)
                Text("Tus zonas", color = Color.White, fontWeight = FontWeight.SemiBold)
                Text("Pulso: " + if (Prefs.hrZonesCalibrated(ctx)) "calibradas con el test" else "estimadas por FC máx", color = Dim, fontSize = 13.sp)
                Zone.entries.forEach { z -> Text("● ${z.label}: ${hz.rangeText(z)}", color = z.color()) }
                Spacer(Modifier.height(6.dp))
                Text("Ritmo: " + when { Prefs.paceZonesCalibrated(ctx) -> "calibradas con el test"; pz != null -> "estimadas por tu objetivo"; else -> "haz el test o pon un objetivo" }, color = Dim, fontSize = 13.sp)
                pz?.let { p -> Zone.entries.forEach { z -> Text("● ${z.label}: ${p.rangeText(z)}", color = z.color()) } }
            }
            Button(doAssessment, Modifier.padding(top = 8.dp)) { Text("Hacer test de evaluación (12′)") }
            TextButton({ Prefs.set(ctx) { remove("zHR"); remove("zPACE") }; rev++ }) { Text("Borrar calibración") }
            OutlinedTextField(age, { age = it.filter(Char::isDigit).take(2); Prefs.set(ctx) { putInt("age", age.toIntOrNull() ?: 35) }; rev++ },
                label = { Text("Edad") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(manual, { manual = it.filter(Char::isDigit).take(3); Prefs.set(ctx) { putInt("hrMax", manual.toIntOrNull() ?: 0) }; rev++ },
                label = { Text("FC máxima medida (opcional)") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        Spacer(Modifier.height(12.dp))
        Box2 {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Coach por voz", color = Color.White, modifier = Modifier.weight(1f))
                Switch(voice, { voice = it; Prefs.set(ctx) { putBoolean("voice", it) } })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Aviso cada kilómetro", color = Color.White, modifier = Modifier.weight(1f))
                Switch(km, { km = it; Prefs.set(ctx) { putBoolean("km", it) } })
            }
        }
        Spacer(Modifier.height(12.dp))
        VoiceSettings()
        Spacer(Modifier.height(12.dp))
        Box2 {
            Text("Sensores Bluetooth (opcionales)", color = Color.White, fontWeight = FontWeight.SemiBold)
            key(rev) {
                Text("Banda de pulso: ${Prefs.deviceName(ctx, Kind.HR) ?: "ninguna"}", color = Color.White)
                Text("Podómetro / Speed Cell: ${Prefs.deviceName(ctx, Kind.RSC) ?: "ninguno (se usa GPS y pasos del teléfono)"}", color = Color.White)
            }
            Text("Humedece los electrodos de la banda o mueve el podómetro para despertarlo.", color = Dim, fontSize = 13.sp)
            Button({ Sensors.scan(ctx) }, enabled = !scanning) { Text(if (scanning) "Buscando…" else "Buscar sensores") }
            found.forEach { f ->
                Row(Modifier.fillMaxWidth().clickable {
                    Prefs.set(ctx) { putString("dev_${f.kind}", f.address); putString("devname_${f.kind}", f.name) }
                    Sensors.stopScan(ctx); Sensors.connect(ctx, f.address, f.kind); rev++
                }.padding(vertical = 10.dp)) {
                    Text((if (f.kind == Kind.HR) "❤ " else "👟 ") + f.name, color = Color.White, modifier = Modifier.weight(1f))
                    Text("Usar", color = Zone.GREEN.color())
                }
            }
            TextButton({ Kind.entries.forEach { k -> Prefs.set(ctx) { remove("dev_$k"); remove("devname_$k") } }; Sensors.disconnectAll(); rev++ }) {
                Text("Olvidar sensores")
            }
        }
    }
}

@Composable
fun VoiceSettings() {
    val ctx = LocalContext.current
    var ready by remember { mutableStateOf(false) }
    val tts = remember { arrayOfNulls<TextToSpeech>(1) }
    DisposableEffect(Unit) {
        tts[0] = TextToSpeech(ctx) { ready = it == TextToSpeech.SUCCESS }
        onDispose { tts[0]?.shutdown() }
    }
    var selected by remember { mutableStateOf(Prefs.voiceName(ctx)) }
    var rate by remember { mutableFloatStateOf(Prefs.voiceRate(ctx)) }
    var pitch by remember { mutableFloatStateOf(Prefs.voicePitch(ctx)) }
    val voices = remember(ready) { tts[0]?.takeIf { ready }?.let { spanishVoices(it) } ?: emptyList() }
    fun test() = tts[0]?.let {
        applyVoice(it, ctx)
        it.speak("Acelera a zona verde. 5 minutos. Bien, estás en zona verde.", TextToSpeech.QUEUE_FLUSH, null, "prueba")
    }
    Box2 {
        Text("Voz del coach", color = Color.White, fontWeight = FontWeight.SemiBold)
        if (!ready) Text("Cargando voces…", color = Dim, fontSize = 13.sp)
        voices.forEachIndexed { i, v ->
            Row(Modifier.fillMaxWidth().clickable {
                selected = v.name; Prefs.set(ctx) { putString("voiceName", v.name) }; test()
            }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected == v.name, { selected = v.name; Prefs.set(ctx) { putString("voiceName", v.name) }; test() })
                Text(voiceLabel(v, i), color = Color.White)
            }
        }
        Text("Velocidad", color = Dim, fontSize = 13.sp)
        Slider(rate, { rate = it; Prefs.set(ctx) { putFloat("voiceRate", it) } }, valueRange = 0.7f..1.4f, onValueChangeFinished = { test() })
        Text("Tono", color = Dim, fontSize = 13.sp)
        Slider(pitch, { pitch = it; Prefs.set(ctx) { putFloat("voicePitch", it) } }, valueRange = 0.8f..1.4f, onValueChangeFinished = { test() })
        Button({ test() }) { Text("Probar voz") }
        Text("¿Pocas voces? Instala más en Ajustes de Android → Texto a voz → Google → Instalar datos de voz.", color = Dim, fontSize = 13.sp)
    }
}

fun share(c: Context, f: File, mime: String) {
    val uri = FileProvider.getUriForFile(c, "app.zona.files", f)
    c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartir"))
}
