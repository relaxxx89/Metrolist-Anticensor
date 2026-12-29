/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.desktop.ui.screens.settings

import com.metrolist.desktop.state.playback.PlayerState
import com.metrolist.desktop.storage.LocalUncensor
import com.metrolist.shared.playback.ffmpeg.AudioPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Opt-in preview for one local candidate file.
 *
 * Uses a dedicated [AudioPlayer] instance, never the queue's player, so previewing cannot
 * change the queue or playback state. Only validated local audio files are accepted, and
 * only while the main player is paused: starting main playback stops the preview
 * (the settings UI reacts to that state, and [play] re-checks it before starting).
 * Call [play]/[stop] from a background dispatcher; [stop] releases the output asynchronously.
 */
internal object LocalUncensorPreviewPlayer {
    private const val PREVIEW_VOLUME = 0.25f

    private val lock = Any()
    private var player: AudioPlayer? = null
    private var currentFile: File? = null

    // Incremented whenever ownership changes, so a preparation started for an earlier
    // click can never start playback, or clear state, after a later click or disposal.
    private var generation = 0L

    // Actual file identity, not the file name: same-name tracks in different folders
    // must stay distinct. The value is compared only; it is never displayed as text.
    private val _previewingFile = MutableStateFlow<File?>(null)
    val previewingFile = _previewingFile.asStateFlow()
    private val _failed = MutableStateFlow(false)
    val failed = _failed.asStateFlow()

    fun isPreviewing(file: File): Boolean = synchronized(lock) { currentFile == file.absoluteFile }

    /** Starts [file], replacing any current preview. Returns false when the file cannot play. */
    fun play(file: File): Boolean {
        val candidate = file.absoluteFile
        if (!LocalUncensor.isAudio(candidate)) return false
        if (PlayerState.isPlaying) return false

        lateinit var created: AudioPlayer
        created =
            AudioPlayer(
                onPlaybackCompleted = { finished -> finishIfCurrent(finished, failed = false) },
                onPlaybackFailed = { failedPlayer, _ -> finishIfCurrent(failedPlayer, failed = true) },
            )
        created.setVolume(PREVIEW_VOLUME)

        val myGeneration: Long
        val previous: AudioPlayer?
        synchronized(lock) {
            previous = player
            myGeneration = ++generation
            player = created
            currentFile = candidate
            _failed.value = false
            _previewingFile.value = candidate
        }
        previous?.closeAsync()

        val prepared =
            try {
                created.prepareFile(candidate.absolutePath)
            } catch (_: Exception) {
                false
            }

        // Re-check ownership after the blocking preparation: a rapid second click, a stop,
        // disposal, or main playback starting must not let this stale request play.
        val stillCurrent =
            synchronized(lock) {
                player === created && generation == myGeneration && !PlayerState.isPlaying
            }
        if (!prepared || !stillCurrent) {
            synchronized(lock) {
                if (player === created) {
                    generation++
                    player = null
                    currentFile = null
                    _previewingFile.value = null
                }
                if (!prepared) _failed.value = true
            }
            created.closeAsync()
            return false
        }

        created.setVolume(PREVIEW_VOLUME)
        created.play()
        if (PlayerState.isPlaying) {
            stopIfCurrent(created)
            return false
        }
        return true
    }

    fun stop() {
        val previous: AudioPlayer?
        synchronized(lock) {
            generation++
            previous = player
            player = null
            currentFile = null
            _previewingFile.value = null
        }
        previous?.closeAsync()
    }

    private fun stopIfCurrent(candidate: AudioPlayer) {
        val shouldClose =
            synchronized(lock) {
                if (player !== candidate) {
                    false
                } else {
                    generation++
                    player = null
                    currentFile = null
                    _previewingFile.value = null
                    true
                }
            }
        if (shouldClose) candidate.closeAsync()
    }

    private fun finishIfCurrent(
        finished: AudioPlayer,
        failed: Boolean,
    ) {
        val shouldClose =
            synchronized(lock) {
                if (player !== finished) {
                    false
                } else {
                    generation++
                    player = null
                    currentFile = null
                    _previewingFile.value = null
                    if (failed) _failed.value = true
                    true
                }
            }
        // Completed and failed players own a decoder/renderer; always release them.
        if (shouldClose) finished.closeAsync()
    }
}
