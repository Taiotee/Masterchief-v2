package com.masterchief.v2.selfbuild

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.ChatMessage
import com.masterchief.v2.ai.Http
import com.masterchief.v2.ai.Role
import com.masterchief.v2.data.SecureStore
import com.masterchief.v2.extras.Medals
import com.masterchief.v2.finance.MoneyWatch
import com.masterchief.v2.sound.Sfx
import com.masterchief.v2.update.Repo
import com.masterchief.v2.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Self-build: Cortana writes a change to her own code, GitHub builds it on a side branch, and NOTHING
 * reaches the phone until the user reviews the summary and approves (with fingerprint). Approving merges
 * the branch into main; the normal build then publishes a release that the updater offers to install.
 *
 * The protected core can never be changed this way: the wallet, security, the self-build and update
 * code, the build files, signing and the manifest. That is checked here AND again by GitHub before building.
 */
object SelfBuild {
    private const val PREFS = "selfbuild"
    private const val MAX_FIX = 3

    val PROTECTED = listOf(
        "app/src/main/java/com/masterchief/v2/finance/SolWallet.kt", "app/src/main/java/com/masterchief/v2/security/",
        "app/src/main/java/com/masterchief/v2/selfbuild/", "app/src/main/java/com/masterchief/v2/update/",
        "app/src/main/java/com/masterchief/v2/data/SecureStore.kt", "app/src/main/java/com/masterchief/v2/skills/", "app/src/main/java/com/masterchief/v2/screen/ScreenTools.kt", "app/src/main/java/com/masterchief/v2/messages/", "app/src/main/java/com/masterchief/v2/actions/", "app/src/main/java/com/masterchief/v2/local/", "app/src/main/java/com/masterchief/v2/screen/SendFlow.kt", "app/src/main/java/com/masterchief/v2/conversation/", ".github/", "app/build.gradle", "build.gradle",
        "settings.gradle", "gradle/", "gradlew", "signing/", "app/src/main/AndroidManifest.xml", "brain/",
    )

    fun isProtected(path: String) = PROTECTED.any { path == it || path.startsWith(it) } || !path.startsWith("app/src/main/") || ".." in path

    data class State(
        val phase: String = "idle",         // idle, working, building, fixing, ready, failed, merged, rejected
        val request: String = "", val summary: String = "", val diff: String = "",
        val branch: String = "", val sha: String = "", val attempts: Int = 0, val log: List<String> = emptyList(),
        val updated: Long = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ------------------------------------------------------------------ token

    fun hasToken(c: Context) = c.getSharedPreferences(PREFS, 0).getString("token", "").orEmpty().isNotEmpty()
    fun setToken(c: Context, token: String) =
        c.getSharedPreferences(PREFS, 0).edit().putString("token", if (token.isBlank()) "" else SecureStore().encrypt(token.trim())).apply()
    /** Also used by the updater, so updates keep working when the repo is private. */
    internal fun token(c: Context) = SecureStore().decrypt(c.getSharedPreferences(PREFS, 0).getString("token", "").orEmpty())

    // ------------------------------------------------------------------ state

    private fun stateFile(c: Context) = File(c.filesDir, "selfbuild/state.json")
    private fun filesFile(c: Context) = File(c.filesDir, "selfbuild/files.json")

    fun load(c: Context): State {
        if (_state.value.updated == 0L) runCatching {
            val o = JSONObject(stateFile(c).readText())
            _state.value = State(
                o.optString("phase", "idle"), o.optString("request"), o.optString("summary"), o.optString("diff"),
                o.optString("branch"), o.optString("sha"), o.optInt("attempts"),
                o.optJSONArray("log")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(), o.optLong("updated", 1),
            )
        }
        return _state.value
    }

    private fun set(c: Context, f: (State) -> State) {
        val s = f(load(c)).copy(updated = System.currentTimeMillis())
        _state.value = s
        stateFile(c).parentFile?.mkdirs()
        stateFile(c).writeText(
            JSONObject().put("phase", s.phase).put("request", s.request).put("summary", s.summary).put("diff", s.diff)
                .put("branch", s.branch).put("sha", s.sha).put("attempts", s.attempts).put("log", JSONArray(s.log.takeLast(30)))
                .put("updated", s.updated).toString()
        )
    }

    private fun log(c: Context, line: String) = set(c) { it.copy(log = it.log + line) }

    private fun saveFiles(c: Context, m: Map<String, String>) {
        filesFile(c).parentFile?.mkdirs(); filesFile(c).writeText(JSONObject(m as Map<*, *>).toString())
    }
    private fun loadFiles(c: Context): MutableMap<String, String> = runCatching {
        val o = JSONObject(filesFile(c).readText()); o.keys().asSequence().associateWith { o.getString(it) }.toMutableMap()
    }.getOrDefault(mutableMapOf())

    // ------------------------------------------------------------------ GitHub

    private val JSON = "application/json; charset=utf-8".toMediaType()

    private suspend fun gh(c: Context, method: String, path: String, body: JSONObject? = null, raw: Boolean = false): String = withContext(Dispatchers.IO) {
        val t = token(c).ifEmpty { throw IllegalStateException("No GitHub token — add one in Systems → Updates & developer.") }
        val req = Request.Builder().url(if (path.startsWith("http")) path else "${Repo.API}/$path")
            .header("Authorization", "Bearer $t")
            .header("Accept", if (raw) "application/vnd.github.raw" else "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .method(method, body?.toString()?.toRequestBody(JSON) ?: if (method == "GET" || method == "DELETE") null else "{}".toRequestBody(JSON))
            .build()
        Http.client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("GitHub $method $path → ${r.code}: " + runCatching { JSONObject(text).optString("message") }.getOrDefault(text.take(200)))
            text
        }
    }

    private suspend fun fileAt(c: Context, path: String, ref: String) =
        gh(c, "GET", "contents/" + path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") } + "?ref=" + URLEncoder.encode(ref, "UTF-8"), raw = true)

    private suspend fun ask(system: String, prompt: String): String =
        SpartanApp.instance.router.chat(Role.CORTANA, system, listOf(ChatMessage(true, prompt))).text

    private fun jsonIn(t: String): String {
        val start = t.indexOfFirst { it == '{' || it == '[' }
        val end = t.indexOfLast { it == '}' || it == ']' }
        return if (start >= 0 && end > start) t.substring(start, end + 1) else t
    }

    private fun occurrences(text: String, search: String): Int {
        if (search.isEmpty()) return 0
        var n = 0; var i = text.indexOf(search)
        while (i >= 0) { n++; i = text.indexOf(search, i + 1) }
        return n
    }

    // ------------------------------------------------------------------ propose

    fun propose(c: Context, request: String): String {
        if (!hasToken(c)) return "NO ACCESS: self-build needs a GitHub token. Ask the user to add one in Systems → Updates & developer (it's explained there)."
        val s = load(c)
        if (s.phase in setOf("working", "building", "fixing")) return "A change is already in progress (${s.phase}): “${s.request}”. Wait for it, or reject it in Systems → Updates & developer."
        if (s.phase == "ready") return "A built change is waiting for the user's review: “${s.summary}”. They need to approve or reject it first."
        set(c) { State(phase = "working", request = request.trim(), log = listOf("Request: ${request.trim()}")) }
        scope.launch {
            if (!lock.tryLock()) return@launch
            try { build(c, request.trim()) } catch (e: Exception) {
                log(c, "⚠ ${e.message}")
                set(c) { it.copy(phase = "failed") }
                notify(c, "Self-build stopped", e.message ?: "Something went wrong.", Sfx.ERROR)
            } finally { lock.unlock() }
        }
        return "Started. I'm writing the change and GitHub will build it on a side branch — this takes about 5–15 minutes. " +
            "Nothing changes on the phone until the user reviews and approves it in Systems → Updates & developer. I'll send a notification when it's ready."
    }

    private val SYSTEM = """You are the engineer of Spartan OS, an Android app (Kotlin, Jetpack Compose, Material 3, minSdk 30, compileSdk 34,
package com.masterchief.v2). You change its code to fulfil the user's request. Rules: make the smallest correct change; match the
surrounding style; never add dependencies; never touch these protected paths: ${PROTECTED.joinToString()}; never weaken privacy,
security or approval prompts; never add network calls that send the user's personal data anywhere. Code must compile first time:
check imports, names and types against the files you were given."""

    private suspend fun build(c: Context, request: String) {
        log(c, "Reading the code map…")
        val tree = JSONObject(gh(c, "GET", "git/trees/main?recursive=1")).getJSONArray("tree")
        val paths = (0 until tree.length()).map { tree.getJSONObject(it) }
            .filter { it.optString("type") == "blob" && it.optLong("size") < 120_000 }
            .map { it.getString("path") }
            .filter { it.startsWith("app/src/main/") && (it.endsWith(".kt") || it.endsWith(".xml")) }

        val pick = ask(SYSTEM,
            "User request: $request\n\nFiles in the app:\n${paths.joinToString("\n")}\n\n" +
                "Which files (at most 8) must you read to make this change? Include files whose functions you'd call. " +
                "Answer ONLY a JSON array of paths.")
        val chosen = runCatching { JSONArray(jsonIn(pick)).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
            .filter { it in paths }.take(8)
        if (chosen.isEmpty()) throw IllegalStateException("Couldn't work out which files to change.")
        log(c, "Reading ${chosen.size} files: ${chosen.joinToString { it.substringAfterLast('/') }}")

        val files = linkedMapOf<String, String>()
        var budget = 140_000
        for (p in chosen) {
            val text = fileAt(c, p, "main")
            if (text.length > budget) continue
            budget -= text.length
            files[p] = text
        }

        log(c, "Writing the change…")
        val result = edit(c, request, files, null)
        val summary = result.first
        val changed = result.second
        if (changed.isEmpty()) throw IllegalStateException("No change was produced.")
        log(c, "Committing to a side branch…")

        val mainSha = JSONObject(gh(c, "GET", "git/ref/heads/main")).getJSONObject("object").getString("sha")
        val branch = "selfbuild/" + System.currentTimeMillis() / 1000
        val sha = commit(c, mainSha, changed, "Self-build: $summary\n\nRequested on the phone: $request")
        gh(c, "POST", "git/refs", JSONObject().put("ref", "refs/heads/$branch").put("sha", sha))
        val all = files.toMutableMap().apply { putAll(changed) }
        saveFiles(c, all)
        set(c) { it.copy(phase = "building", summary = summary, branch = branch, sha = sha, diff = diffText(files, changed)) }
        log(c, "Building on GitHub ($branch)…")
        poll(c, 4)
    }

    /** Asks the model for edits, applies them, and returns (summary, changed files). */
    private suspend fun edit(c: Context, request: String, files: Map<String, String>, errors: String?): Pair<String, Map<String, String>> {
        val prompt = buildString {
            if (errors == null) append("User request: $request\n\n") else append("Your change for “$request” FAILED TO COMPILE. Fix it.\n\nBuild errors:\n$errors\n\n")
            append("Files:\n")
            files.forEach { (p, t) -> append("\n===== $p =====\n$t\n") }
            append("""

Answer ONLY with JSON:
{"summary": "one short sentence in plain words for the user",
 "edits": [{"path": "...", "search": "exact text copied from the file, unique, a few lines", "replace": "new text"}],
 "new_files": [{"path": "app/src/main/java/com/masterchief/v2/...", "content": "..."}]}
Each search text must appear EXACTLY ONCE in its file. Keep edits minimal.""")
        }
        var lastProblem = ""
        repeat(2) { round ->
            val reply = ask(SYSTEM, if (round == 0) prompt else "$prompt\n\nYour last answer couldn't be applied: $lastProblem. Try again.")
            val o = runCatching { JSONObject(jsonIn(reply)) }.getOrNull()
            if (o == null) { lastProblem = "it wasn't valid JSON"; return@repeat }
            val out = mutableMapOf<String, String>()
            val problems = mutableListOf<String>()
            val edits = o.optJSONArray("edits") ?: JSONArray()
            for (i in 0 until edits.length()) {
                val e = edits.getJSONObject(i)
                val path = e.optString("path")
                if (isProtected(path)) { problems += "$path is protected"; continue }
                val current = out[path] ?: files[path] ?: run { problems += "$path wasn't provided"; null } ?: continue
                val search = e.optString("search")
                val n = occurrences(current, search)
                if (n != 1) { problems += "search text in $path found $n times"; continue }
                out[path] = current.replaceFirst(search, e.optString("replace"))
            }
            val nf = o.optJSONArray("new_files") ?: JSONArray()
            for (i in 0 until nf.length()) {
                val f = nf.getJSONObject(i)
                val path = f.optString("path")
                if (isProtected(path) || files.containsKey(path)) { problems += "can't create $path"; continue }
                out[path] = f.optString("content")
            }
            if (problems.isEmpty() && out.isNotEmpty()) return o.optString("summary", request).take(200) to out
            lastProblem = problems.joinToString("; ").ifEmpty { "no edits" }
            log(c, "Retrying: $lastProblem")
        }
        throw IllegalStateException("Couldn't apply the change: $lastProblem")
    }

    private suspend fun commit(c: Context, parent: String, changed: Map<String, String>, message: String): String {
        val baseTree = JSONObject(gh(c, "GET", "git/commits/$parent")).getJSONObject("tree").getString("sha")
        val entries = JSONArray()
        changed.forEach { (p, t) -> entries.put(JSONObject().put("path", p).put("mode", "100644").put("type", "blob").put("content", t)) }
        val tree = JSONObject(gh(c, "POST", "git/trees", JSONObject().put("base_tree", baseTree).put("tree", entries))).getString("sha")
        return JSONObject(gh(c, "POST", "git/commits", JSONObject().put("message", message).put("tree", tree).put("parents", JSONArray().put(parent)))).getString("sha")
    }

    private fun diffText(before: Map<String, String>, after: Map<String, String>): String = buildString {
        after.forEach { (p, new) ->
            val old = before[p]
            append("▸ ").append(p.removePrefix("app/src/main/java/com/masterchief/v2/")).append(if (old == null) "  (new file)" else "").append('\n')
            if (old == null) { new.lines().take(40).forEach { append("+ ").append(it).append('\n') }; return@forEach }
            val a = old.lines(); val b = new.lines()
            var s = 0; while (s < a.size && s < b.size && a[s] == b[s]) s++
            var e = 0; while (e < a.size - s && e < b.size - s && a[a.size - 1 - e] == b[b.size - 1 - e]) e++
            a.subList(s, a.size - e).take(40).forEach { append("- ").append(it).append('\n') }
            b.subList(s, b.size - e).take(60).forEach { append("+ ").append(it).append('\n') }
        }
    }.take(12_000)

    // ------------------------------------------------------------------ build watching

    fun poll(c: Context, minutes: Long, fromWorker: Boolean = false) {
        WorkManager.getInstance(c).enqueueUniqueWork(
            "selfbuild", if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<SelfBuildWorker>().setInitialDelay(minutes, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        )
    }

    /** Returns true when finished (ready / failed), false to check again later. */
    suspend fun check(c: Context): Boolean {
        val s = load(c)
        if (s.phase != "building") return true
        if (System.currentTimeMillis() - s.updated > 90 * 60_000L) {
            set(c) { it.copy(phase = "failed") }; log(c, "✗ Gave up waiting for GitHub.")
            return true
        }
        val runs = JSONObject(gh(c, "GET", "actions/runs?head_sha=${s.sha}&per_page=5")).optJSONArray("workflow_runs") ?: JSONArray()
        if (runs.length() == 0) return System.currentTimeMillis() - s.updated > 40 * 60_000L
        val run = runs.getJSONObject(0)
        if (run.optString("status") != "completed") return false
        if (run.optString("conclusion") == "success") {
            set(c) { it.copy(phase = "ready") }
            log(c, "✓ Built successfully.")
            notify(c, "⚙ Change ready for review", "${s.summary}\nOpen Systems → Updates & developer to approve or reject.", Sfx.MISSION_DONE)
            return true
        }
        // Failed: read the errors and try to fix, a few times.
        val errors = runCatching {
            val job = JSONObject(gh(c, "GET", "actions/runs/${run.getLong("id")}/jobs")).getJSONArray("jobs").getJSONObject(0).getLong("id")
            val a = JSONArray(gh(c, "GET", "check-runs/$job/annotations"))
            (0 until a.length()).map { a.getJSONObject(it).optString("message") }.filter { it.isNotBlank() }.joinToString("\n").take(6000)
        }.getOrDefault("").ifBlank { "Build failed (no error details)." }
        if (errors.contains("PROTECTED", true)) {
            set(c) { it.copy(phase = "failed") }; log(c, "✗ GitHub refused: the change touched protected code.")
            notify(c, "Self-build refused", "The change touched protected code, so it was not built.", Sfx.ERROR); return true
        }
        if (s.attempts >= MAX_FIX) {
            set(c) { it.copy(phase = "failed") }; log(c, "✗ Still failing after $MAX_FIX fixes. Errors:\n${errors.take(800)}")
            notify(c, "Self-build failed", "I couldn't get “${s.request}” to build after $MAX_FIX tries. Nothing was changed.", Sfx.ERROR)
            runCatching { gh(c, "DELETE", "git/refs/heads/${s.branch}") }
            return true
        }
        set(c) { it.copy(phase = "fixing", attempts = it.attempts + 1) }
        try { fix(c, s, errors) } catch (e: Exception) {
            set(c) { it.copy(phase = "failed") }; log(c, "⚠ Fix failed: ${e.message}")
            notify(c, "Self-build failed", "I couldn't fix the build for “${s.request}”. Nothing was changed.", Sfx.ERROR)
            return true
        }
        return false
    }

    private suspend fun fix(c: Context, s: State, errors: String) {
        log(c, "Build failed — fixing (try ${s.attempts + 1} of $MAX_FIX)…")
        val files = loadFiles(c)
        Regex("app/src/main/[\\w/.-]+\\.(kt|xml)").findAll(errors).map { it.value }.distinct()
            .filter { it !in files && !isProtected(it) }.take(3)
            .forEach { p -> runCatching { files[p] = fileAt(c, p, s.branch) } }
        val (_, changed) = edit(c, s.request, files, errors)
        val sha = commit(c, s.sha, changed, "Self-build fix ${s.attempts + 1}")
        gh(c, "PATCH", "git/refs/heads/${s.branch}", JSONObject().put("sha", sha))
        val before = loadFiles(c)
        saveFiles(c, files.apply { putAll(changed) })
        set(c) { it.copy(phase = "building", sha = sha, diff = (it.diff + "\n── fix ${s.attempts + 1} ──\n" + diffText(before, changed)).take(16_000)) }
        log(c, "Rebuilding…")
    }

    // ------------------------------------------------------------------ decisions (user only, from the UI)

    /** Called only from the UI, after the fingerprint check. */
    suspend fun approve(c: Context): String {
        val s = load(c)
        if (s.phase != "ready") return "Nothing is waiting for approval."
        return runCatching {
            gh(c, "POST", "merges", JSONObject().put("base", "main").put("head", s.branch).put("commit_message", "Self-build: ${s.summary}\n\nApproved on the phone. Request: ${s.request}"))
            runCatching { gh(c, "DELETE", "git/refs/heads/${s.branch}") }
            set(c) { it.copy(phase = "merged") }
            log(c, "✓ Approved and merged. The release build takes about 8 minutes; then the update is offered.")
            Updater.checkIn(c, 9)
            Medals.award(c, "architect")
            "Approved. GitHub is building the release now; in about 9 minutes you'll be offered the update to install."
        }.getOrElse { e -> log(c, "⚠ Merge failed: ${e.message}"); "Couldn't merge: ${e.message}" }
    }

    suspend fun reject(c: Context): String {
        val s = load(c)
        runCatching { if (s.branch.isNotBlank()) gh(c, "DELETE", "git/refs/heads/${s.branch}") }
        WorkManager.getInstance(c).cancelUniqueWork("selfbuild")
        set(c) { it.copy(phase = "rejected") }
        log(c, "Rejected — the side branch was deleted. Nothing changed.")
        return "Rejected. Nothing was changed."
    }

    fun statusText(c: Context): String {
        val s = load(c)
        if (s.phase == "idle") return "No self-build changes yet." + if (!hasToken(c)) " (A GitHub token is needed — Systems → Updates & developer.)" else ""
        return "SELF-BUILD: ${s.phase.uppercase()}\nRequest: ${s.request}\n" + (if (s.summary.isNotBlank()) "Change: ${s.summary}\n" else "") +
            "Log:\n" + s.log.takeLast(8).joinToString("\n") +
            (if (s.phase == "ready") "\n\nWaiting for the user to approve or reject it in Systems → Updates & developer (you can't approve it)." else "")
    }

    private fun notify(c: Context, title: String, text: String, sfx: Sfx) =
        MoneyWatch.notify(c, title, text, 61000, sfx, channel = "selfbuild", channelName = "Self-build")
}

class SelfBuildWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val done = runCatching { SelfBuild.check(applicationContext) }.getOrElse { false }
        if (!done) SelfBuild.poll(applicationContext, 2, fromWorker = true)
        return Result.success()
    }
}
