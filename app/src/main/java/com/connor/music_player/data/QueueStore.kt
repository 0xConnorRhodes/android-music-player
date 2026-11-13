package com.connor.music_player.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The playback queue, persisted as JSON: the track relPaths in order,
 * the index of the current track, and the context the queue came from.
 * Persisting on every change means a process restart restores the exact
 * queue (local-first; nothing here depends on the network).
 */
class QueueStore(context: Context) {
    private val file = File(context.filesDir, "queue.json")

    data class State(
        val items: List<String> = emptyList(),
        val currentIndex: Int = -1,
        val context: QueueContext? = null
    )

    private val _state = MutableStateFlow(load())
    val state: StateFlow<State> = _state

    val items: List<String> get() = _state.value.items
    val currentIndex: Int get() = _state.value.currentIndex
    val context: QueueContext? get() = _state.value.context
    fun currentId(): String? = _state.value.items.getOrNull(_state.value.currentIndex)

    /** Replace the queue wholesale (a context tap). */
    fun setQueue(ids: List<String>, startIndex: Int, context: QueueContext) {
        update(State(ids, startIndex.coerceIn(-1, ids.size - 1), context))
    }

    fun setCurrentIndex(index: Int) {
        if (index == _state.value.currentIndex) return
        update(_state.value.copy(currentIndex = index))
    }

    /** Insert right after the current track; returns the insert index. */
    fun playNext(id: String): Int {
        val s = _state.value
        val at = (s.currentIndex + 1).coerceIn(0, s.items.size)
        update(s.copy(items = s.items.toMutableList().apply { add(at, id) }))
        return at
    }

    fun playLast(id: String) {
        val s = _state.value
        update(s.copy(items = s.items + id))
    }

    fun removeAt(index: Int) {
        val s = _state.value
        if (index !in s.items.indices) return
        val items = s.items.toMutableList().apply { removeAt(index) }
        val current = when {
            items.isEmpty() -> -1
            index < s.currentIndex -> s.currentIndex - 1
            index == s.currentIndex -> s.currentIndex.coerceAtMost(items.size - 1)
            else -> s.currentIndex
        }
        update(s.copy(items = items, currentIndex = current))
    }

    fun move(from: Int, to: Int) {
        val s = _state.value
        if (from !in s.items.indices || to !in s.items.indices || from == to) return
        val items = s.items.toMutableList()
        val id = items.removeAt(from)
        items.add(to, id)
        val current = when (s.currentIndex) {
            from -> to
            in (from + 1)..to -> s.currentIndex - 1
            in to until from -> s.currentIndex + 1
            else -> s.currentIndex
        }
        update(s.copy(items = items, currentIndex = current))
    }

    fun clear() = update(State())

    private fun update(state: State) {
        _state.value = state
        persist(state)
    }

    private fun load(): State {
        return try {
            if (!file.isFile) return State()
            val o = JSONObject(file.readText())
            val arr = o.optJSONArray("items") ?: JSONArray()
            State(
                items = List(arr.length()) { arr.optString(it) },
                currentIndex = o.optInt("currentIndex", -1),
                context = o.optJSONObject("context")?.let { QueueContext.fromJson(it) }
            )
        } catch (_: Exception) {
            State()
        }
    }

    private fun persist(state: State) {
        try {
            val o = JSONObject().apply {
                put("items", JSONArray(state.items))
                put("currentIndex", state.currentIndex)
                put("context", state.context?.toJson() ?: JSONObject.NULL)
            }
            file.writeText(o.toString())
        } catch (_: Exception) {
        }
    }
}
