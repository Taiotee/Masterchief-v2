package com.masterchief.v2.phone

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class NotificationItem(
    val key: String,
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val time: Long,
    val removed: Boolean = false,
    val canReply: Boolean = false,
)

/** Recent notifications captured by the notification listener (kept on the phone only). */
object NotificationStore {
    private const val MAX = 300
    private const val FILE = "notifications.json"

    private val _items = MutableStateFlow<List<NotificationItem>>(emptyList())
    val items: StateFlow<List<NotificationItem>> = _items.asStateFlow()
    @Volatile private var loaded = false
    @Volatile private var lastSave = 0L

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val f = File(context.filesDir, FILE)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            _items.value = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                NotificationItem(o.getString("k"), o.getString("p"), o.getString("a"), o.optString("t"), o.optString("x"), o.getLong("w"), o.optBoolean("r"))
            }
        }
    }

    fun posted(context: Context, item: NotificationItem) {
        load(context)
        _items.update { list ->
            // same key = updated notification: replace it
            (listOf(item) + list.filterNot { it.key == item.key }).take(MAX)
        }
        save(context)
    }

    fun removed(context: Context, key: String) {
        _items.update { list -> list.map { if (it.key == key) it.copy(removed = true) else it } }
        save(context)
    }

    fun clear(context: Context) {
        _items.value = emptyList()
        File(context.filesDir, FILE).delete()
    }

    private fun save(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastSave < 3000) return
        lastSave = now
        runCatching {
            val arr = JSONArray()
            _items.value.forEach {
                arr.put(JSONObject().put("k", it.key).put("p", it.pkg).put("a", it.app).put("t", it.title).put("x", it.text).put("w", it.time).put("r", it.removed))
            }
            File(context.filesDir, FILE).writeText(arr.toString())
        }
    }
}
