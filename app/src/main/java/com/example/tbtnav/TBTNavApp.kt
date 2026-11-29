package com.example.tbtnav

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors

object AptabaseTracker {
    private const val APP_KEY = "A-EU-6420752325"
    private const val ENDPOINT = "https://eu.aptabase.com/api/v0/event"
    private val executor = Executors.newSingleThreadExecutor()
    private val sessionId = UUID.randomUUID().toString()

    fun track(eventName: String, props: Map<String, Any>? = null) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val body = JSONObject().apply {
            put("timestamp", timestamp)
            put("sessionId", sessionId)
            put("eventName", eventName)
            put("systemProps", JSONObject().apply {
                put("isDebug", BuildConfig.DEBUG)
                put("osName", "Android")
                put("osVersion", Build.VERSION.RELEASE ?: "unknown")
                put("locale", Locale.getDefault().toLanguageTag())
                put("appVersion", BuildConfig.VERSION_NAME)
                put("appBuildNumber", BuildConfig.VERSION_CODE.toString())
                put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
            })
            if (!props.isNullOrEmpty()) {
                put("props", JSONObject(props))
            }
        }.toString()

        executor.execute {
            try {
                val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 5000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("App-Key", APP_KEY)
                }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                conn.disconnect()
                Log.d("Aptabase", "Event '$eventName' -> HTTP $code")
            } catch (e: Exception) {
                Log.w("Aptabase", "Telemetry skipped: ${e.message}")
            }
        }
    }
}

class TBTNavApp : Application(), Application.ActivityLifecycleCallbacks {

    private var startedActivities = 0
    private var foregroundStartMs = 0L

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityStarted(activity: Activity) {
        if (startedActivities == 0) {
            foregroundStartMs = SystemClock.elapsedRealtime()
            AptabaseTracker.track("app_opened")
        }
        startedActivities++
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        if (startedActivities == 0 && foregroundStartMs > 0L) {
            val durationSec = ((SystemClock.elapsedRealtime() - foregroundStartMs) / 1000L).coerceAtLeast(1L)
            AptabaseTracker.track(
                "app_session_ended",
                mapOf(
                    "duration_sec" to durationSec,
                    "duration_min" to (Math.round((durationSec / 60.0) * 10.0) / 10.0)
                )
            )
            foregroundStartMs = 0L
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}