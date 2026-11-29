package com.example.tbtnav

import android.Manifest
import android.annotation.SuppressLint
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
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.roundToInt

class NavMediaListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "TBTNavMedia"
        private const val MAPS_PKG = "com.google.android.apps.maps"
        private const val DEFAULT_CITY_SPEED_MPS = 7.78 // ~28 km/h urban 2-wheeler baseline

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

    // Trip Odometer & Adaptive Speed Tracker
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

    private val gpsListener = LocationListener { loc ->
        val prev = lastFix
        if (prev != null && loc.accuracy <= 35f) {
            val stepMeters = prev.distanceTo(loc).toDouble()
            // Filter GPS jitter while parked (< 2.5m jump) and absurd teleports (> 250m)
            if (stepMeters in 2.5..250.0) {
                traveledMetersTotal += stepMeters
                TelemetryState.navTraveledMeters = traveledMetersTotal.roundToInt()
            }
        }
        if (loc.hasSpeed() && loc.speed in 2.0f..35.0f) {
            // Smooth exponential moving average of riding speed
            rollingSpeedMps = 0.8 * rollingSpeedMps + 0.2 * loc.speed.toDouble()
        }
        lastFix = loc

        // If user selected Traveled Distance mode, push live odometer updates as they ride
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

        setupMediaSessionTracking()
        scanExistingNotifications()
    }

    override fun onListenerDisconnected() {
        isConnectedListener = false
        instance = null
        stopTripLocationTracking()
        teardownMediaSessionTracking()
        super.onListenerDisconnected()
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
            Log.i(TAG, "Started trip GPS odometer via provider=$provider")
        } catch (e: Exception) {
            Log.w(TAG, "Could not start GPS tracking: ${e.message}")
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

        TelemetryState.currentSongTitle = if (title.isNotEmpty()) {
            if (artist.isNotEmpty()) "$title - $artist" else title
        } else {
            "Unknown Track"
        }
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
        if (sbn?.packageName == MAPS_PKG) {
            handleMapsNotification(sbn)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.packageName == MAPS_PKG) {
            stopNavigationOnScooter()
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

        // Compute eta_d (meters):
        // - Mode A (Traveled Distance ON): Live GPS meters traveled since route started
        // - Mode B (Smart Remaining Distance): Exact Google Maps remaining distance if available,
        //   otherwise (etaMinutes * 60 * rollingSpeedMps) bounded >= turn distance!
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

    private fun buildNavMusicBannerOverride(parsed: ParsedMapsNav): String? {
        if (!AppPrefs.isExtraInfoInMusicEnabled(this)) return null

        if (parsed.roundaboutExit > 0 || parsed.iconId in 12..14) {
            val exitLabel = if (parsed.roundaboutExit > 0) "EXIT ${parsed.roundaboutExit}" else "ROUNDABOUT"
            val road = if (parsed.roadName.isNotEmpty()) " - ${parsed.roadName}" else ""
            return "$exitLabel (${parsed.distanceMeters}m)$road"
        }

        if (parsed.distanceMeters in 1..300 && parsed.roadName.isNotBlank()) {
            return "${parsed.distanceMeters}m: ${parsed.roadName}"
        }

        return null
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
            bannerTitle = TelemetryState.currentSongTitle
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