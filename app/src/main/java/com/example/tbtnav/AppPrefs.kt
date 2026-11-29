package com.example.tbtnav

import android.content.Context

object AppPrefs {
    private const val PREF_NAME = "tbtnav_prefs"
    private const val KEY_AUTO_MAPS = "auto_maps_sync"
    private const val KEY_EXTRA_MUSIC_NAV = "extra_music_nav"
    private const val KEY_MEDIA_SYNC = "media_sync"
    private const val KEY_TRAVELED_DIST = "use_traveled_dist_in_etad"
    private const val KEY_QR_TOKEN = "scooter_qr_token"

    fun getQrToken(ctx: Context): String =
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(KEY_QR_TOKEN, "").orEmpty()

    fun setQrToken(ctx: Context, token: String) {
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QR_TOKEN, token.trim())
            .apply()
    }

    fun isAutoMapsEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_MAPS, true)

    fun setAutoMapsEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_MAPS, enabled).apply()
    }

    fun isExtraInfoInMusicEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getBoolean(KEY_EXTRA_MUSIC_NAV, true)

    fun setExtraInfoInMusicEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_EXTRA_MUSIC_NAV, enabled).apply()
    }

    fun isMediaSyncEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getBoolean(KEY_MEDIA_SYNC, true)

    fun setMediaSyncEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_MEDIA_SYNC, enabled).apply()
    }

    fun isTraveledDistanceEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getBoolean(KEY_TRAVELED_DIST, false)

    fun setTraveledDistanceEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_TRAVELED_DIST, enabled).apply()
    }
}

object TelemetryState {
    @Volatile var navActive: Boolean = false
    @Volatile var navInstruction: String = "No active Google Maps route"
    @Volatile var navSubText: String = "Start a route in Google Maps and lock screen or switch apps"
    @Volatile var navIconId: Int = 0
    @Volatile var navDistanceMeters: Int = 0
    @Volatile var navEtaMinutes: Int = 0
    @Volatile var navEtaMeters: Int = 0
    @Volatile var navTraveledMeters: Int = 0
    @Volatile var navRoundaboutExit: Int = 0

    @Volatile var currentSongTitle: String = "No media playing"
    @Volatile var currentSongArtist: String = ""
    @Volatile var isMusicPlaying: Boolean = false
    @Volatile var elapsedSec: Double = 0.0
    @Volatile var durationSec: Double = 0.0

    @Volatile var clusterBannerText: String = "--"
    @Volatile var clusterBannerMode: String = "IDLE"
    @Volatile var lastScooterRx: String = "waiting for input..."

    fun iconDescription(i: Int): String = when (i) {
        0, 1 -> "Init / Blank"
        2 -> "Destination Reached"
        3 -> "Rerouting"
        9 -> "Straight Ahead"
        10 -> "Turn Left"
        11 -> "Turn Right"
        12 -> "Roundabout Straight"
        13 -> "Roundabout Left"
        14 -> "Roundabout Right"
        15 -> "U-Turn Left"
        16 -> "U-Turn Right (India)"
        17 -> "Slight Left"
        18 -> "Slight Right"
        19 -> "Sharp Left"
        20 -> "Sharp Right"
        21 -> "Fork Left"
        22 -> "Fork Right"
        23 -> "Ramp / Exit Left"
        24 -> "Ramp / Exit Right"
        25 -> "Merge"
        else -> "Unmapped ($i)"
    }
}