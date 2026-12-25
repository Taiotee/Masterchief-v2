package com.masterchief.v2.local

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The user's own words for simple actions, remembered after they worked ([LearnRules]). Kept only on this phone. */
internal object Learned {
    data class Entry(val phrase: String, val tool: String, val args: Map<String, String>, val times: Int, val at: Long) {
        val what: String get() = when (tool) {
            "open_app" -> "opens ${args["name"]}"
            "run_routine" -> "starts ${args["name"]} mode"
            "set_brightness" -> "sets brightness to ${args["level"]}"
            "do_not_disturb" -> "turns Do Not Disturb ${if (args["on"] == "true") "on" else "off"}"
            else -> tool
        }
    }

    private const val MOST = 200
    private const val WRONG_WITHIN = 2 * 60_000L
    private fun prefs(c: Context) = c.getSharedPreferences("learned_commands", 0)
    private var loaded = false
    private val _all = MutableStateFlow<List<Entry>>(emptyList())

    /** The phrase used or learned last, for "that's wrong". */
    @Volatile private var last: Pair<String, Long>? = null

    @Synchronized
    fun all(c: Context): StateFlow<List<Entry>> {
        if (!loaded) {
            loaded = true
            _all.value = runCatching {
                val a = JSONArray(prefs(c).getString("list", "[]"))
                (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    val x = o.getJSONObject("args")
                    Entry(o.getString("phrase"), o.getString("tool"), x.keys().asSequence().associateWith { x.getString(it) }, o.getInt("times"), o.getLong("at"))
                }.filter { LearnRules.allowed(it.tool, it.args) }
            }.getOrDefault(emptyList())
        }
        return _all
    }

    @Synchronized
    private fun save(c: Context, l: List<Entry>) {
        _all.value = l.sortedByDescending { it.at }.take(MOST)
        val a = JSONArray()
        _all.value.forEach { e ->
            a.put(JSONObject().put("phrase", e.phrase).put("tool", e.tool).put("times", e.times).put("at", e.at)
                .put("args", JSONObject().also { o -> e.args.forEach { (k, v) -> o.put(k, v) } }))
        }
        prefs(c).edit().putString("list", a.toString()).apply()
    }

    /** The AI has just carried out what the user [said], with these [calls]. */
    @Synchronized
    fun teach(c: Context, said: String, calls: List<LearnRules.Call>) {
        val l = LearnRules.lesson(said, calls) ?: return
        val list = all(c).value
        val old = list.firstOrNull { it.phrase == l.phrase }
        val same = old != null && old.tool == l.tool && old.args == l.args
        val now = System.currentTimeMillis()
        save(c, list.filter { it.phrase != l.phrase } + Entry(l.phrase, l.tool, l.args, LearnRules.next(old?.times ?: 0, same), now))
        last = l.phrase to now
    }

    fun find(c: Context, said: String, noAi: Boolean): Entry? {
        val k = LearnRules.key(said)
        return all(c).value.firstOrNull { it.phrase == k && LearnRules.usable(it.times, noAi) }?.also { last = k to System.currentTimeMillis() }
    }

    /** The user said the last one was wrong. True if there was one to stop using. */
    @Synchronized
    fun wrong(c: Context): Boolean {
        val (phrase, at) = last ?: return false
        last = null
        if (System.currentTimeMillis() - at > WRONG_WITHIN) return false
        val e = all(c).value.firstOrNull { it.phrase == phrase } ?: return false
        save(c, all(c).value - e + e.copy(times = LearnRules.AFTER_WRONG))
        return true
    }

    @Synchronized
    fun forget(c: Context, phrase: String) = save(c, all(c).value.filter { it.phrase != phrase })

    @Synchronized
    fun forgetAll(c: Context) = save(c, emptyList())
}
