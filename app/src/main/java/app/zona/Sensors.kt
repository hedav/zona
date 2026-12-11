package app.zona

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class Kind { HR, RSC }

data class Found(val address: String, val name: String, val kind: Kind)

data class SensorData(
    val hr: Int = 0, val hrAt: Long = 0,
    val speedMs: Double = 0.0, val cadence: Int = 0, val rscTotalM: Double? = null, val rscAt: Long = 0,
    val hrStatus: String = "sin sensor", val rscStatus: String = "sin sensor",
) {
    fun hrFresh(now: Long = SystemClock.elapsedRealtime()) = hr > 0 && now - hrAt < 5000
    fun rscFresh(now: Long = SystemClock.elapsedRealtime()) = now - rscAt < 4000
}

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("zona", Context.MODE_PRIVATE)
    fun age(c: Context) = p(c).getInt("age", 35)
    fun hrMaxManual(c: Context) = p(c).getInt("hrMax", 0)
    fun hrMax(c: Context) = hrMaxManual(c).takeIf { it > 0 } ?: hrMaxFromAge(age(c))
    fun voice(c: Context) = p(c).getBoolean("voice", true)
    fun kmAlerts(c: Context) = p(c).getBoolean("km", true)
    fun device(c: Context, k: Kind) = p(c).getString("dev_$k", null)
    fun deviceName(c: Context, k: Kind) = p(c).getString("devname_$k", null)
    fun voiceName(c: Context) = p(c).getString("voiceName", null)
    fun voiceRate(c: Context) = p(c).getFloat("voiceRate", 1.0f)
    fun voicePitch(c: Context) = p(c).getFloat("voicePitch", 1.05f)
    fun planDone(c: Context): Set<String> = p(c).getStringSet("plan", emptySet())!!
    fun goal(c: Context) = Goal.decode(p(c).getString("goal", null))
    /** "auto" (pulso si hay banda, si no ritmo), "hr" o "pace". */
    fun mode(c: Context) = p(c).getString("mode", "auto")!!
    fun hrZones(c: Context) = ZoneSet.decode(p(c).getString("zHR", null)) ?: ZoneSet.fromHrMax(hrMax(c))
    fun hrZonesCalibrated(c: Context) = p(c).contains("zHR")
    /** Prioridad: marca reciente (VDOT) > test de evaluación > objetivo (VDOT). */
    fun paceZones(c: Context): ZoneSet? {
        val g = goal(c)
        g?.currentVdot?.let { return ZoneSet.fromVdot(it) }
        return ZoneSet.decode(p(c).getString("zPACE", null)) ?: g?.goalVdot?.let { ZoneSet.fromVdot(it) }
    }
    fun paceZonesCalibrated(c: Context) = p(c).contains("zPACE")
    fun set(c: Context, block: android.content.SharedPreferences.Editor.() -> Unit) = p(c).edit().apply(block).apply()
}

/** Conexión BLE a banda de pulso (0x180D) y podómetro/Speed Cell (0x1814). */
@SuppressLint("MissingPermission")
object Sensors {
    val data = MutableStateFlow(SensorData())
    val found = MutableStateFlow<List<Found>>(emptyList())
    val scanning = MutableStateFlow(false)

    private val gatts = mutableMapOf<Kind, BluetoothGatt>()
    private val main = Handler(Looper.getMainLooper())
    private var wanted = false

    private fun adapter(c: Context): BluetoothAdapter? =
        (c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val uuids = r.scanRecord?.serviceUuids.orEmpty().map { it.uuid.toString() }
            val kind = when {
                Gatt.HR_SERVICE in uuids -> Kind.HR
                Gatt.RSC_SERVICE in uuids -> Kind.RSC
                else -> return
            }
            val f = Found(r.device.address, r.scanRecord?.deviceName ?: r.device.name ?: r.device.address, kind)
            found.update { l -> if (l.any { it.address == f.address }) l else l + f }
        }
    }

    fun scan(c: Context) {
        val s = adapter(c)?.bluetoothLeScanner ?: return
        found.value = emptyList()
        val filters = listOf(Gatt.HR_SERVICE, Gatt.RSC_SERVICE).map {
            ScanFilter.Builder().setServiceUuid(ParcelUuid(UUID.fromString(it))).build()
        }
        s.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb)
        scanning.value = true
        main.postDelayed({ stopScan(c) }, 12_000)
    }

    fun stopScan(c: Context) {
        if (!scanning.value) return
        runCatching { adapter(c)?.bluetoothLeScanner?.stopScan(scanCb) }
        scanning.value = false
    }

    fun connectSaved(c: Context) {
        wanted = true
        Kind.entries.forEach { k -> Prefs.device(c, k)?.let { connect(c, it, k) } }
    }

    fun connect(c: Context, address: String, kind: Kind) {
        val a = adapter(c) ?: return
        if (!a.isEnabled) { status(kind, "Bluetooth apagado"); return }
        gatts.remove(kind)?.close()
        status(kind, "conectando…")
        val dev = a.getRemoteDevice(address)
        gatts[kind] = dev.connectGatt(c.applicationContext, false, callback(kind), BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnectAll() {
        wanted = false
        gatts.values.forEach { it.disconnect(); it.close() }
        gatts.clear()
        data.update { it.copy(hrStatus = "sin conexión", rscStatus = "sin conexión", hr = 0) }
    }

    private fun status(k: Kind, s: String) = data.update { if (k == Kind.HR) it.copy(hrStatus = s) else it.copy(rscStatus = s) }

    private fun callback(kind: Kind) = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, st: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                status(kind, "conectado")
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                status(kind, if (wanted) "reconectando…" else "sin conexión")
                if (wanted && gatts[kind] === g) main.postDelayed({ if (wanted) g.connect() }, 2000)
            }
        }

        @Suppress("DEPRECATION")
        override fun onServicesDiscovered(g: BluetoothGatt, st: Int) {
            val (svc, chr) = if (kind == Kind.HR) Gatt.HR_SERVICE to Gatt.HR_MEASUREMENT else Gatt.RSC_SERVICE to Gatt.RSC_MEASUREMENT
            val ch = g.getService(UUID.fromString(svc))?.getCharacteristic(UUID.fromString(chr))
            if (ch == null) { status(kind, "sensor no compatible"); return }
            g.setCharacteristicNotification(ch, true)
            val d = ch.getDescriptor(UUID.fromString(Gatt.CCC)) ?: return
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                g.writeDescriptor(d)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) = handle(value)

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) ch.value?.let { handle(it) }
        }

        private fun handle(v: ByteArray) {
            val now = SystemClock.elapsedRealtime()
            if (kind == Kind.HR) {
                Gatt.parseHr(v)?.let { hr -> data.update { it.copy(hr = hr, hrAt = now, hrStatus = "conectado") } }
            } else {
                Gatt.parseRsc(v)?.let { r ->
                    data.update { it.copy(speedMs = r.speedMs, cadence = r.cadence, rscTotalM = r.totalM, rscAt = now, rscStatus = "conectado") }
                }
            }
        }
    }
}
