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

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    // Background load + merge (cold-start gardening, Podcasts pattern):
    // the constructor used to read + parse queue.json on the caller's
    // thread. The disk state is adopted when it lands UNLESS a mutation
    // already landed first (early writes win), and persist() is a no-op
    // until the load lands, so a pre-load write can never serialize the
    // empty initial state over the saved queue.
    private val loadLock = Any()
    @Volatile private var loaded = false
    @Volatile private var mutated = false

    init {
        Thread {
            val disk = load()
            synchronized(loadLock) {
                if (!mutated) _state.value = disk
                loaded = true
                if (mutated) persist(_state.value)
            }
        }.apply { isDaemon = true; name = "queue-load" }.start()
    }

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

    /** Remove every occurrence of [id]; returns true when the removed
     *  set included the current track. The new current index lands on
     *  the item that followed the old current one (clamped to the last
     *  item), or -1 when nothing remains. */
    fun removeAllOccurrences(id: String): Boolean {
        val (next, removedCurrent) = stateWithout(_state.value, id)
        if (next != _state.value) update(next)
        return removedCurrent
    }

    private fun update(state: State) {
        synchronized(loadLock) {
            _state.value = state
            if (!loaded) mutated = true else persist(state)
        }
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

    companion object {
        /** Pure queue math behind [removeAllOccurrences]. */
        fun stateWithout(state: State, id: String): Pair<State, Boolean> {
            if (id !in state.items) return state to false
            val removedCurrent = state.items.getOrNull(state.currentIndex) == id
            val items = state.items.filter { it != id }
            val current = when {
                items.isEmpty() -> -1
                state.currentIndex < 0 -> -1
                removedCurrent -> {
                    // The follower of the old current item now sits at
                    // the count of kept items that preceded it.
                    val keptBefore =
                        state.items.take(state.currentIndex).count { it != id }
                    keptBefore.coerceAtMost(items.size - 1)
                }
                else -> state.currentIndex -
                    state.items.take(state.currentIndex).count { it == id }
            }
            return state.copy(items = items, currentIndex = current) to removedCurrent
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
