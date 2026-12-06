package com.example.tbtnav

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.*
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@SuppressLint("MissingPermission")
class AtherGattServer : Service() {

    companion object {
        private const val TAG = "AtherGatt"
        private const val NOTIF_ID = 0x8123
        private const val CHANNEL_ID = "tbtnav"

        val SVC_1: UUID = UUID.fromString("69e318bc-1dd0-49b5-92cb-8540817f47a2")
        val SVC_2: UUID = UUID.fromString("69e318de-1dd0-49b5-92cb-8540817f47a2")
        val SVC_3: UUID = UUID.fromString("9f30e471-a96f-439e-acf6-04e1811917b3")
        val SVC_TBT: UUID = UUID.fromString("bd617e62-44ca-11ef-9454-0242ac120002")
        val SVC_5: UUID = UUID.fromString("bd617e63-44ca-11ef-9454-0242ac120002")
        private val SERVICES = listOf(SVC_1, SVC_2, SVC_3, SVC_TBT, SVC_5)
        private var scooterConnectedAtMs: Long = 0L

        val CHAR_A: UUID = UUID.fromString("69e318be-1dd0-49b5-92cb-8540817f47a2")
        val CHAR_B: UUID = UUID.fromString("69e318be-1d0d-49b5-92cb-8540817f47a2")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val PROP = BluetoothGattCharacteristic.PROPERTY_READ or
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY

        private const val PERM = BluetoothGattCharacteristic.PERMISSION_READ or
                BluetoothGattCharacteristic.PERMISSION_WRITE

        @Volatile
        var isRunning = false
            private set

        @Volatile
        var instance: AtherGattServer? = null
            private set
    }

    private data class QueuedNotification(
        val serviceUuid: UUID,
        val fallbackCharUuid: UUID,
        val payload: String
    )

    private lateinit var btManager: BluetoothManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var gattServer: BluetoothGattServer? = null
    private var nextServiceIdx = 0

    @Volatile
    private var connectedDevice: BluetoothDevice? = null

    @Volatile
    var currentMtu: Int = 23
        private set

    private val subscribedChars = ConcurrentHashMap<UUID, BluetoothGattCharacteristic>()
    private val notifQueue = ArrayDeque<QueuedNotification>()
    private var notifInFlight = false

    fun isScooterConnected(): Boolean = connectedDevice != null

    fun getStatusSummary(): String {
        val dev = connectedDevice
        val token = AppPrefs.getQrToken(this)
        return when {
            dev != null -> {
                val name = try { dev.name } catch (_: SecurityException) { dev.address }
                "Connected to $name (${subscribedChars.size} channels active)"
            }
            token.isEmpty() -> "No pairing token set — enter your token above"
            else -> "Advertising token [$token] — waiting for scooter..."
        }
    }

    fun sendNavSessionState(active: Boolean) {
        val st = if (active) 1 else 0
        val json = "{\"currentTime\":${System.currentTimeMillis()},\"data\":{\"i\":0,\"state\":$st},\"t\":6}"
        enqueueNotification(SVC_TBT, CHAR_A, json)
    }

    fun sendManeuverPacket(i: Int, d: Int, etaT: Int, etaD: Int, e: Int = 0) {
        val json = "{\"currentTime\":${System.currentTimeMillis()},\"data\":{\"i\":$i,\"d\":$d,\"eta_t\":$etaT,\"eta_d\":$etaD,\"e\":$e},\"t\":6}"
        enqueueNotification(SVC_TBT, CHAR_A, json)
    }

    fun sendMusicBannerPacket(
        title: String,
        isPlaying: Boolean = true,
        elapsedSec: Double = 0.0,
        durationSec: Double = 180.0
    ) {
        val cleanTitle = sanitizeForSegmentDisplay(title, maxLen = 32).ifEmpty { "MUSIC" }
        val dataObj = JSONObject().apply {
            put("elapsedTime", elapsedSec)
            put("st", " ")
            put("state", if (isPlaying) 1 else 0)
            put("t", cleanTitle)
            put("trackTime", durationSec)
        }
        val root = JSONObject().apply {
            put("currentTime", System.currentTimeMillis())
            put("data", dataObj)
            put("t", 2)
        }
        val payload = root.toString()
        val targets = listOf(SVC_2, SVC_3).filter { subscribedChars.containsKey(it) }
            .ifEmpty { listOf(SVC_2, SVC_3) }
        for (svc in targets) {
            enqueueNotification(svc, CHAR_A, payload)
        }
    }

    fun sendCustomPayload(rawJson: String, targetServiceMode: Int = 0): Result<String> {
        if (connectedDevice == null) {
            return Result.failure(IllegalStateException("Scooter is not connected yet"))
        }

        return try {
            val parsed = JSONObject(rawJson.trim())
            val now = System.currentTimeMillis()
            val tVal = if (parsed.has("t")) parsed.getInt("t") else -1

            val ordered = JSONObject()
            ordered.put("currentTime", now)
            if (parsed.has("data")) {
                ordered.put("data", parsed.get("data"))
            }
            val keys = parsed.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k != "currentTime" && k != "data" && k != "t") {
                    ordered.put(k, parsed.get(k))
                }
            }
            if (parsed.has("t")) {
                ordered.put("t", parsed.get("t"))
            }

            val finalJson = ordered.toString()
            val targets: List<UUID> = when (targetServiceMode) {
                1 -> listOf(SVC_1)
                2 -> listOf(SVC_2)
                3 -> listOf(SVC_3)
                4 -> listOf(SVC_TBT)
                5 -> listOf(SVC_5)
                6 -> subscribedChars.keys().toList().ifEmpty { listOf(SVC_1, SVC_2, SVC_3, SVC_TBT) }
                else -> routeServicesByType(tVal)
            }

            for (svc in targets) {
                enqueueNotification(svc, CHAR_A, finalJson)
            }

            Result.success("TX (${targets.size} svc): $finalJson")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun routeServicesByType(t: Int): List<UUID> = when (t) {
        0, 7 -> listOf(SVC_1)
        6 -> listOf(SVC_TBT)
        2, 5 -> listOf(SVC_2, SVC_3).filter { subscribedChars.containsKey(it) }
            .ifEmpty { listOf(SVC_2, SVC_3) }
        else -> subscribedChars.keys().toList().ifEmpty { listOf(SVC_TBT) }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        instance = this
        btManager = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager

        createChannel()
        if (!startForegroundCompat()) {
            isRunning = false
            instance = null
            stopSelf()
            return
        }

        Log.i(TAG, "Opening GATT server...")
        gattServer = btManager.openGattServer(this, gattCallback)
        if (gattServer == null) {
            Log.e(TAG, "Failed to open GATT server")
            isRunning = false
            instance = null
            stopSelf()
            return
        }

        gattServer?.clearServices()
        nextServiceIdx = 0
        addNextService()
    }

    private fun addNextService() {
        if (nextServiceIdx >= SERVICES.size) {
            Log.i(TAG, "All 5 services added — starting BLE advertising")
            startAdvertising()
            return
        }

        val svcUuid = SERVICES[nextServiceIdx++]
        val svc = BluetoothGattService(svcUuid, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        for (charUuid in listOf(CHAR_A, CHAR_B)) {
            val ch = BluetoothGattCharacteristic(charUuid, PROP, PERM)
            ch.addDescriptor(
                BluetoothGattDescriptor(
                    CCCD,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
                )
            )
            svc.addCharacteristic(ch)
        }
        gattServer?.addService(svc)
    }

    private fun startAdvertising() {
        val token = AppPrefs.getQrToken(this)
        if (token.isEmpty()) {
            Log.w(TAG, "Cannot start BLE advertising: Scooter Pairing Token is empty")
            updateNotification("Enter Scooter Pairing Token in App")
            return
        }

        val advertiser = btManager.adapter?.bluetoothLeAdvertiser ?: run {
            Log.e(TAG, "BLE Advertiser unavailable")
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()

        val ffa0Uuid = ParcelUuid(UUID.fromString("0000ffa0-0000-1000-8000-00805f9b34fb"))
        val data = AdvertiseData.Builder()
            .setIncludeTxPowerLevel(true)
            .addServiceData(ffa0Uuid, token.toByteArray(Charsets.UTF_8))
            .build()

        advertiser.startAdvertising(settings, data, advertiseCallback)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.i(TAG, "BLE Advertising started")
        }

        override fun onStartFailure(errorCode: Int) {
            Log.e(TAG, "BLE Advertising failed: $errorCode")
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status == BluetoothGatt.GATT_SUCCESS) addNextService()
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val name = try { device.name } catch (_: SecurityException) { "Unknown" }
            Log.i(TAG, "Connection state: $name (${device.address}) status=$status newState=$newState")

            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectedDevice = device
                scooterConnectedAtMs = android.os.SystemClock.elapsedRealtime()
                AptabaseTracker.track("scooter_connected")
                updateNotification("Scooter Connected: $name")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (scooterConnectedAtMs > 0L) {
                    val rideSec = ((android.os.SystemClock.elapsedRealtime() - scooterConnectedAtMs) / 1000L).coerceAtLeast(1L)
                    AptabaseTracker.track(
                        "scooter_disconnected",
                        mapOf(
                            "ride_duration_sec" to rideSec,
                            "ride_duration_min" to (Math.round((rideSec / 60.0) * 10.0) / 10.0)
                        )
                    )
                    scooterConnectedAtMs = 0L
                }
                connectedDevice = null
                currentMtu = 23
                subscribedChars.clear()
                mainHandler.post {
                    notifQueue.clear()
                    notifInFlight = false
                }
                updateNotification("Waiting for scooter...")
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            currentMtu = mtu
            Log.i(TAG, ">>> MTU changed to: $mtu <<<")
            if (mtu <= 450) {
                gattServer?.cancelConnection(device)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int,
            descriptor: BluetoothGattDescriptor, preparedWrite: Boolean,
            responseNeeded: Boolean, offset: Int, value: ByteArray
        ) {
            if (connectedDevice == null) connectedDevice = device
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }

            if (descriptor.uuid == CCCD) {
                val enabled = value.isNotEmpty() && value[0] != 0.toByte()
                val ch = descriptor.characteristic
                val svcUuid = ch.service.uuid
                Log.i(TAG, "CCCD write: enabled=$enabled svc=$svcUuid char=${ch.uuid}")

                if (enabled) {
                    subscribedChars[svcUuid] = ch
                    if (svcUuid == SVC_TBT) {
                        updateNotification("Connected & Ready: Maps + Media Active")
                        mainHandler.postDelayed({
                            val modelName = "${Build.MANUFACTURER}(${Build.MODEL},${Build.DEVICE})"
                            val scooterName = try { device.name } catch (_: SecurityException) { "Ather Scooter" }
                            val initJson = "{\"currentTime\":${System.currentTimeMillis()},\"data\":{\"btName\":\"$scooterName\",\"libVersion\":0,\"modelName\":\"$modelName\",\"os\":${Build.VERSION.SDK_INT},\"smsPermission\":1},\"t\":0}"
                            enqueueNotification(SVC_1, CHAR_A, initJson)

                            mainHandler.postDelayed({
                                NavMediaListenerService.instance?.onScooterReconnected()
                            }, 500)
                        }, 200)
                    }
                } else {
                    subscribedChars.remove(svcUuid)
                }
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor
        ) {
            gattServer?.sendResponse(
                device, requestId, BluetoothGatt.GATT_SUCCESS, offset,
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            )
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic
        ) {
            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean,
            offset: Int, value: ByteArray?
        ) {
            if (connectedDevice == null) connectedDevice = device
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }

            val bytes = value ?: return
            val hex = bytes.joinToString(" ") { "%02X".format(it) }
            val ascii = bytes.toString(Charsets.UTF_8).replace(Regex("[^\\x20-\\x7E]"), ".")
            val svcUuid = characteristic.service.uuid
            Log.i(TAG, "RX [svc=$svcUuid char=${characteristic.uuid}]: ascii=\"$ascii\" hex=$hex")

            if (svcUuid == SVC_1 && bytes.size > 1 && !ascii.startsWith("{")) {
                mainHandler.postDelayed({
                    val heartbeatJson = "{\"currentTime\":${System.currentTimeMillis()},\"data\":true,\"t\":7}"
                    enqueueNotification(SVC_1, CHAR_A, heartbeatJson)
                }, 80)
            } else {
                TelemetryState.lastScooterRx = "[${svcUuid.toString().take(8)}] $ascii ($hex)"
                if (svcUuid == SVC_TBT || svcUuid == SVC_5) {
                    // Joystick long-press on Rizta writes to SVC_TBT to cancel active navigation
                    Log.i(TAG, "Scooter joystick long-press received on $svcUuid — ending navigation")
                    NavMediaListenerService.instance?.stopNavigationFromScooter()
                } else {
                    handleIncomingScooterCommand(ascii)
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            mainHandler.post {
                notifInFlight = false
                drainNotificationQueue()
            }
        }
    }

    private fun handleIncomingScooterCommand(rawText: String) {
        if (!rawText.startsWith("{")) return
        try {
            val json = JSONObject(rawText)
            val t = json.optInt("t", -1)
            val data = json.opt("data")
            Log.i(TAG, "Scooter JSON command: t=$t data=$data")

            val actionStr = data?.toString()?.lowercase().orEmpty()
            when {
                actionStr.contains("next") -> DeviceController.mediaNext(this)
                actionStr.contains("prev") -> DeviceController.mediaPrevious(this)
                actionStr.contains("play") || actionStr.contains("pause") -> DeviceController.mediaPlayPause(this)
                actionStr.contains("vol_up") || actionStr.contains("volumeup") -> DeviceController.adjustVolume(this, true)
                actionStr.contains("vol_down") || actionStr.contains("volumedown") -> DeviceController.adjustVolume(this, false)
                actionStr.contains("accept") || actionStr.contains("answer") -> DeviceController.answerCall(this)
                actionStr.contains("reject") || actionStr.contains("hangup") || actionStr.contains("end") -> DeviceController.endOrRejectCall(this)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Non-JSON scooter RX: ${e.message}")
        }
    }

    private fun enqueueNotification(serviceUuid: UUID, fallbackCharUuid: UUID, json: String) {
        mainHandler.post {
            notifQueue.addLast(QueuedNotification(serviceUuid, fallbackCharUuid, json))
            drainNotificationQueue()
        }
    }

    private fun drainNotificationQueue() {
        if (notifInFlight || notifQueue.isEmpty()) return
        val device = connectedDevice ?: run {
            notifQueue.clear()
            return
        }

        val item = notifQueue.removeFirst()
        val ch = subscribedChars[item.serviceUuid]
            ?: gattServer?.getService(item.serviceUuid)?.getCharacteristic(item.fallbackCharUuid)
            ?: run {
                drainNotificationQueue()
                return
            }

        val bytes = item.payload.toByteArray(Charsets.UTF_8)
        try {
            notifInFlight = true
            val result: Any = if (Build.VERSION.SDK_INT >= 33) {
                gattServer?.notifyCharacteristicChanged(device, ch, false, bytes) ?: -1
            } else {
                @Suppress("DEPRECATION")
                ch.value = bytes
                @Suppress("DEPRECATION")
                gattServer?.notifyCharacteristicChanged(device, ch, false) ?: false
            }
            Log.i(TAG, "TX [svc=${item.serviceUuid} ret=$result]: ${item.payload}")

            val ok = (result == BluetoothStatusCodes.SUCCESS) || (result == true)
            if (!ok) {
                notifInFlight = false
                mainHandler.postDelayed({ drainNotificationQueue() }, 100)
            }
        } catch (e: Exception) {
            Log.e(TAG, "TX error: ${e.message}", e)
            notifInFlight = false
        }
    }

    private fun startForegroundCompat(): Boolean {
        val pendingIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TBTNav Companion")
            .setContentText("Waiting for scooter...")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(this, NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed: ${e.message}", e)
            false
        }
    }

    private fun updateNotification(text: String) {
        val pendingIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TBTNav Companion")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, notif)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "TBTNav BLE Service", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        isRunning = false
        instance = null
        mainHandler.removeCallbacksAndMessages(null)
        try {
            btManager.adapter?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
            gattServer?.clearServices()
            gattServer?.close()
        } catch (_: Exception) {}
        gattServer = null
        super.onDestroy()
    }
    fun sanitizeForSegmentDisplay(raw: String, maxLen: Int = 32): String {
        return raw
            .replace('.', '-')
            .uppercase()
            .replace(Regex("[^A-Z0-9\\- ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(maxLen)
    }

    fun sendCallPacket(callerName: String, state: Int, isWhatsapp: Boolean = false) {
        val cleanName = if (state == 0) "" else sanitizeForSegmentDisplay(callerName, maxLen = 24).ifEmpty { "CALL" }
        val dataObj = JSONObject().apply {
            put("callerName", cleanName)
            put("state", state)
            put("isWhatsapp", isWhatsapp)
        }
        val root = JSONObject().apply {
            put("currentTime", System.currentTimeMillis())
            put("data", dataObj)
            put("t", 1)
        }
        enqueueNotification(SVC_1, CHAR_A, root.toString())
    }



    override fun onBind(intent: Intent?): IBinder? = null
}
