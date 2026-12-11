package app.zona

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

data class Live(
    val workout: Workout,
    val paused: Boolean = false,
    val elapsed: Int = 0,
    val distM: Double = 0.0,
    val hr: Int = 0,
    val speedMs: Double = 0.0,
    val cadence: Int = 0,
    val gpsOk: Boolean = false,
    val zoneSec: IntArray = IntArray(4),
    val lastSaid: String = "",
    val level: Int? = null,
    val zones: ZoneSet? = null,
)

object Run {
    val live = MutableStateFlow<Live?>(null)
    val lastSaved = MutableStateFlow<Long?>(null)
    /** Sesión recién guardada cuyo resumen falta mostrar. */
    val pendingSummary = MutableStateFlow<Long?>(null)
}

/** Servicio en primer plano: corre con la pantalla apagada, junta GPS + sensores, graba y habla. */
@SuppressLint("MissingPermission")
class RunService : Service(), LocationListener, TextToSpeech.OnInitListener, SensorEventListener {

    companion object {
        const val START = "start"; const val PAUSE = "pause"; const val RESUME = "resume"; const val STOP = "stop"
        fun send(c: Context, action: String, workoutId: String? = null) {
            val i = Intent(c, RunService::class.java).setAction(action).putExtra("w", workoutId)
            if (action == START) c.startForegroundService(i) else c.startService(i)
        }
    }

    private val h = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var audio: AudioManager
    private var focus: AudioFocusRequest? = null
    private var wake: PowerManager.WakeLock? = null

    private var coach = Coach()
    private var hrZones: ZoneSet? = null
    private var paceZones: ZoneSet? = null
    private var mode = "auto"
    private val recentSpeed = ArrayDeque<Double>()
    private var inZone = 0
    private var targetSec = 0
    private val steps = ArrayDeque<Long>()
    private var startMs = 0L
    private var lastFix: Location? = null
    private var gpsPending = 0.0
    private var lastFixAt = 0L

    private val t = mutableListOf<Int>(); private val hr = mutableListOf<Int>()
    private val spd = mutableListOf<Double>(); private val cad = mutableListOf<Int>()
    private val dist = mutableListOf<Double>(); private val track = mutableListOf<Triple<Double, Double, Int>>()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            START -> if (Run.live.value == null) begin(Plans.byId(Prefs.goal(this), i.getStringExtra("w") ?: "") ?: Workouts.free())
            PAUSE -> Run.live.value?.let { Run.live.value = it.copy(paused = true); say("Pausa.") }
            RESUME -> Run.live.value?.let { Run.live.value = it.copy(paused = false); say("Seguimos.") }
            STOP -> finish()
        }
        return START_NOT_STICKY
    }

    private fun begin(w: Workout) {
        val types = (if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0) or
            (if (Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notif(w.name), types) else startForeground(1, notif(w.name))

        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zona:run").apply { acquire(6 * 3600_000L) }
        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        if (Prefs.voice(this)) tts = TextToSpeech(this, this)
        hrZones = Prefs.hrZones(this); paceZones = Prefs.paceZones(this); mode = Prefs.mode(this)
        recentSpeed.clear(); steps.clear(); inZone = 0; targetSec = 0
        (getSystemService(SENSOR_SERVICE) as SensorManager).let { sm ->
            sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
        }
        coach = Coach()
        startMs = System.currentTimeMillis()
        listOf(t, hr, spd, cad, dist, track).forEach { it.clear() }
        lastFix = null; gpsPending = 0.0

        if (granted(Manifest.permission.ACCESS_FINE_LOCATION))
            (getSystemService(LOCATION_SERVICE) as LocationManager).requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
        Sensors.connectSaved(this)
        Run.live.value = Live(w)
        h.postDelayed(tick, 1000)
    }

    private val tick = object : Runnable {
        override fun run() {
            val l = Run.live.value ?: return
            h.postDelayed(this, 1000)
            if (l.paused) { gpsPending = 0.0; return }
            val sd = Sensors.data.value
            val now = SystemClock.elapsedRealtime()
            val pod = sd.rscFresh(now)
            val speed = if (pod) sd.speedMs else lastFix?.takeIf { now - lastFixAt < 5000 && it.hasSpeed() }?.speed?.toDouble() ?: 0.0
            val d = l.distM + if (pod) sd.speedMs else gpsPending
            gpsPending = 0.0
            val bpm = if (sd.hrFresh(now)) sd.hr else 0
            while (steps.isNotEmpty() && now - steps.first() > 10_000) steps.removeFirst()
            val cadence = if (pod) sd.cadence else if (steps.size >= 5) steps.size * 6 else 0
            recentSpeed.addLast(speed); if (recentSpeed.size > 10) recentSpeed.removeFirst()
            val zones = when {
                mode == "hr" || (mode == "auto" && bpm > 0) -> hrZones
                else -> paceZones
            }
            val level = zones?.let { z -> z.level(if (z.mode == Mode.HR) bpm.toDouble() else recentSpeed.average()) }
            val e = l.elapsed + 1
            val zs = l.zoneSec.copyOf()
            level?.takeIf { it >= 0 }?.let { zs[it]++ }
            l.workout.stepAt(e)?.second?.zone?.let { tz -> if (level != null) { targetSec++; if (level == tz.ordinal) inZone++ } }

            t += e; hr += bpm; spd += speed; cad += cadence; dist += d
            lastFix?.takeIf { now - lastFixAt < 1500 }?.let { track += Triple(it.latitude, it.longitude, e) }

            val msgs = coach.tick(e, l.workout, level, d, bpm, Prefs.kmAlerts(this@RunService))
            msgs.forEach { say(it) }
            Run.live.value = l.copy(elapsed = e, distM = d, hr = bpm, speedMs = speed, cadence = cadence,
                gpsOk = now - lastFixAt < 5000, zoneSec = zs, lastSaid = msgs.lastOrNull() ?: l.lastSaid, level = level, zones = zones)
            if (e % 10 == 0) notify(l.workout.name, "${fmtTime(e)} · ${"%.2f".format(d / 1000)} km" + if (bpm > 0) " · $bpm ppm" else "")
        }
    }

    override fun onLocationChanged(loc: Location) {
        if (loc.accuracy > 25) return
        lastFix?.let { p ->
            val step = haversineM(p.latitude, p.longitude, loc.latitude, loc.longitude)
            if (step < 50) gpsPending += step // descarta saltos de GPS
        }
        lastFix = loc; lastFixAt = SystemClock.elapsedRealtime()
    }

    override fun onSensorChanged(e: SensorEvent) { steps.addLast(SystemClock.elapsedRealtime()) }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    /** Al terminar el test: calibra zonas de pulso y de ritmo con las etapas de esfuerzo 5..9. */
    private fun calibrate(w: Workout): String {
        val got = mutableListOf<String>()
        ZoneSet.fromAssessment(Mode.HR, assessmentStages(w, hr.map { it.toDouble() }))?.let {
            Prefs.set(this) { putString("zHR", it.encode()) }; got += "pulso"
        }
        ZoneSet.fromAssessment(Mode.PACE, assessmentStages(w, spd))?.let {
            Prefs.set(this) { putString("zPACE", it.encode()) }; got += "ritmo"
        }
        return if (got.isEmpty()) "No pude calibrar las zonas. Repite el test con GPS o con la banda."
        else "Zonas de ${got.joinToString(" y ")} calibradas."
    }

    private fun finish() {
        h.removeCallbacks(tick)
        runCatching { (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(this) }
        runCatching { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(this) }
        Sensors.disconnectAll()
        Run.live.value?.let { l ->
            if (l.workout.isAssessment && l.elapsed >= l.workout.totalSeconds - 135) say(calibrate(l.workout))
            if (l.elapsed >= 30) {
                val beats = hr.filter { it > 0 }
                val s = Session(startMs, l.workout.name, Prefs.hrMax(this), l.elapsed, l.distM,
                    if (beats.isEmpty()) 0 else beats.average().toInt(), beats.maxOrNull() ?: 0,
                    l.zoneSec, t.toList(), hr.toList(), spd.toList(), cad.toList(), dist.toList(), track.toList(), inZone, targetSec)
                Storage.save(this, s)
                Run.lastSaved.value = s.id
                Run.pendingSummary.value = s.id
                if (!l.workout.isFree) Prefs.set(this) { putStringSet("plan", Prefs.planDone(this@RunService) + "${l.workout.id}@${s.id}") }
            }
        }
        Run.live.value = null
        tts?.let { h.postDelayed({ it.shutdown() }, 4000) }
        wake?.takeIf { it.isHeld }?.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---- voz con atenuación de la música ----
    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        applyVoice(t, this)
        t.setAudioAttributes(attrs)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (!t.isSpeaking) focus?.let { audio.abandonAudioFocusRequest(it) } }
            @Deprecated("") override fun onError(id: String?) {}
        })
        ttsReady = true
        say(Run.live.value?.workout?.let { if (it.isFree) "Carrera libre. ¡A correr!" else "${it.name}. ¡Vamos!" } ?: return)
    }

    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun say(text: String) {
        Run.live.value?.let { Run.live.value = it.copy(lastSaid = text) }
        val t = tts ?: return
        if (!ttsReady) return
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
            .also { audio.requestAudioFocus(it) }
        t.speak(text, TextToSpeech.QUEUE_ADD, null, "z${SystemClock.elapsedRealtime()}")
    }

    // ---- notificación ----
    private fun notif(title: String, text: String = "Entrenando…"): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("run", "Entrenamiento", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "run").setSmallIcon(R.drawable.ic_run).setContentTitle(title).setContentText(text)
            .setOngoing(true).setContentIntent(open).build()
    }

    private fun notify(title: String, text: String) = getSystemService(NotificationManager::class.java).notify(1, notif(title, text))

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() { h.removeCallbacks(tick); super.onDestroy() }
}
