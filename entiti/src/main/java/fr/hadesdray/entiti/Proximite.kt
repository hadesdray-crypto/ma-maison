package fr.hadesdray.entiti

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Distance entre tablettes par le signal Bluetooth (annonce discrète + écoute). Si le Bluetooth n'est pas disponible
 * (pas de permission, pas d'émetteur, vieille tablette), Reunion.proximite retombe sur la qualité du Wi-Fi.
 */
object Proximite {
    private val SERVICE = UUID.fromString("7b1f6c0e-5a4e-4c8e-9a53-2d3e1f0a9b77")
    private val DONNEES = ParcelUuid(UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb"))
    private val mesures = ConcurrentHashMap<String, DoubleArray>()   // identifiant -> [signal lissé en dBm, instant]
    @Volatile private var actif = false
    private var ctx: Context? = null

    private val annonce = object : AdvertiseCallback() {}
    private val ecoute = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            try {
                val d = r.scanRecord?.getServiceData(DONNEES) ?: return
                if (d.size < 4) return
                val id = d.take(4).joinToString("") { String.format("%02x", it.toInt() and 0xff) }
                val rssi = r.rssi.toDouble()
                val avant = mesures[id]
                val lisse = if (avant == null || SystemClock.elapsedRealtime() - avant[1] > 8000) rssi else avant[0] * 0.7 + rssi * 0.3
                mesures[id] = doubleArrayOf(lisse, SystemClock.elapsedRealtime().toDouble())
            } catch (e: Throwable) { }
        }
    }

    /** Droits à demander une fois (position pour écouter sur Android 6 à 11 ; scan et annonce Bluetooth sur Android 12 et plus). */
    fun droits(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun permis(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        return droits().all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    @Suppress("MissingPermission")
    @Synchronized fun demarrer(c: Context) {
        if (actif) return
        try {
            val a = c.applicationContext
            ctx = a
            if (!permis(a)) return
            val ad = (a.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter ?: return
            if (!ad.isEnabled) return
            val id = Mur.idAppareil(a).padEnd(8, '0').take(8)
            val octets = ByteArray(4) { i -> id.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            ad.bluetoothLeAdvertiser?.startAdvertising(
                AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(false).build(),
                AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(SERVICE)).addServiceData(DONNEES, octets).build(),
                annonce
            )
            ad.bluetoothLeScanner?.startScan(
                listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), ecoute
            )
            actif = true
        } catch (e: Throwable) { }
    }

    @Suppress("MissingPermission")
    @Synchronized fun arreter() {
        if (!actif) return
        actif = false
        try {
            val ad = (ctx?.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            ad?.bluetoothLeAdvertiser?.stopAdvertising(annonce)
            ad?.bluetoothLeScanner?.stopScan(ecoute)
        } catch (e: Throwable) { }
        mesures.clear()
    }

    fun etat(): String = if (actif) "actif, " + mesures.size + " tablette(s) entendue(s)" else if (ctx != null && !permis(ctx!!)) "non autorisé (la qualité du Wi-Fi sert de distance)" else "indisponible sur cette tablette (la qualité du Wi-Fi sert de distance)"

    /** Distance estimée en mètres d'après le signal reçu (affaiblissement en espace libre, approximatif). */
    fun distance(rssi: Double): Double = Math.pow(10.0, (-59.0 - rssi) / (10 * 2.2))

    /** 0 (loin, 5 m ou plus) à 100 (contre la tablette). */
    fun pourcentage(rssi: Double): Int = (100 - distance(rssi) * 20).toInt().coerceIn(0, 100)

    /** Proximité mesurée en Bluetooth, ou null s'il n'y a pas de mesure récente. */
    fun reel(id: String): Int? {
        val m = mesures[id.take(8)] ?: return null
        if (SystemClock.elapsedRealtime() - m[1] > 8000) return null
        return pourcentage(m[0])
    }
}
