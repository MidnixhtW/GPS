package org.privatenav.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log

/**
 * Plays bundled clips from `assets/<voiceDir>/<id>.wav`, back to back, as navigation speech. Ducks other
 * audio for the whole phrase. A new phrase replaces one that is playing; which phrase may cut off which is
 * decided by [SpeechArbiter]. Nothing is ever downloaded.
 */
class AssetClipPlayer(context: Context, private val voiceDir: String = SHIPPING_VOICE_DIR) : PhraseOutput {
    private val appContext = context.applicationContext
    private val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()
    private val known: Set<String> by lazy {
        appContext.assets.list(voiceDir)?.map { it.removeSuffix(".wav") }?.toSet() ?: emptySet()
    }

    private var current: MediaPlayer? = null
    private var queue: ArrayDeque<String> = ArrayDeque()
    private var onDone: (() -> Unit)? = null

    @Synchronized override fun play(clips: List<String>, onDone: () -> Unit) {
        stopPlayer()
        queue = ArrayDeque(clips.filter { id ->
            (id in known).also { if (!it) Log.w(TAG, "unknown clip id skipped: $id") }
        })
        if (queue.isEmpty()) {
            this.onDone = null
            onDone()
            return
        }
        this.onDone = onDone
        audio.requestAudioFocus(focus)
        playNext()
    }

    @Synchronized override fun stop() {
        queue.clear()
        onDone = null
        stopPlayer()
        audio.abandonAudioFocusRequest(focus)
    }

    @Synchronized private fun playNext() {
        val id = queue.removeFirstOrNull()
        if (id == null) {
            current?.release()
            current = null
            audio.abandonAudioFocusRequest(focus)
            val done = onDone
            onDone = null
            done?.invoke()
            return
        }
        val player = MediaPlayer()
        current?.release()
        current = player
        try {
            appContext.assets.openFd("$voiceDir/$id.wav").use { fd ->
                player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
            }
            player.setAudioAttributes(attributes)
            player.setOnCompletionListener { playNext() }
            player.setOnErrorListener { _, _, _ -> playNext(); true }
            player.prepare()
            player.start()
        } catch (e: Exception) {
            Log.w(TAG, "clip failed: $id")
            playNext()
        }
    }

    private fun stopPlayer() {
        current?.let {
            try { it.stop() } catch (_: IllegalStateException) { }
            it.release()
        }
        current = null
    }

    companion object {
        /** The voice bundled in the APK. */
        const val SHIPPING_VOICE_DIR = "voice/en-us"
        private const val TAG = "AssetClipPlayer"
    }
}
