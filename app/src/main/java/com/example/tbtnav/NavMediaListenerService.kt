package com.example.tbtnav

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.roundToInt

class NavMediaListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "TBTNavMedia"
        private const val MAPS_PKG = "com.google.android.apps.maps"
        private const val WHATSAPP_PKG = "com.whatsapp"
        private const val WHATSAPP_BIZ_PKG = "com.whatsapp.w4b"
        private const val DEFAULT_CITY_SPEED_MPS = 7.78 // ~28 km/h

        @Volatile
        var isConnectedListener: Boolean = false
            private set

        @Volatile
        var instance: NavMediaListenerService? = null
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeControllers = listOf<MediaController>()

    // Call state tracking (t=1)
    private var telephonyManager: TelephonyManager? = null
    private var lastCallState = TelephonyManager.CALL_STATE_IDLE
    private var activeCallerName = ""
    private var activeCallIsWhatsapp = false

    // Trip Odometer & Speed Tracker
    private var locationManager: LocationManager? = null
    private var trackingGps = false
    private var lastFix: Location? = null
    private var traveledMetersTotal: Double = 0.0
    private var rollingSpeedMps: Double = DEFAULT_CITY_SPEED_MPS

    private var navSessionStartedOnScooter = false
    private var lastNavPayloadSignature = ""
    private var lastMusicBannerSent = ""
    private var activeNavOverrideBanner: String? = null
    private var lastParsedMaps: ParsedMapsNav? = null

    @Suppress("DEPRECATION")
    private val phoneStateListener = object : PhoneStateListener() {
        @Deprecated("Deprecated in Java")
        override fun onCallStateChanged(state: Int, phoneNumber: String?) {
            if (state == lastCallState) return
            lastCallState = state

            val server = AtherGattServer.instance ?: return
            when (state) {
                TelephonyManager.CALL_STATE_RINGING -> {
                    val caller = activeCallerName.ifEmpty { phoneNumber.orEmpty().ifEmpty { "INCOMING" } }
                    activeCallerName = caller
                    activeCallIsWhatsapp = false
                    if (server.isScooterConnected()) {
                        server.sendCallPacket(callerName = caller, state = 1, isWhatsapp = false)
                    }
                }
                TelephonyManager.CALL_STATE_OFFHOOK -> {
                    val caller = activeCallerName.ifEmpty { phoneNumber.orEmpty().ifEmpty { "ON CALL" } }
                    if (server.isScooterConnected()) {
                        server.sendCallPacket(callerName = caller, state = 2, isWhatsapp = activeCallIsWhatsapp)
                    }
                }
                TelephonyManager.CALL_STATE_IDLE -> {
                    activeCallerName = ""
                    activeCallIsWhatsapp = false
                    if (server.isScooterConnected()) {
                        server.sendCallPacket(callerName = "", state = 0, isWhatsapp = false)
                    }
                    // Restore music/nav banner after call ends
                    syncClusterMusicBanner(force = true)
                }
            }
        }
    }

    private val gpsListener = LocationListener { loc ->
        val prev = lastFix
        if (prev != null && loc.accuracy <= 35f) {
            val stepMeters = prev.distanceTo(loc).toDouble()
            if (stepMeters in 2.5..250.0) {
                traveledMetersTotal += stepMeters
                TelemetryState.navTraveledMeters = traveledMetersTotal.roundToInt()
            }
        }
        if (loc.hasSpeed() && loc.speed in 2.0f..35.0f) {
            rollingSpeedMps = 0.8 * rollingSpeedMps + 0.2 * loc.speed.toDouble()
        }
        lastFix = loc

        if (TelemetryState.navActive && AppPrefs.isTraveledDistanceEnabled(this)) {
            lastParsedMaps?.let { pushNavToScooter(it) }
        }
    }

    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        bindMediaControllers(controllers ?: emptyList())
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            refreshCurrentMediaState()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            refreshCurrentMediaState()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnectedListener = true
        instance = this
        locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        Log.i(TAG, "NotificationListenerService connected")

        setupCallTracking()
        setupMediaSessionTracking()
        scanExistingNotifications()
    }

    override fun onListenerDisconnected() {
        isConnectedListener = false
        instance = null
        teardownCallTracking()
        stopTripLocationTracking()
        teardownMediaSessionTracking()
        super.onListenerDisconnected()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun setupCallTracking() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        try {
            telephonyManager = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            telephonyManager?.listen(phoneStateListener, PhoneStateListener.LISTEN_CALL_STATE)
        } catch (e: Exception) {
            Log.w(TAG, "PhoneStateListener error: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun teardownCallTracking() {
        try {
            telephonyManager?.listen(phoneStateListener, PhoneStateListener.LISTEN_NONE)
        } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun startTripLocationTracking() {
        if (trackingGps) return
        val lm = locationManager ?: return
        val fineOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarseOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fineOk && !coarseOk) return

        try {
            traveledMetersTotal = 0.0
            lastFix = null
            TelemetryState.navTraveledMeters = 0

            val provider = when {
                fineOk && lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                else -> LocationManager.PASSIVE_PROVIDER
            }
            lm.requestLocationUpdates(provider, 2000L, 5f, gpsListener, Looper.getMainLooper())
            trackingGps = true
        } catch (e: Exception) {
            Log.w(TAG, "GPS tracking error: ${e.message}")
        }
    }

    private fun stopTripLocationTracking() {
        if (!trackingGps) return
        try {
            locationManager?.removeUpdates(gpsListener)
        } catch (_: Exception) {}
        trackingGps = false
        lastFix = null
    }

    private fun setupMediaSessionTracking() {
        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            mediaSessionManager = msm
            val cn = ComponentName(this, NavMediaListenerService::class.java)
            msm.addOnActiveSessionsChangedListener(sessionsChangedListener, cn, handler)
            bindMediaControllers(msm.getActiveSessions(cn))
        } catch (e: Exception) {
            Log.e(TAG, "MediaSession setup error: ${e.message}")
        }
    }

    private fun teardownMediaSessionTracking() {
        try {
            activeControllers.forEach { it.unregisterCallback(mediaCallback) }
            activeControllers = emptyList()
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        } catch (_: Exception) {}
    }

    private fun bindMediaControllers(controllers: List<MediaController>) {
        activeControllers.forEach {
            try { it.unregisterCallback(mediaCallback) } catch (_: Exception) {}
        }
        activeControllers = controllers.filter { it.packageName != MAPS_PKG }
        activeControllers.forEach {
            try { it.registerCallback(mediaCallback, handler) } catch (_: Exception) {}
        }
        refreshCurrentMediaState()
    }

    fun refreshCurrentMediaState() {
        val primary = activeControllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: activeControllers.firstOrNull()

        if (primary == null) {
            TelemetryState.currentSongTitle = "No media playing"
            TelemetryState.currentSongArtist = ""
            TelemetryState.isMusicPlaying = false
            TelemetryState.elapsedSec = 0.0
            TelemetryState.durationSec = 0.0
            syncClusterMusicBanner()
            return
        }

        val meta = primary.metadata
        val pb = primary.playbackState
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim().orEmpty()
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.trim().orEmpty()
        val durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val posMs = pb?.position ?: 0L
        val playing = pb?.state == PlaybackState.STATE_PLAYING

        // Keep song title clean for the 11-char segment display (title only, no noisy separators)
        TelemetryState.currentSongTitle = title.ifEmpty { "MUSIC" }
        TelemetryState.currentSongArtist = artist
        TelemetryState.isMusicPlaying = playing
        TelemetryState.elapsedSec = (posMs.coerceAtLeast(0L)) / 1000.0
        TelemetryState.durationSec = (durationMs.coerceAtLeast(0L)) / 1000.0

        syncClusterMusicBanner()
    }

    private fun scanExistingNotifications() {
        try {
            activeNotifications?.forEach { sbn ->
                if (sbn.packageName == MAPS_PKG) {
                    handleMapsNotification(sbn)
                }
            }
        } catch (_: Exception) {}
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        when (sbn.packageName) {
            MAPS_PKG -> handleMapsNotification(sbn)
            WHATSAPP_PKG, WHATSAPP_BIZ_PKG -> handlePossibleWhatsappCall(sbn, removed = false)
            else -> {
                // Capture contact display name from Android Dialer incoming call notification
                if (sbn.notification.category == Notification.CATEGORY_CALL) {
                    val caller = sbn.notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                    if (caller.isNotEmpty()) {
                        activeCallerName = caller
                        if (lastCallState == TelephonyManager.CALL_STATE_RINGING) {
                            AtherGattServer.instance?.sendCallPacket(caller, state = 1, isWhatsapp = false)
                        }
                    }
                }
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        when (sbn.packageName) {
            MAPS_PKG -> stopNavigationOnScooter()
            WHATSAPP_PKG, WHATSAPP_BIZ_PKG -> handlePossibleWhatsappCall(sbn, removed = true)
        }
    }

    private fun handlePossibleWhatsappCall(sbn: StatusBarNotification, removed: Boolean) {
        val notif = sbn.notification
        val isCall = notif.category == Notification.CATEGORY_CALL ||
                (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (!isCall) return

        val extras = notif.extras ?: return
        val caller = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.lowercase().orEmpty()

        val looksLikeWaCall = body.contains("voice call") || body.contains("video call") ||
                body.contains("ringing") || body.contains("ongoing") || activeCallIsWhatsapp
        if (!looksLikeWaCall) return

        val server = AtherGattServer.instance ?: return
        if (removed) {
            activeCallIsWhatsapp = false
            activeCallerName = ""
            if (server.isScooterConnected()) {
                server.sendCallPacket("", state = 0, isWhatsapp = true)
            }
            syncClusterMusicBanner(force = true)
        } else {
            activeCallIsWhatsapp = true
            activeCallerName = caller.ifEmpty { "WHATSAPP" }
            val callState = if (body.contains("incoming") || body.contains("ringing")) 1 else 2
            if (server.isScooterConnected()) {
                server.sendCallPacket(activeCallerName, state = callState, isWhatsapp = true)
            }
        }
    }

    private fun handleMapsNotification(sbn: StatusBarNotification) {
        if (!AppPrefs.isAutoMapsEnabled(this)) return
        val parsed = GoogleMapsParser.parse(sbn.notification) ?: return

        if (!TelemetryState.navActive) {
            startTripLocationTracking()
        }
        lastParsedMaps = parsed
        pushNavToScooter(parsed)

        activeNavOverrideBanner = buildNavMusicBannerOverride(parsed)
        syncClusterMusicBanner()
    }

    fun refreshNavDistanceModeNow() {
        lastNavPayloadSignature = ""
        lastParsedMaps?.let { pushNavToScooter(it) }
    }

    private fun pushNavToScooter(parsed: ParsedMapsNav) {
        val useTraveled = AppPrefs.isTraveledDistanceEnabled(this)

        val computedEtaMeters: Int = if (useTraveled) {
            TelemetryState.navTraveledMeters
        } else {
            parsed.remainingMeters ?: max(
                parsed.distanceMeters,
                (parsed.etaMinutes * 60.0 * rollingSpeedMps).roundToInt()
            )
        }

        TelemetryState.navActive = true
        TelemetryState.navInstruction = parsed.actionTitle
        TelemetryState.navSubText = parsed.rawSubText.ifEmpty { "Active route" }
        TelemetryState.navIconId = parsed.iconId
        TelemetryState.navDistanceMeters = parsed.distanceMeters
        TelemetryState.navEtaMinutes = parsed.etaMinutes
        TelemetryState.navEtaMeters = computedEtaMeters
        TelemetryState.navRoundaboutExit = parsed.roundaboutExit

        val server = AtherGattServer.instance
        if (server != null && server.isScooterConnected()) {
            if (!navSessionStartedOnScooter) {
                navSessionStartedOnScooter = true
                server.sendNavSessionState(active = true)
            }

            val sig = "${parsed.iconId}|${parsed.distanceMeters}|${parsed.etaMinutes}|$computedEtaMeters|${parsed.roundaboutExit}"
            if (sig != lastNavPayloadSignature) {
                lastNavPayloadSignature = sig
                handler.postDelayed({
                    server.sendManeuverPacket(
                        i = parsed.iconId,
                        d = parsed.distanceMeters,
                        etaT = parsed.etaMinutes,
                        etaD = computedEtaMeters,
                        e = parsed.roundaboutExit
                    )
                }, 120)
            }
        }
    }

    /**
     * Formats extra Maps info strictly for the 11-character alphanumeric segment LCD:
     * - Only A-Z, 0-9, spaces, and '-' (used as decimal point: 12.2 km -> 12-2KM)
     * - No extra whitespace or special characters
     * - Fits within 11 chars so roundabout exits & distances never scroll off-screen
     */
    private fun buildNavMusicBannerOverride(parsed: ParsedMapsNav): String? {
        if (!AppPrefs.isExtraInfoInMusicEnabled(this)) return null

        val distCompact = formatSegmentDistance(parsed.distanceMeters) // e.g., "150M" or "1-2KM"
        val cleanRoad = cleanAlphanumeric(parsed.roadName)

        // Priority 1: Roundabout Exit -> e.g. "EXIT 2 150M" (11 chars exact!)
        if (parsed.roundaboutExit > 0 || parsed.iconId in 12..14) {
            val exitTag = if (parsed.roundaboutExit > 0) "EXIT ${parsed.roundaboutExit}" else "RNDABOUT"
            return "$exitTag $distCompact".trim().take(11)
        }

        // Priority 2: Upcoming street hint within 300m -> e.g. "150M MG RD" (<= 11 chars!)
        if (parsed.distanceMeters in 1..300 && cleanRoad.isNotEmpty()) {
            val combined = "$distCompact $cleanRoad".trim()
            return combined.take(11).trim()
        }

        return null
    }

    private fun formatSegmentDistance(meters: Int): String {
        if (meters <= 0) return ""
        return if (meters >= 1000) {
            val tenths = ((meters / 100.0).roundToInt())
            val whole = tenths / 10
            val dec = tenths % 10
            if (dec == 0) "${whole}KM" else "${whole}-${dec}KM"
        } else {
            "${meters}M"
        }
    }

    private fun cleanAlphanumeric(input: String): String {
        return input
            .replace('.', '-')
            .uppercase()
            .replace(Regex("[^A-Z0-9\\- ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun syncClusterMusicBanner(force: Boolean = false) {
        val server = AtherGattServer.instance ?: return
        if (!server.isScooterConnected()) return

        val extraEnabled = AppPrefs.isExtraInfoInMusicEnabled(this)
        val mediaEnabled = AppPrefs.isMediaSyncEnabled(this)
        val overrideText = if (extraEnabled) activeNavOverrideBanner else null

        val bannerTitle: String
        val isPlayingFlag: Int
        val elapsed: Double
        val total: Double

        if (!overrideText.isNullOrBlank()) {
            bannerTitle = overrideText
            isPlayingFlag = 1
            elapsed = 1.0
            total = 100.0
            TelemetryState.clusterBannerMode = "NAV EXTRA"
        } else if (mediaEnabled && TelemetryState.currentSongTitle != "No media playing") {
            bannerTitle = cleanAlphanumeric(TelemetryState.currentSongTitle).ifEmpty { "MUSIC" }
            isPlayingFlag = if (TelemetryState.isMusicPlaying) 1 else 0
            elapsed = TelemetryState.elapsedSec
            total = TelemetryState.durationSec.coerceAtLeast(1.0)
            TelemetryState.clusterBannerMode = if (TelemetryState.isMusicPlaying) "MUSIC" else "PAUSED"
        } else {
            TelemetryState.clusterBannerMode = "IDLE"
            TelemetryState.clusterBannerText = "--"
            return
        }

        val sendKey = "$bannerTitle|$isPlayingFlag"
        if (!force && sendKey == lastMusicBannerSent) return
        lastMusicBannerSent = sendKey
        TelemetryState.clusterBannerText = bannerTitle

        server.sendMusicBannerPacket(
            title = bannerTitle,
            isPlaying = isPlayingFlag == 1,
            elapsedSec = elapsed,
            durationSec = total
        )
    }

    fun stopNavigationFromScooter() {
        handler.post { stopNavigationOnScooter() }
    }

    private fun stopNavigationOnScooter() {
        stopTripLocationTracking()
        lastParsedMaps = null
        traveledMetersTotal = 0.0

        TelemetryState.navActive = false
        TelemetryState.navInstruction = "No active Google Maps route"
        TelemetryState.navSubText = "Navigation ended"
        TelemetryState.navIconId = 0
        TelemetryState.navDistanceMeters = 0
        TelemetryState.navTraveledMeters = 0
        TelemetryState.navRoundaboutExit = 0
        activeNavOverrideBanner = null
        lastNavPayloadSignature = ""

        if (navSessionStartedOnScooter) {
            navSessionStartedOnScooter = false
            AtherGattServer.instance?.sendNavSessionState(active = false)
        }
        syncClusterMusicBanner(force = true)
    }

    fun onScooterReconnected() {
        navSessionStartedOnScooter = false
        lastNavPayloadSignature = ""
        lastMusicBannerSent = ""
        scanExistingNotifications()
        refreshCurrentMediaState()
    }
}