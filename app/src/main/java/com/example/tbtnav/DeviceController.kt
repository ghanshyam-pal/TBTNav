package com.example.tbtnav

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.Build
import android.telecom.TelecomManager
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat

/**
 * Executes media playback, volume, and call answer/hangup actions triggered from UI or Rizta handlebar buttons.
 */
object DeviceController {
    private const val TAG = "TBTDeviceCtrl"

    fun mediaPlayPause(ctx: Context) {
        val controller = getActiveMediaController(ctx)
        if (controller != null) {
            val state = controller.playbackState?.state
            if (state == android.media.session.PlaybackState.STATE_PLAYING) {
                controller.transportControls.pause()
            } else {
                controller.transportControls.play()
            }
        } else {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        }
    }

    fun mediaNext(ctx: Context) {
        val controller = getActiveMediaController(ctx)
        if (controller != null) {
            controller.transportControls.skipToNext()
        } else {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT)
        }
    }

    fun mediaPrevious(ctx: Context) {
        val controller = getActiveMediaController(ctx)
        if (controller != null) {
            controller.transportControls.skipToPrevious()
        } else {
            dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        }
    }

    fun adjustVolume(ctx: Context, directionUp: Boolean) {
        val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val dir = if (directionUp) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
    }

    @SuppressLint("MissingPermission")
    fun answerCall(ctx: Context) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
            val telecom = ctx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            telecom?.acceptRingingCall()
            Log.i(TAG, "Accepted ringing call")
        }
    }

    @SuppressLint("MissingPermission")
    fun endOrRejectCall(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        ) {
            val telecom = ctx.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            telecom?.endCall()
            Log.i(TAG, "Ended/rejected call")
        }
    }

    private fun getActiveMediaController(ctx: Context): android.media.session.MediaController? {
        return try {
            val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val cn = ComponentName(ctx, NavMediaListenerService::class.java)
            msm.getActiveSessions(cn).firstOrNull { it.packageName != "com.google.android.apps.maps" }
        } catch (_: Exception) {
            null
        }
    }

    private fun dispatchMediaKey(ctx: Context, keyCode: Int) {
        val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }
}
