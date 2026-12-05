package com.connor.music_player.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One-shot gate for a store's initial load: closed until the load
 * attempt has finished (successfully or not), open forever after.
 *
 * Cold-start gardening split the stores' disk loads off the startup
 * path, so a caller that needs loaded state must be able to WAIT for
 * it instead of reading the still-empty state and mistaking "not
 * loaded yet" for "empty". [awaitLoaded] polls like
 * PlayerConnection.awaitReady: true when the gate opened, false when
 * the timeout expired first. The caller decides what the timeout
 * means; the gate never conflates the two states.
 */
class LoadGate {
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded

    fun markLoaded() {
        _loaded.value = true
    }

    suspend fun awaitLoaded(timeoutMs: Long = 10_000): Boolean {
        if (_loaded.value) return true
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!_loaded.value && System.currentTimeMillis() < deadline) {
            delay(25)
        }
        return _loaded.value
    }
}
