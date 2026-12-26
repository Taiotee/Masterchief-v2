package com.masterchief.v2.memory

import android.content.Context
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Role
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * After each exchange, the quick model picks out anything worth remembering long-term
 * (who people are, what the user likes, routines, dates…) and updates the memory.
 */
object Learner {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    private const val PREFS = "memory_prefs"
    fun enabled(context: Context) = context.getSharedPreferences(PREFS, 0).getBoolean("learn", true)
    fun setEnabled(context: Context, on: Boolean) = context.getSharedPreferences(PREFS, 0).edit().putBoolean("learn", on).apply()

    fun learn(context: Context, userText: String, reply: String) {
        if (!enabled(context) || userText.length < 8) return
        val app = context.applicationContext
        scope.launch {
            lock.withLock { runCatching { extract(app, userText, reply) } }
        }
    }

    private suspend fun extract(context: Context, userText: String, reply: String) {
        val related = MemoryStore.search(context, "$userText $reply", 15)
        val known = if (related.isEmpty()) "(none)" else related.joinToString("\n") { "#${it.id} [${it.category.name}] ${it.fact}" }
        val system = """
            You maintain the long-term memory of a personal assistant about its user.
            From the exchange below, extract ONLY durable facts about the user's life that will still matter in weeks:
            their name, home, job, family and friends (names + relationship), preferences and dislikes, routines and habits,
            important dates (birthdays, anniversaries, deadlines), goals, health or money facts they chose to share.
            Ignore one-off requests, small talk, the assistant's own statements, and anything already known unless it changed.
            Write each fact as a short standalone sentence about "the user" (e.g. "The user's sister is Ada; her birthday is 12 May.").

            Already known (id, category, fact):
            $known

            Today is ${java.time.LocalDate.now()}. Open follow-ups:
            ${FollowUps.brief(context)}
            ${FollowUps.ASK}

            Reply with JSON only:
            {"add":[{"category":"PROFILE|PERSON|PREFERENCE|ROUTINE|DATE|WORK|MONEY|HEALTH|OTHER","subject":"short subject","fact":"..."}],
             "update":[{"id":12,"fact":"corrected fact"}],
             "delete":[ids that are now wrong],
             "later":[{"what":"...","why":"...","deadline":"YYYY-MM-DD or empty","days":0}], "closed":[follow-up ids]}
            Use empty lists when there is nothing to remember (that's the usual case).
        """.trimIndent()
        val out = SpartanApp.instance.router.chat(
            Role.QUICK, system,
            listOf(ChatMessage(true, "USER SAID:\n$userText\n\nASSISTANT REPLIED:\n${reply.take(1500)}"))
        ).text
        val json = out.substring(out.indexOf('{').takeIf { it >= 0 } ?: return, (out.lastIndexOf('}') + 1).takeIf { it > 0 } ?: return)
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        if (FollowUps.on(context)) FollowUps.take(context, o)
        o.optJSONArray("add")?.let { a ->
            for (i in 0 until minOf(a.length(), 6)) {
                val m = a.optJSONObject(i) ?: continue
                MemoryStore.add(context, MemoryStore.Category.of(m.optString("category")), m.optString("subject"), m.optString("fact"), "learned")
            }
        }
        o.optJSONArray("update")?.let { a ->
            for (i in 0 until a.length()) {
                val m = a.optJSONObject(i) ?: continue
                val id = m.optLong("id", -1)
                if (id > 0 && related.any { it.id == id } && m.optString("fact").isNotBlank()) MemoryStore.update(context, id, m.optString("fact"))
            }
        }
        o.optJSONArray("delete")?.let { a ->
            for (i in 0 until a.length()) {
                val id = a.optLong(i, -1)
                if (related.any { it.id == id }) MemoryStore.delete(context, id)
            }
        }
    }
}
