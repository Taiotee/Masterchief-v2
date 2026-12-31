package com.masterchief.v2.storage

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.BatteryManager
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.actions.Approvals
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.phone.Capability
import com.masterchief.v2.phone.PhoneData.size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Looks after the memory card: how full it is, whether it really holds what it claims, moving files to it and back, and a backup on it.
 * An original is only removed once its copy has been read back and is identical, and only if the whole card has passed the test: what is
 * read back straight away can come from the phone's memory, so on a fake card it proves nothing. Anything it moves was agreed to first. One job at a time, which can be stopped at any point without losing anything.
 */
internal object MemoryCard {
    class Card(val id: String, val dir: File) {
        val stat = StatFs(dir.path)
        val total get() = stat.totalBytes
        val free get() = stat.availableBytes
        val used get() = total - free
    }

    data class Work(val running: Boolean = false, val title: String = "", val line: String = "", val part: Float = 0f, val last: String = "")
    private val _work = MutableStateFlow(Work())
    val work: StateFlow<Work> = _work

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile var stopping = false
        private set
    /** The user pressed Stop, not the battery. */
    @Volatile var byUser = false
        private set
    @Volatile private var auto = false
    private const val GB = 1L shl 30
    private const val DAY = 86_400_000L

    private fun p(c: Context) = c.getSharedPreferences("memory_card", 0)
    private val phone get() = Environment.getExternalStorageDirectory()

    /** The card in the phone, or null. */
    fun card(c: Context): Card? = runCatching {
        c.getSystemService(StorageManager::class.java).storageVolumes.firstOrNull { it.isRemovable && it.state == Environment.MEDIA_MOUNTED && it.directory != null }
            ?.let { Card(it.uuid ?: it.directory!!.name, it.directory!!) }
    }.getOrNull()

    /** How full the card was when it still kept everything. */
    fun tested(c: Context, k: Card): Long = p(c).getLong("tested_${k.id}", 0)
    fun bad(c: Context, k: Card): String? = p(c).getString("bad_${k.id}", null)
    fun markBad(c: Context, k: Card, why: String) = p(c).edit().putString("bad_${k.id}", why).putLong("tested_${k.id}", 0).apply()
    /** The user tested it another way. */
    fun trust(c: Context): String { val k = card(c) ?: return NONE; p(c).edit().putLong("tested_${k.id}", Long.MAX_VALUE).remove("bad_${k.id}").apply(); drop(c); return "Noted: the card has passed your own test." }

    const val NONE = "There's no memory card in the phone, or the phone hasn't finished reading it."

    fun line(c: Context): String? = card(c)?.let { "${size(it.free)} free of ${size(it.total)}" }
    fun testLine(c: Context, k: Card): String = bad(c, k)?.let { "FAILED: $it" } ?: trialOf(c, k)?.let { "Full test paused at ${it.percent}%" } ?: tested(c, k).let {
        when { it == Long.MAX_VALUE -> "Passed (you tested it)"; it <= 0 -> "Not tested"; CardRules.proven(it, k.total) -> "Passed, the whole card"; else -> "Quick check passed (${size(it)})" }
    }

    /** For the AI and the storage report. */
    suspend fun status(c: Context): String = withContext(Dispatchers.IO) {
        val k = card(c) ?: return@withContext NONE
        tidy(c)
        val sb = StringBuilder("MEMORY CARD: ${line(c)}. Test: ${testLine(c, k)}.")
        if (paused(c, k)) sb.append(" The test fills the card for now, so nothing can be put on it until it is done.")
        sb.append(if (Keeper.on(c)) "\nIt looks after itself (auto_on). ${Keeper.line(c)}" else "\nLooking after itself is OFF: the user can switch it on (auto_on), then it backs up, tests and makes room at night by itself.")
        if (tested(c, k) <= 0 && bad(c, k) == null) sb.append(" Before anything is moved to it, the whole card has to pass its test, because fake cards lose files.")
        _work.value.let { if (it.running) sb.append("\nRUNNING NOW: ${it.title}. ${it.line}") else if (it.last.isNotBlank()) sb.append("\nLast job: ${it.last}") }
        if (Capability.FILES.granted(c)) {
            val top = k.dir.listFiles().orEmpty().filter { !it.name.startsWith(".") && it.name !in setOf("Android", "LOST.DIR") }
                .map { d -> d.name to d.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.filter { it.second > 0 }.sortedByDescending { it.second }
            sb.append(if (top.isEmpty()) "\nNothing on it yet." else "\nON IT: " + top.take(8).joinToString(", ") { "${it.first} ${size(it.second)}" })
            val movable = files(c, CardRules.Kind.entries.toSet(), 90, null).groupBy { CardRules.kind(rel(phone, it))!! }
            if (movable.isNotEmpty()) sb.append("\nON THE PHONE, OLDER THAN 3 MONTHS, COULD MOVE: " + movable.entries.joinToString(", ") { (kind, l) -> "${l.size} ${kind.label} ${size(l.sumOf { it.length() })}" })
        }
        sb.toString()
    }

    // ---------------------------------------------------------------- moving and copying

    enum class Way(val doing: String, val done: String, val keep: Boolean) {
        MOVE("Moving to the memory card", "Moved", false), COPY("Backing up to the memory card", "Backed up", true),
        BACK("Moving back to the phone", "Moved back", false), RESTORE("Restoring the backup", "Restored", true),
    }
    /** [where]: the place of each file on the other side, if it isn't the same as here. */
    class Plan(val way: Way, val from: File, val to: File, val files: List<File>, val bytes: Long, val body: String, val where: Map<File, String> = emptyMap(),
        /** Looks into what hasn't been read yet, right before it would go on the card. */
        val known: Keeper.Known? = null)

    fun rel(root: File, f: File) = f.path.removePrefix(root.path).trimStart('/')

    fun walk(root: File, visit: (File) -> Unit) = root.walkTopDown().onEnter { d ->
        d == root || (!d.name.startsWith(".") && !(d.name == "Android" && d.parentFile == root))
    }.filter { it.isFile }.forEach(visit)

    /** The user's favourites. */
    fun stars(c: Context): Set<String> {
        val stars = HashSet<String>()
        runCatching {
            c.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns.DATA), "${MediaStore.MediaColumns.IS_FAVORITE} = 1", null, null)
                ?.use { while (it.moveToNext()) it.getString(0)?.let { s -> stars += s } }
        }
        return stars
    }

    /** What on the phone fits this, oldest first. Favourites stay: the mark would be lost. */
    private fun files(c: Context, kinds: Set<CardRules.Kind>, days: Int, folder: String?): List<File> {
        val before = System.currentTimeMillis() - days * DAY - 300_000
        val stars = stars(c)
        val out = ArrayList<Pair<File, Long>>()
        val within = folder?.trim('/', ' ')?.lowercase()?.takeIf { it.isNotEmpty() }
        walk(phone) { f ->
            val r = rel(phone, f)
            val t = f.lastModified()
            if (t < before && f.path !in stars && CardRules.kind(r)?.let { it in kinds } == true && (within == null || "/$within/" in "/${r.lowercase()}")) out += f to t
        }
        return out.sortedBy { it.second }.map { it.first }
    }

    /** Works out what would happen, or says why it can't. */
    suspend fun plan(c: Context, way: Way, kinds: Set<CardRules.Kind>, days: Int, folder: String? = null, name: String? = null): Pair<Plan?, String> = withContext(Dispatchers.IO) {
        if (!Capability.FILES.granted(c)) return@withContext null to "NO ACCESS: All files permission is off (Systems → Permissions & startup → Phone Access)."
        val k = card(c) ?: return@withContext null to NONE
        if (_work.value.running) return@withContext null to "Something is already running: ${_work.value.title}. ${_work.value.line}"
        val out = way == Way.MOVE || way == Way.COPY
        if (out && paused(c, k)) return@withContext null to "The card is in the middle of its full test, which fills it for now. It goes on at night, or tap Full test to go on now. To use the card before that, tap Clear the test (Systems → Documents, Memory card)."
        if (out) bad(c, k)?.let { return@withContext null to "I won't put anything on this card: it failed its test. $it" }
        val backup = File(k.dir, CardRules.BACKUP)
        val from = when (way) { Way.MOVE, Way.COPY -> phone; Way.BACK -> k.dir; Way.RESTORE -> backup }
        val to = when (way) { Way.MOVE -> k.dir; Way.COPY -> backup; else -> phone }
        val came = if (way == Way.BACK) Keeper.origins(c, k.id) else emptyMap()
        var all = if (out) files(c, kinds, days, folder) else ArrayList<File>().also { l ->
            val within = folder?.trim('/', ' ')?.lowercase()?.takeIf { it.isNotEmpty() }
            if (from.isDirectory) walk(from) { f -> val r = rel(from, f)
                val kind = if (way == Way.BACK) came[r]?.let { o -> CardRules.kind(o.rel) } ?: KeepRules.filed(r) else CardRules.kind(r)
                if (kind != null && kind in kinds && (name == null || f.name.contains(name, true)) && (within == null || "/$within/" in "/${r.lowercase()}")) l += f }
        }
        if (way.keep) all = all.filter { f -> !there(f, File(to, rel(from, f))) }
        val known = if (out) Keeper.Known(c) else null
        val found = all.size
        if (known != null) all = all.filter { known.private(it) != true }
        if (all.isEmpty() && found > 0) return@withContext null to "What I found looks private (letters, bank papers, IDs). Anyone who takes the card out could read it, so it stays on the phone."
        if (name != null && out) all = all.filter { it.name.contains(name, true) }
        if (all.isEmpty()) return@withContext null to (if (way == Way.COPY) "Everything of that kind is already backed up." else "I found nothing of that kind to do.")
        val room = if (out) k.free else StatFs(phone.path).availableBytes
        val n = CardRules.fit(all.map { it.length() }, room, if (out) GB else 3 * GB)
        if (n == 0) return@withContext null to "There isn't enough free space ${if (out) "on the card" else "on the phone"} for that."
        val chosen = all.take(n); val bytes = chosen.sumOf { it.length() }
        if (way == Way.MOVE && !CardRules.proven(tested(c, k), k.total)) return@withContext null to
            "Not yet. Moving takes the originals off the phone, and a fake card would lose them, so the whole card has to pass its test first. The test so far: ${testLine(c, k)}. The full test runs overnight on the charger (Systems → Documents, Memory card). A backup is fine already, because the originals stay on the phone."
        val by = chosen.groupBy { f -> rel(from, f).let { r -> came[r]?.let { CardRules.kind(it.rel) } ?: if (way == Way.BACK) KeepRules.filed(r) else CardRules.kind(r) } }.entries.joinToString(", ") { (kind, l) -> "${l.size} ${kind?.label}" }
        val body = "$by, ${size(bytes)}." + (if (out && days > 0) " Older than $days days." else "") + (if (n < all.size) " ${all.size - n} more don't fit." else "") + (if (all.size < found && name == null) " ${found - all.size} that look private stay on the phone." else "") +
            (if (way.keep) "\n\nThe originals stay where they are." else "\n\nEach original is removed only after its copy has been read back and is identical.") +
            (if (way == Way.MOVE) " They're sorted into folders: photos and videos by trip or month, documents by what they're about. They stay in your gallery while the card is in the phone. Favourites stay on the phone." else "")
        val where = when (way) {
            Way.MOVE -> Keeper.Shelves(c, k, known!!, Keeper.things()).let { s -> chosen.associateWith { s.place(it, rel(phone, it)) } }
            Way.BACK -> chosen.associateWith { f -> rel(k.dir, f).let { came[it]?.rel ?: KeepRules.home(it) } }
            else -> emptyMap()
        }
        Plan(way, from, to, chosen, bytes, body, where, known) to body
    }

    /** From the AI: it goes on an approval card, nothing happens before that. */
    suspend fun ask(c: Context, way: Way, kinds: Set<CardRules.Kind>, days: Int, folder: String?, name: String? = null): String {
        val (plan, why) = plan(c, way, kinds, days, folder, name)
        if (plan == null) return why
        Approvals.request(c, "MOVE", "${way.doing}: ${plan.files.size} files", plan.body) { start(c, plan) }
        return "WAITING FOR APPROVAL. It's on an approval card; nothing is moved until the user approves. The plan: ${plan.body}"
    }

    /** Puts back the last lot that was moved to the card. Nothing is lost by it, so it needs no approval. */
    suspend fun undo(c: Context): String = withContext(Dispatchers.IO) {
        val k = card(c) ?: return@withContext NONE
        val rows = Keeper.lastMove(c, k.id).map { File(k.dir, it.place) to it.rel }.filter { it.first.isFile }
        if (rows.isEmpty()) return@withContext "Nothing has been moved to the card that I could put back."
        val n = CardRules.fit(rows.map { it.first.length() }, StatFs(phone.path).availableBytes, GB)
        if (n < rows.size) return@withContext "There isn't enough room on the phone to put all ${rows.size} files (${size(rows.sumOf { it.first.length() })}) back. Ask for the ones you want by name."
        start(c, Plan(Way.BACK, k.dir, phone, rows.map { it.first }, rows.sumOf { it.first.length() }, "", rows.toMap()))
    }

    fun start(c: Context, plan: Plan): String {
        val app = c.applicationContext
        return begin(app, plan.way.doing) {
            var n = 0; var bytes = 0L; var failed = 0; var private = 0; val began = System.currentTimeMillis()
            val seen = ArrayList<String>()
            val k = card(app) ?: throw IOException("the memory card can't be reached")
            // a backup stays out of the gallery, or every picture would be there twice
            if (plan.way == Way.COPY) runCatching { plan.to.mkdirs(); File(plan.to, ".nomedia").createNewFile() }
            for (f in plan.files) {
                if (stopping) break
                if (!plan.to.exists() && !plan.to.mkdirs() && !plan.to.isDirectory) throw IOException("the memory card can't be reached")
                if (plan.known?.look(f) == true) { private++; continue }
                val size = f.length(); val time = f.lastModified()
                val made = try { copy(f, File(plan.to, plan.where[f] ?: rel(plan.from, f))) }
                    catch (e: IOException) { if (card(app) == null) throw IOException("the memory card was taken out"); null }
                val r = rel(plan.from, f)
                if (made == null) failed++
                else {
                    if (plan.way == Way.MOVE || plan.way == Way.COPY) Keeper.noted(app, k, r, time, made, moved = plan.way == Way.MOVE, batch = began)
                    if (plan.way != Way.COPY) seen += made.file.path
                    if (!plan.way.keep && f.delete()) { seen += f.path; if (plan.way == Way.BACK) Keeper.fetched(app, k, r, rel(phone, made.file)) }
                    n++; bytes += size
                }
                val spent = (System.currentTimeMillis() - began).coerceAtLeast(1)
                show(app, "$n of ${plan.files.size} files, ${size(bytes)} of ${size(plan.bytes)}" +
                    (if (bytes > 0 && spent > 10_000) ", ${CardRules.about(spent * (plan.bytes - bytes) / bytes)} left" else ""), bytes.toFloat() / plan.bytes.coerceAtLeast(1))
                if (seen.size >= 200) { MediaScannerConnection.scanFile(app, seen.toTypedArray(), null, null); seen.clear() }
            }
            if (seen.isNotEmpty()) MediaScannerConnection.scanFile(app, seen.toTypedArray(), null, null)
            (if (stopping) "Stopped. " else "") + "${plan.way.done} $n files, ${size(bytes)}." + (if (failed > 0) " $failed couldn't be copied safely, so they stay where they were." else "") + (if (private > 0) " $private stay on the phone: they look private, or haven't been read yet." else "") +
                " The phone has ${size(StatFs(phone.path).availableBytes)} free now, and the card ${card(app)?.let { size(it.free) } ?: "is out"}."
        }
    }

    /** Is it there already, maybe under the name it got because another file had its own? */
    private fun there(f: File, to: File): Boolean {
        if (!to.isFile) return false
        if (to.length() == f.length()) return true
        val dot = to.name.lastIndexOf('.').takeIf { it > 0 } ?: to.name.length
        var n = 2
        while (true) {
            val o = File(to.parentFile, to.name.substring(0, dot) + " ($n)" + to.name.substring(dot))
            if (!o.isFile) return false
            if (o.length() == f.length()) return true
            n++
        }
    }

    /** Clears what a test left behind when the phone ended it half way; a full test that is only paused is kept. */
    fun tidy(c: Context) { if (!_work.value.running) card(c)?.let { if (!paused(c, it)) runCatching { File(it.dir, CardRules.TEST).takeIf { d -> d.isDirectory }?.deleteRecursively() } } }

    class Made(val file: File, val sha: ByteArray)

    /** A copy that has been read back and is the same, or null: then nothing has changed. */
    suspend fun copy(f: File, wanted: File): Made? {
        val dir = wanted.parentFile ?: return null
        if (!dir.isDirectory && !dir.mkdirs()) return null
        if (wanted.isFile && wanted.length() == f.length()) { val sha = hash(f); if (hash(wanted).contentEquals(sha)) return Made(wanted, sha) }
        val dest = File(dir, CardRules.other(wanted.name) { File(dir, it).exists() })
        val part = File(dir, "." + dest.name + CardRules.PART)
        try {
            val time = f.lastModified()
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { i -> part.outputStream().use { o ->
                val b = ByteArray(CardRules.BLOCK)
                while (true) { live(); val n = i.read(b); if (n < 0) break; md.update(b, 0, n); o.write(b, 0, n) }
                o.fd.sync()
            } }
            // it changed while it was being read, or the card gave back something else
            val sha = md.digest()
            if (part.length() != f.length() || f.lastModified() != time || !hash(part).contentEquals(sha)) { part.delete(); return null }
            part.setLastModified(time)
            if (!part.renameTo(dest)) { part.delete(); return null }
            return Made(dest, sha)
        } catch (e: Throwable) { part.delete(); throw e }
    }

    suspend fun hash(f: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(CardRules.BLOCK); while (true) { live(); val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest()
    }

    // ---------------------------------------------------------------- is it a real one?

    private fun trialOf(c: Context, k: Card) = CardTrial.State.of(p(c).getString("trial_${k.id}", null))
    private fun save(c: Context, k: Card, t: String?) = p(c).edit().apply { if (t == null) remove("trial_${k.id}") else putString("trial_${k.id}", t) }.apply()
    fun paused(c: Context, k: Card) = trialOf(c, k) != null

    /** Gives up a paused full test and frees the card again. */
    fun drop(c: Context): String {
        if (_work.value.running) return "Stop it first."
        val k = card(c) ?: return NONE
        save(c, k, null); scope.launch { tidy(c) }
        return "The test has been cleared. The card has its space back in a moment."
    }

    /** Fills [gb] of the free space (0 = all of it), reads it all back and removes it again. The user's own files on it aren't touched. */
    fun test(c: Context, gb: Int): String {
        val app = c.applicationContext
        if (!Capability.FILES.granted(app)) return "NO ACCESS: All files permission is off (Systems → Permissions & startup → Phone Access)."
        val k = card(app) ?: return NONE
        if (gb > 0 && paused(app, k)) return "The full test is ${trialOf(app, k)!!.percent}% done and only paused. Tap Full test to go on with it."
        if (!paused(app, k) && k.free < 2 * GB) return "There isn't enough free space on the card to test it."
        return begin(app, "Testing the memory card") { trial(app, k, gb) }
    }

    /** [quiet]: part of the nightly run, so a pause isn't worth telling. The full test goes on where it stopped; the quick check starts afresh. */
    suspend fun trial(app: Context, k: Card, gb: Int, quiet: Boolean = false): String {
        val dir = File(k.dir, CardRules.TEST)
        val full = gb <= 0
        val began = System.currentTimeMillis(); var step = 0; var since = began
        val trial = CardTrial(dir, free = { card(app)?.free }, stop = { stopping }, save = { if (full) save(app, k, it) }) { n, did, of, now ->
            val t = System.currentTimeMillis()
            if (n != step) { step = n; since = t }
            val left = if (t - since > 15_000 && now > 32) ", ${CardRules.about((t - since) * (of - did) / now)} left" else ""
            show(app, "Testing the card, step $n of 2: ${if (n == 1) "written" else "checked"} ${size(did * CardRules.BLOCK)} of ${size(of * CardRules.BLOCK)}$left", (n - 1) / 2f + did / 2f / of)
        }
        val t = (if (full) trialOf(app, k)?.takeIf { trial.intact(it) } else null) ?: run {
            dir.deleteRecursively(); dir.mkdirs()
            val now = card(app) ?: throw IOException("the memory card was taken out")
            val want = (now.free - GB).let { if (full) it else minOf(it, gb * GB) }
            if (want < GB) { save(app, k, null); return if (quiet) "" else "There isn't enough free space on the card to test it." }
            CardTrial.State(System.nanoTime(), now.used, want / CardRules.BLOCK, 0, 0)
        }
        if (full) save(app, k, t.toString())
        var keep = full
        try {
            return when (val end = trial.run(t)) {
                is CardTrial.Bad -> {
                    keep = false
                    val why = "it gave up or lost data after ${size(end.after * CardRules.BLOCK)}."
                    markBad(app, k, why)
                    "⚠ The memory card FAILED its test: $why It is probably a fake or faulty. Don't keep anything on it that matters, and ask for your money back."
                }
                is CardTrial.Paused -> if (quiet) "" else if (full) "The full test is paused at ${t.percent}%. Tap Full test to go on with it; what it has done isn't lost." else "Stopped before the check was done, so this says nothing about the card yet."
                is CardTrial.Good -> {
                    keep = false
                    val upTo = t.was + end.blocks * CardRules.BLOCK
                    p(app).edit().putLong("tested_${k.id}", maxOf(upTo, tested(app, k))).remove("bad_${k.id}").apply()
                    "✓ The memory card kept all ${size(end.blocks * CardRules.BLOCK)} written on it." +
                        (if (CardRules.proven(upTo, k.total)) " The whole card is good, so files can be moved to it now." else " That's a good sign, but only the full test proves the whole card.")
                }
            }
        } finally { if (!keep) { if (full) save(app, k, null); runCatching { dir.deleteRecursively() } } }
    }

    // ---------------------------------------------------------------- one job at a time

    fun stop(): String { if (!_work.value.running) return "Nothing is running on the memory card."; byUser = true; stopping = true; return "Stopping now, after the file it is on. Nothing is lost." }

    /** Waits for nothing, but notices when the job was ended. */
    private suspend fun live() = kotlin.coroutines.coroutineContext.ensureActive()

    @Volatile private var shownAt = 0L
    fun show(c: Context, line: String, part: Float) {
        _work.value = _work.value.copy(line = line, part = part.coerceIn(0f, 1f))
        val t = System.currentTimeMillis()
        if (t - shownAt > 2_000) { shownAt = t
            val b = c.getSystemService(BatteryManager::class.java)
            if (!b.isCharging && b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) < (if (auto) 50 else 15)) stopping = true
            runCatching { c.getSystemService(NotificationManager::class.java).notify(CardService.NOTE, CardService.note(c, _work.value)) } }
    }

    /** [auto]: by itself, so it only speaks up if there is something to say, and stops when the phone is off the charger for a while. */
    @Synchronized fun begin(c: Context, title: String, auto: Boolean = false, run: suspend () -> String): String {
        if (_work.value.running) return "Something is already running: ${_work.value.title}. ${_work.value.line}"
        val b = c.getSystemService(BatteryManager::class.java)
        if (!b.isCharging && b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) < 20) return "The battery is low. Put the phone on the charger first."
        stopping = false; byUser = false; this.auto = auto
        val before = _work.value.last
        _work.value = Work(true, title, "Starting…")
        runCatching { ContextCompat.startForegroundService(c, Intent(c, CardService::class.java)) }
        scope.launch {
            val wake = c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spartan:card").apply { acquire(24 * 3_600_000L) }
            val out = try { run() } catch (e: kotlinx.coroutines.CancellationException) { "Stopped." }
                catch (e: Exception) { "It stopped: ${e.message ?: "something went wrong"}. Nothing that was still on its way has been removed from where it was." }
            finally { if (wake.isHeld) wake.release() }
            _work.value = Work(last = out.ifBlank { before })
            CardService.end(c)
            if (out.isBlank()) return@launch
            com.masterchief.v2.docs.Duplicates.notifyCleaned(c, "Memory card", out)
            runCatching { SpartanApp.instance.conversation.note(Persona.CORTANA, "💾 $out") }
        }
        return "$title has started. It goes on in the background, and I'll tell you when it's done. You can stop it at any time."
    }
}

/** Keeps the phone from ending a long copy; shows how far it is, with a Stop button. */
class CardService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        live = this
        if (intent?.action == STOP) { MemoryCard.stop(); if (!MemoryCard.work.value.running) stopSelf(); return START_NOT_STICKY }
        val type = if (android.os.Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        runCatching { ServiceCompat.startForeground(this, NOTE, note(this, MemoryCard.work.value), type) }
        if (!MemoryCard.work.value.running) stopSelf()
        return START_NOT_STICKY
    }
    override fun onDestroy() { if (live === this) live = null; super.onDestroy() }

    internal companion object {
        @Volatile private var live: CardService? = null
        const val NOTE = 7973
        private const val STOP = "stop"
        /** If it is only just starting, it sees for itself that there is nothing left to do: stopping it from outside then would crash the app. */
        fun end(c: Context) { live?.stopSelf(); c.getSystemService(NotificationManager::class.java).cancel(NOTE) }
        fun note(c: Context, w: MemoryCard.Work) = NotificationCompat.Builder(
            c, com.masterchief.v2.sound.Tones.channel(c, "spartan_card", "Memory card", NotificationManager.IMPORTANCE_LOW, com.masterchief.v2.sound.Sfx.NUDGE)
        ).setSmallIcon(R.drawable.ic_launcher_foreground).setContentTitle(w.title.ifBlank { "Memory card" }).setContentText(w.line).setStyle(NotificationCompat.BigTextStyle().bigText(w.line))
            .setProgress(100, (w.part * 100).toInt(), w.part <= 0f).setOngoing(true).setSilent(true).setOnlyAlertOnce(true)
            .addAction(0, "Stop", PendingIntent.getService(c, NOTE, Intent(c, CardService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build()
    }
}
