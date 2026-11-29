package com.example.tbtnav

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {
    private lateinit var editQrToken: EditText
    private lateinit var btnSaveToken: MaterialButton
    private lateinit var switchTraveledDist: MaterialSwitch
    private lateinit var bleDot: View
    private lateinit var bleBadgeText: TextView
    private lateinit var mtuText: TextView
    private lateinit var statusText: TextView
    private lateinit var toggleButton: MaterialButton
    private lateinit var btnNotifAccess: MaterialButton

    private lateinit var cockpitContainer: ScrollView
    private lateinit var labContainer: ScrollView
    private lateinit var bottomNav: BottomNavigationView

    private lateinit var switchAutoMaps: MaterialSwitch
    private lateinit var switchExtraMusicNav: MaterialSwitch
    private lateinit var switchMediaSync: MaterialSwitch

    private lateinit var liveNavIconBadge: TextView
    private lateinit var liveNavPrimaryText: TextView
    private lateinit var liveNavSubText: TextView
    private lateinit var liveNavDistChip: TextView
    private lateinit var liveNavEtaChip: TextView
    private lateinit var liveNavExitChip: TextView

    private lateinit var mediaBannerSourceBadge: TextView
    private lateinit var liveTrackTitle: TextView
    private lateinit var liveClusterBannerText: TextView
    private lateinit var lastScooterRxText: TextView

    private lateinit var iconMeaningLabel: TextView
    private lateinit var editIconI: EditText
    private lateinit var editExitE: EditText
    private lateinit var serviceSpinner: Spinner
    private lateinit var jsonInput: EditText
    private lateinit var lastSentText: TextView
    private lateinit var examplesText: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private val statusPoller = object : Runnable {
        override fun run() {
            syncUiState()
            uiHandler.postDelayed(this, 800)
        }
    }

    private val exNavStart = "{\"data\":{\"i\":0,\"state\":1},\"t\":6}"
    private val exNavTurn  = "{\"data\":{\"i\":10,\"d\":150,\"eta_t\":10,\"eta_d\":4800,\"e\":0},\"t\":6}"
    private val exNavStop  = "{\"data\":{\"i\":0,\"state\":0},\"t\":6}"
    private val exMusic    = "{\"data\":{\"elapsedTime\":45.0,\"st\":\" \",\"state\":1,\"t\":\"Shape of You - Ed Sheeran\",\"trackTime\":233.0},\"t\":2}"
    private val exCallIn   = "{\"data\":{\"state\":1,\"number\":\"+919999999999\"},\"t\":5}"
    private val exCallEnd  = "{\"data\":{\"state\":0,\"number\":\"+919999999999\"},\"t\":5}"

    private val requiredPermissions: Array<String>
        get() {
            val perms = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                perms += Manifest.permission.BLUETOOTH_CONNECT
                perms += Manifest.permission.BLUETOOTH_ADVERTISE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms += Manifest.permission.POST_NOTIFICATIONS
            }
            perms += Manifest.permission.READ_PHONE_STATE
            perms += Manifest.permission.ANSWER_PHONE_CALLS
            perms += Manifest.permission.ACCESS_FINE_LOCATION
            perms += Manifest.permission.ACCESS_COARSE_LOCATION
            return perms.toTypedArray()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupBottomNavigation()
        setupCockpitControls()
        setupBleLabControls()
        UpdateChecker.checkForUpdates(this)
    }

    private fun bindViews() {
        bleDot = findViewById(R.id.bleDot)
        bleBadgeText = findViewById(R.id.bleBadgeText)
        mtuText = findViewById(R.id.mtuText)
        statusText = findViewById(R.id.statusText)
        toggleButton = findViewById(R.id.toggleButton)
        btnNotifAccess = findViewById(R.id.btnNotifAccess)
        switchTraveledDist = findViewById(R.id.switchTraveledDist)
        editQrToken = findViewById(R.id.editQrToken)
        btnSaveToken = findViewById(R.id.btnSaveToken)

        cockpitContainer = findViewById(R.id.cockpitContainer)
        labContainer = findViewById(R.id.labContainer)
        bottomNav = findViewById(R.id.bottomNav)

        switchAutoMaps = findViewById(R.id.switchAutoMaps)
        switchExtraMusicNav = findViewById(R.id.switchExtraMusicNav)
        switchMediaSync = findViewById(R.id.switchMediaSync)

        liveNavIconBadge = findViewById(R.id.liveNavIconBadge)
        liveNavPrimaryText = findViewById(R.id.liveNavPrimaryText)
        liveNavSubText = findViewById(R.id.liveNavSubText)
        liveNavDistChip = findViewById(R.id.liveNavDistChip)
        liveNavEtaChip = findViewById(R.id.liveNavEtaChip)
        liveNavExitChip = findViewById(R.id.liveNavExitChip)

        mediaBannerSourceBadge = findViewById(R.id.mediaBannerSourceBadge)
        liveTrackTitle = findViewById(R.id.liveTrackTitle)
        liveClusterBannerText = findViewById(R.id.liveClusterBannerText)
        lastScooterRxText = findViewById(R.id.lastScooterRxText)

        iconMeaningLabel = findViewById(R.id.iconMeaningLabel)
        editIconI = findViewById(R.id.editIconI)
        editExitE = findViewById(R.id.editExitE)
        serviceSpinner = findViewById(R.id.serviceSpinner)
        jsonInput = findViewById(R.id.jsonInput)
        lastSentText = findViewById(R.id.lastSentText)
        examplesText = findViewById(R.id.examplesText)
    }

    private fun setupBottomNavigation() {
        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_cockpit -> {
                    cockpitContainer.visibility = View.VISIBLE
                    labContainer.visibility = View.GONE
                    true
                }
                R.id.nav_lab -> {
                    cockpitContainer.visibility = View.GONE
                    labContainer.visibility = View.VISIBLE
                    true
                }
                else -> false
            }
        }
    }

    private fun setupCockpitControls() {
        switchAutoMaps.isChecked = AppPrefs.isAutoMapsEnabled(this)
        switchExtraMusicNav.isChecked = AppPrefs.isExtraInfoInMusicEnabled(this)
        switchMediaSync.isChecked = AppPrefs.isMediaSyncEnabled(this)

        // Load previously saved token automatically
        editQrToken.setText(AppPrefs.getQrToken(this))

        btnSaveToken.setOnClickListener {
            val entered = editQrToken.text.toString().trim()
            if (entered.isEmpty()) {
                editQrToken.error = "Token cannot be empty"
                return@setOnClickListener
            }
            AppPrefs.setQrToken(this, entered)
            editQrToken.clearFocus()
            Toast.makeText(this, "Scooter token saved", Toast.LENGTH_SHORT).show()

            // If server is already running, restart it so it advertises the new token immediately
            if (AtherGattServer.isRunning) {
                stopServiceNow()
                uiHandler.postDelayed({ startServiceNow() }, 300)
            }
        }

        switchAutoMaps.setOnCheckedChangeListener { _, isChecked ->
            AppPrefs.setAutoMapsEnabled(this, isChecked)
        }

        switchTraveledDist.isChecked = AppPrefs.isTraveledDistanceEnabled(this)
        switchTraveledDist.setOnCheckedChangeListener { _, isChecked ->
            AppPrefs.setTraveledDistanceEnabled(this, isChecked)
            NavMediaListenerService.instance?.refreshNavDistanceModeNow()
        }

        switchExtraMusicNav.setOnCheckedChangeListener { _, isChecked ->
            AppPrefs.setExtraInfoInMusicEnabled(this, isChecked)
            NavMediaListenerService.instance?.syncClusterMusicBanner(force = true)
        }

        switchMediaSync.setOnCheckedChangeListener { _, isChecked ->
            AppPrefs.setMediaSyncEnabled(this, isChecked)
            NavMediaListenerService.instance?.syncClusterMusicBanner(force = true)
        }

        toggleButton.setOnClickListener {
            if (!hasBluetoothPermissions()) {
                ActivityCompat.requestPermissions(this, requiredPermissions, 1001)
                return@setOnClickListener
            }
            if (AtherGattServer.isRunning) {
                stopServiceNow()
                return@setOnClickListener
            }

            // Auto-save whatever is in the box, or check saved token
            val boxToken = editQrToken.text.toString().trim()
            if (boxToken.isNotEmpty()) {
                AppPrefs.setQrToken(this, boxToken)
            }
            if (AppPrefs.getQrToken(this).isEmpty()) {
                editQrToken.error = "Enter your scooter pairing token first"
                editQrToken.requestFocus()
                Toast.makeText(this, "Enter your scooter pairing token first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (isBluetoothReady()) {
                startServiceNow()
            } else {
                Toast.makeText(this, "Please turn Bluetooth ON first", Toast.LENGTH_SHORT).show()
            }
        }

        btnNotifAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        findViewById<MaterialButton>(R.id.btnMediaPrev).setOnClickListener {
            DeviceController.mediaPrevious(this)
        }
        findViewById<MaterialButton>(R.id.btnMediaPlayPause).setOnClickListener {
            DeviceController.mediaPlayPause(this)
        }
        findViewById<MaterialButton>(R.id.btnMediaNext).setOnClickListener {
            DeviceController.mediaNext(this)
        }
    }

    private fun setupBleLabControls() {
        val serviceOptions = listOf(
            "0: Auto (by \"t\" field)",
            "1: SVC_1 (69e318bc - Init/Ping)",
            "2: SVC_2 (69e318de - Media/Call)",
            "3: SVC_3 (9f30e471 - Media/Call)",
            "4: SVC_TBT (bd617e62 - Navigation)",
            "5: SVC_5 (bd617e63)",
            "6: Broadcast to ALL Subscribed"
        )
        serviceSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            serviceOptions
        )

        jsonInput.setText(exNavTurn)
        examplesText.text = buildString {
            appendLine("// 1. TBT Nav Start (Send ONCE before maneuvers)")
            appendLine(exNavStart)
            appendLine()
            appendLine("// 2. TBT Maneuver (NO state key! i=2..25)")
            appendLine(exNavTurn)
            appendLine()
            appendLine("// 3. TBT Nav Stop")
            appendLine(exNavStop)
            appendLine()
            appendLine("// 4. Music / Roundabout Banner (t=2)")
            appendLine(exMusic)
            appendLine()
            appendLine("// 5. Incoming Call (t=5)")
            appendLine(exCallIn)
            appendLine()
            appendLine("// 6. End Call (t=5)")
            appendLine(exCallEnd)
        }

        findViewById<MaterialButton>(R.id.btnPrevI).setOnClickListener {
            val next = ((editIconI.text.toString().toIntOrNull() ?: 0) - 1).coerceAtLeast(0)
            editIconI.setText(next.toString())
            sendQuickLabManeuver()
        }

        findViewById<MaterialButton>(R.id.btnNextI).setOnClickListener {
            val next = ((editIconI.text.toString().toIntOrNull() ?: 0) + 1).coerceAtMost(32)
            editIconI.setText(next.toString())
            sendQuickLabManeuver()
        }

        findViewById<MaterialButton>(R.id.btnSendQuickI).setOnClickListener {
            sendQuickLabManeuver()
        }

        findViewById<MaterialButton>(R.id.btnSimRoundaboutMusic).setOnClickListener {
            val server = AtherGattServer.instance
            if (server == null || !server.isScooterConnected()) {
                Toast.makeText(this, "Connect scooter first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val exitVal = editExitE.text.toString().toIntOrNull() ?: 2
            server.sendNavSessionState(true)
            uiHandler.postDelayed({
                server.sendManeuverPacket(i = 13, d = 120, etaT = 8, etaD = 3400, e = exitVal)
                if (AppPrefs.isExtraInfoInMusicEnabled(this)) {
                    val banner = "EXIT $exitVal (120m) - Ring Road"
                    server.sendMusicBannerPacket(banner, isPlaying = true)
                    TelemetryState.clusterBannerMode = "NAV EXTRA"
                    TelemetryState.clusterBannerText = banner
                }
            }, 250)
            Toast.makeText(this, "Sent Roundabout i=13 + Music Banner EXIT $exitVal", Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.btnSendJson).setOnClickListener {
            dispatchRawJson(jsonInput.text.toString())
        }

        findViewById<MaterialButton>(R.id.btnClearJson).setOnClickListener {
            jsonInput.setText("")
        }

        findViewById<MaterialButton>(R.id.presetNavStart).setOnClickListener { jsonInput.setText(exNavStart) }
        findViewById<MaterialButton>(R.id.presetNavTurn).setOnClickListener { jsonInput.setText(exNavTurn) }
        findViewById<MaterialButton>(R.id.presetNavStop).setOnClickListener { jsonInput.setText(exNavStop) }
        findViewById<MaterialButton>(R.id.presetMusic).setOnClickListener { jsonInput.setText(exMusic) }
        findViewById<MaterialButton>(R.id.presetCallIn).setOnClickListener { jsonInput.setText(exCallIn) }
        findViewById<MaterialButton>(R.id.presetCallEnd).setOnClickListener { jsonInput.setText(exCallEnd) }
    }

    private fun sendQuickLabManeuver() {
        val iVal = editIconI.text.toString().toIntOrNull() ?: 9
        val eVal = editExitE.text.toString().toIntOrNull() ?: 0
        iconMeaningLabel.text = "i = $iVal : ${TelemetryState.iconDescription(iVal)}"
        val quickJson = "{\"data\":{\"i\":$iVal,\"d\":150,\"eta_t\":10,\"eta_d\":4800,\"e\":$eVal},\"t\":6}"
        jsonInput.setText(quickJson)
        dispatchRawJson(quickJson, forceServiceMode = 4)
    }

    private fun dispatchRawJson(raw: String, forceServiceMode: Int? = null) {
        val server = AtherGattServer.instance
        if (server == null || !AtherGattServer.isRunning) {
            Toast.makeText(this, "Start GATT Server first", Toast.LENGTH_SHORT).show()
            return
        }
        val mode = forceServiceMode ?: serviceSpinner.selectedItemPosition
        server.sendCustomPayload(raw, mode)
            .onSuccess { msg -> lastSentText.text = msg }
            .onFailure { err ->
                lastSentText.text = "Error: ${err.message}"
                Toast.makeText(this, "Error: ${err.message}", Toast.LENGTH_SHORT).show()
            }
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(statusPoller)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(statusPoller)
        super.onPause()
    }

    private fun hasBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val connectOk = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            val advOk = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
            if (!connectOk || !advOk) return false
        }
        return true
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val cn = ComponentName(this, NavMediaListenerService::class.java)
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty()
        return flat.contains(cn.flattenToString())
    }

    private fun isBluetoothReady(): Boolean {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        return adapter != null && adapter.isEnabled
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && hasBluetoothPermissions() && isBluetoothReady()) {
            startServiceNow()
        }
    }

    private fun syncUiState() {
        val listenerGranted = isNotificationListenerEnabled()
        btnNotifAccess.text = if (listenerGranted) "Listener OK" else "Grant Access"
        btnNotifAccess.setTextColor(
            ContextCompat.getColor(this, if (listenerGranted) R.color.accent_emerald else R.color.accent_amber)
        )

        val server = AtherGattServer.instance
        if (AtherGattServer.isRunning && server != null) {
            toggleButton.text = "Stop GATT Server"
            statusText.text = server.getStatusSummary()
            mtuText.text = "MTU: ${server.currentMtu}"

            if (server.isScooterConnected()) {
                bleDot.setBackgroundResource(R.drawable.bg_status_dot_green)
                bleBadgeText.text = "CONNECTED"
            } else {
                bleDot.setBackgroundResource(R.drawable.bg_status_dot_amber)
                bleBadgeText.text = "ADVERTISING"
            }
        } else {
            toggleButton.text = "Start GATT Server"
            mtuText.text = "MTU: --"
            bleDot.setBackgroundResource(R.drawable.bg_status_dot_red)
            bleBadgeText.text = "OFFLINE"

            val manager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter
            statusText.text = when {
            adapter == null -> "No Bluetooth hardware detected"
            !adapter.isEnabled -> "Bluetooth is OFF — enable it in Settings"
            !hasBluetoothPermissions() -> "Tap Start GATT Server to grant permissions"
            AppPrefs.getQrToken(this).isEmpty() -> "Enter your scooter pairing token above and tap Save."
            else -> "Ready (Token saved). Tap Start GATT Server to connect."
        }
        }

        val iVal = TelemetryState.navIconId
        liveNavIconBadge.text = if (TelemetryState.navActive) "i=$iVal (${TelemetryState.iconDescription(iVal)})" else "i = --"
        liveNavPrimaryText.text = TelemetryState.navInstruction
        liveNavSubText.text = TelemetryState.navSubText
        liveNavDistChip.text = if (TelemetryState.navActive) "Turn: ${TelemetryState.navDistanceMeters} m" else "Turn: -- m"
        liveNavExitChip.text = if (TelemetryState.navRoundaboutExit > 0) "Exit: #${TelemetryState.navRoundaboutExit}" else "Exit: --"

        val distLabel = if (AppPrefs.isTraveledDistanceEnabled(this)) "Trip" else "ETA"
        val etaKm = "%.1f".format(TelemetryState.navEtaMeters / 1000.0)
        liveNavEtaChip.text = if (TelemetryState.navActive) {
            "$distLabel: $etaKm km | ${TelemetryState.navEtaMinutes} min"
        } else {
            "$distLabel: -- km | -- min"
        }

        mediaBannerSourceBadge.text = TelemetryState.clusterBannerMode
        liveTrackTitle.text = TelemetryState.currentSongTitle
        liveClusterBannerText.text = "Sent to Cluster (t=2): ${TelemetryState.clusterBannerText}"
        lastScooterRxText.text = "Last Scooter Button RX: ${TelemetryState.lastScooterRx}"
    }

    private fun startServiceNow() {
        ContextCompat.startForegroundService(this, Intent(this, AtherGattServer::class.java))
    }

    private fun stopServiceNow() {
        stopService(Intent(this, AtherGattServer::class.java))
    }
}
