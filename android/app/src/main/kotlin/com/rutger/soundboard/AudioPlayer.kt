package com.rutger.soundboard

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri

private const val TAG = "AudioPlayer"

/**
 * Low-latency player for the soundboard.
 *
 * Each slot keeps its own [MediaPlayer] that is prepared ahead of time (async,
 * off the main thread) via [preload]. Pressing a button then only calls
 * `seekTo(0) + start()`, which is effectively instant — no per-press
 * `setDataSource`/`prepare` I/O stall.
 */
class AudioPlayer {

    private class Slot(val player: MediaPlayer, @Volatile var ready: Boolean)

    private val slots = HashMap<Int, Slot>()
    private var current: MediaPlayer? = null

    /** App context, captured on first [preload], used to force the media volume. */
    private var appContext: Context? = null

    /**
     * Media volume that was in effect before we cranked it to max, restored
     * when the current sound ends so the phone goes back to what the user set.
     */
    private var savedMediaVolume: Int? = null

    private val mediaAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    /** Prepare (or re-prepare) the audio for [index]. Safe to call repeatedly. */
    @Synchronized
    fun preload(context: Context, index: Int, uri: Uri) {
        if (appContext == null) appContext = context.applicationContext
        releaseSlot(index)
        try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(mediaAttributes)
            val slot = Slot(mp, ready = false)
            mp.setOnPreparedListener { slot.ready = true }
            mp.setOnErrorListener { player, what, extra ->
                AppLog.e(TAG, "MediaPlayer error slot $index: $what/$extra")
                slot.ready = false
                onPlaybackFinished(player)
                true
            }
            mp.setOnCompletionListener { onPlaybackFinished(it) }
            mp.setDataSource(context, uri)
            mp.prepareAsync() // non-blocking; readiness flips in the listener
            slots[index] = slot
        } catch (e: Exception) {
            AppLog.e(TAG, "Failed to preload slot $index", e)
        }
    }

    /** Drop the preloaded audio for [index] (e.g. slot cleared). */
    @Synchronized
    fun clear(index: Int) {
        releaseSlot(index)
    }

    private fun releaseSlot(index: Int) {
        slots.remove(index)?.player?.let {
            if (it == current) {
                current = null
                SoundboardState.playingButton.value = null
                restoreMediaVolume()
            }
            it.release()
        }
    }

    @Synchronized
    fun stop() {
        current?.let { if (it.isPlaying) it.pause() }
        current = null
        SoundboardState.playingButton.value = null
        restoreMediaVolume()
    }

    /** Play slot [index] from the start. Instant when preloaded. */
    @Synchronized
    fun play(index: Int) {
        val slot = slots[index]
        if (slot == null || !slot.ready) {
            AppLog.w(TAG, "Slot $index not ready")
            return
        }
        // Force the media stream to max volume before playing, so the sound
        // comes out loud even if the phone's media volume is turned down or
        // the ringer is silenced (media is a separate stream from ring/notif).
        forceMediaVolumeMax()
        current?.let {
            if (it != slot.player && it.isPlaying) it.pause()
        }
        slot.player.seekTo(0)
        slot.player.start()
        current = slot.player
        SoundboardState.playingButton.value = index
        AppLog.d(TAG, "Playing slot $index")
    }

    /**
     * Crank STREAM_MUSIC to its maximum, remembering the previous level the
     * first time so [restoreMediaVolume] can put it back. No-op without context.
     */
    private fun forceMediaVolumeMax() {
        val ctx = appContext ?: return
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val currentVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            // Never capture our own max, so a press during a sound that is still
            // playing doesn't overwrite the user's saved level.
            if (savedMediaVolume == null && currentVol != max) {
                savedMediaVolume = currentVol
            }
            if (currentVol != max) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
            }
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to set media volume to max", e)
        }
    }

    // A player we paused to switch sounds never completes, and replaying the
    // same slot completes only once, so only the current player's end counts.
    @Synchronized
    private fun onPlaybackFinished(player: MediaPlayer) {
        if (player == current) {
            current = null
            SoundboardState.playingButton.value = null
            restoreMediaVolume()
        }
    }

    /** Put STREAM_MUSIC back to the level the user had before we raised it. */
    private fun restoreMediaVolume() {
        val ctx = appContext ?: return
        val prev = savedMediaVolume ?: return
        savedMediaVolume = null
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamVolume(AudioManager.STREAM_MUSIC, prev, 0)
        } catch (e: Exception) {
            AppLog.w(TAG, "Failed to restore media volume", e)
        }
    }

    @Synchronized
    fun release() {
        // Make sure we don't leave the phone stuck at max volume.
        restoreMediaVolume()
        slots.values.forEach { it.player.release() }
        slots.clear()
        current = null
        SoundboardState.playingButton.value = null
    }
}
