/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.desktop.ui.screens.settings

import com.metrolist.desktop.state.playback.PlayerState
import com.metrolist.desktop.storage.LocalUncensor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Capped in-memory journal of local-file replacements actually played this session.
 *
 * Entries keep only the song title and a timestamp: never URLs, file paths or file names.
 */
internal object LocalUncensorJournal {
    private const val MAX_ENTRIES = 20

    data class Entry(
        val title: String,
        val playedAtMs: Long,
    )

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries = _entries.asStateFlow()
    private val started = AtomicBoolean(false)

    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            PlayerState.player.currentPlaybackResource
                .distinctUntilChangedBy { resource ->
                    resource?.let { it.videoId to it.profileId }
                }.collect { resource ->
                    if (resource == null || resource.profileId != LocalUncensor.PROFILE_ID) return@collect
                    val track = PlayerState.currentTrack?.takeIf { it.id == resource.videoId } ?: return@collect
                    if (resource.videoId == lastVideoId) return@collect
                    lastVideoId = resource.videoId
                    val entry = Entry(track.title, System.currentTimeMillis())
                    _entries.update { current -> (listOf(entry) + current).take(MAX_ENTRIES) }
                }
        }
    }

    @Volatile private var lastVideoId: String? = null
}
