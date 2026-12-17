package com.masterchief.v2.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.masterchief.v2.BuildConfig
import com.masterchief.v2.ai.Http
import com.masterchief.v2.sound.Sfx
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Where builds come from. */
object Repo {
    const val OWNER_REPO = "Taiotee/Masterchief-v2"
    const val API = "https://api.github.com/repos/$OWNER_REPO"

    /** GitHub headers, signed in with the user's token when there is one (needed once the repo is private). */
    fun headers(accept: String = "application/vnd.github+json"): Map<String, String> {
        val c = runCatching { com.masterchief.v2.SpartanApp.instance }.getOrNull()
        val t = c?.let { runCatching { com.masterchief.v2.selfbuild.SelfBuild.token(it) }.getOrNull() }.orEmpty()
        return mapOf("Accept" to accept, "X-GitHub-Api-Version" to "2022-11-28") + (if (t.isNotEmpty()) mapOf("Authorization" to "Bearer $t") else emptyMap())
    }
}

/**
 * Brain updates without reinstalling: scam patterns and bad domains published in the repo's
 * brain/brain.json, fetched once a day.
 */
object Brain {
    private const val PREFS = "brain"
    @Volatile private var cached: JSONObject? = null

    private fun data(): JSONObject? {
        cached?.let { return it }
        val c = runCatching { com.masterchief.v2.SpartanApp.instance }.getOrNull() ?: return null
        return runCatching { JSONObject(c.getSharedPreferences(PREFS, 0).getString("json", "{}") ?: "{}") }.getOrNull()?.also { cached = it }
    }

    private fun list(key: String): List<String> = data()?.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
    fun scamPhrases() = list("scamPhrases")
    fun badDomains() = list("badDomains").toSet()
    fun version(c: Context) = c.getSharedPreferences(PREFS, 0).getString("version", "built-in") ?: "built-in"

    suspend fun refresh(c: Context, force: Boolean = false): String {
        val p = c.getSharedPreferences(PREFS, 0)
        if (!force && System.currentTimeMillis() - p.getLong("checked", 0) < 20 * 3_600_000L) return "Brain is up to date (${version(c)})."
        p.edit().putLong("checked", System.currentTimeMillis()).apply()
        val text = runCatching { Http.text("${Repo.API}/contents/brain/brain.json?ref=main", Repo.headers("application/vnd.github.raw")) }.getOrNull()
            ?: runCatching { Http.text("https://raw.githubusercontent.com/${Repo.OWNER_REPO}/main/brain/brain.json") }.getOrNull()
            ?: return "Couldn't reach the brain update."
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return "The brain update was unreadable."
        p.edit().putString("json", o.toString()).putString("version", o.optString("version", "?")).apply()
        cached = o
        return "Brain updated to ${o.optString("version")}: ${scamPhrases().size} scam patterns, ${badDomains().size} blocked domains."
    }
}

/**
 * Self-update: checks GitHub releases, shows what's new, and installs ONLY when the user taps Install.
 * The downloaded APK must be signed with the same key as this app, or it is refused.
 */
object Updater {
    private const val PREFS = "updater"

    data class Release(val number: Int, val tag: String, val notes: String, val apkUrl: String, val size: Long)

    fun autoCheck(c: Context) = c.getSharedPreferences(PREFS, 0).getBoolean("auto", true)
    fun setAutoCheck(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, 0).edit().putBoolean("auto", on).apply()
    fun lastStatus(c: Context) = c.getSharedPreferences(PREFS, 0).getString("status", "").orEmpty()
    private fun status(c: Context, s: String) = c.getSharedPreferences(PREFS, 0).edit().putString("status", s).apply()

    fun current() = BuildConfig.VERSION_CODE

    suspend fun latest(): Release? = runCatching {
        val o = Http.get("${Repo.API}/releases/latest", Repo.headers()).jsonObject
        val tag = (o["tag_name"] as JsonPrimitive).content
        val asset = o["assets"]!!.jsonArray.map { it.jsonObject }.first { (it["name"] as JsonPrimitive).content.endsWith(".apk") }
        Release(
            tag.substringAfterLast('.').toInt(), tag, (o["body"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            (asset["url"] as JsonPrimitive).content, (asset["size"] as JsonPrimitive).content.toLong(),
        )
    }.getOrNull()

    /** Checks for a newer build; tells the user (never installs by itself). */
    suspend fun check(c: Context, notify: Boolean): String {
        if (BACKUP) return "This is the backup copy of Spartan OS (v0.2.58, before Web). It doesn't update — use the main Spartan OS app for new versions.".also { status(c, it) }
        val r = latest() ?: return ("Couldn't reach GitHub to check for updates." +
            (if (!com.masterchief.v2.selfbuild.SelfBuild.hasToken(c)) " If the repo is private, add your GitHub token in Systems → Updates & Skills." else "")).also { status(c, it) }
        if (r.number <= current()) return "You're on the latest version (v${BuildConfig.VERSION_NAME}).".also { status(c, it) }
        val msg = "Update ${r.tag} is ready (you have v${BuildConfig.VERSION_NAME}). What's new: ${r.notes.lineSequence().firstOrNull { it.isNotBlank() } ?: "improvements"}"
        status(c, msg)
        val p = c.getSharedPreferences(PREFS, 0)
        if (notify && p.getInt("notified", 0) != r.number) {
            p.edit().putInt("notified", r.number).apply()
            com.masterchief.v2.finance.MoneyWatch.notify(
                c, "⬆ Spartan OS ${r.tag} available", "${r.notes.take(300)}\nOpen Systems → Updates to install.", 53000, Sfx.NUDGE,
                ask = "What's new in Spartan OS ${r.tag}, and should I install it?", channel = "updates", channelName = "Updates",
            )
        }
        return "$msg\nAsk me to install it, or tap Install in Systems → Updates."
    }

    private fun ownSigners(c: Context): Set<String> = signers(c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES))

    @Suppress("DEPRECATION")
    private fun signers(info: android.content.pm.PackageInfo?): Set<String> {
        val si = info?.signingInfo ?: return emptySet()
        val certs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        return certs.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
    }

    /** Downloads the newest APK, checks its signature, and hands it to Android's installer (which asks the user). */
    suspend fun install(c: Context): String {
        if (!c.packageManager.canRequestPackageInstalls()) {
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "First allow Spartan OS to install updates: switch on “Allow from this source” on the screen that just opened, then ask again."
        }
        val r = latest() ?: return "Couldn't reach GitHub."
        if (r.number <= current()) return "Already up to date (v${BuildConfig.VERSION_NAME})."
        status(c, "Downloading ${r.tag}…")
        val f = File(c.cacheDir, "update.apk")
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                // The API asset URL works for private repos; GitHub redirects to the file (and the token isn't passed on to the redirect).
                val req = Request.Builder().url(r.apkUrl).apply { Repo.headers("application/octet-stream").forEach { (k, v) -> header(k, v) } }.build()
                Http.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    f.outputStream().use { out -> resp.body!!.byteStream().copyTo(out) }
                }
                true
            }.getOrDefault(false)
        }
        if (!ok || f.length() < 100_000) return "Download failed — try again on a better connection.".also { status(c, it) }
        @Suppress("DEPRECATION")
        val info = c.packageManager.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES)
        if (info?.packageName != c.packageName) return "Refused: the download isn't Spartan OS.".also { f.delete(); status(c, it) }
        val mine = ownSigners(c)
        if (signers(info).intersect(mine).isEmpty()) return "Refused: the update isn't signed with this app's key, so it can't be trusted.".also { f.delete(); status(c, it) }
        // keep the current APK so the previous version stays on the phone
        runCatching { File(c.applicationInfo.sourceDir).copyTo(File(c.filesDir, "previous.apk"), overwrite = true) }
        withContext(Dispatchers.IO) {
            val pi = c.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
            val id = pi.createSession(params)
            pi.openSession(id).use { s ->
                f.inputStream().use { input -> s.openWrite("base.apk", 0, f.length()).use { out -> input.copyTo(out); s.fsync(out) } }
                val intent = Intent(c, InstallReceiver::class.java)
                s.commit(PendingIntent.getBroadcast(c, id, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
            }
        }
        c.getSharedPreferences(PREFS, 0).edit().putInt("installing", r.number).putString("notes", r.notes).apply()
        status(c, "Installing ${r.tag} — confirm on the Android prompt.")
        return "Signature verified ✓. Android will ask you to confirm the install of ${r.tag}; Spartan OS restarts on the new version."
    }

    /** After an update was installed: tidy up and say what's new. */
    fun installed(c: Context) {
        val p = c.getSharedPreferences(PREFS, 0)
        File(c.cacheDir, "update.apk").delete()
        if (p.getInt("installing", 0) == 0) return
        p.edit().putInt("installing", 0).apply()
        status(c, "Updated to v${BuildConfig.VERSION_NAME} ✓")
        val notes = p.getString("notes", "").orEmpty()
        com.masterchief.v2.finance.MoneyWatch.notify(
            c, "✓ Spartan OS updated to v${BuildConfig.VERSION_NAME}", notes.ifBlank { "Update installed." }.take(400), 53200, Sfx.MISSION_DONE,
            channel = "updates", channelName = "Updates",
        )
    }

    private const val BACKUP = true

    fun schedule(c: Context) {
        if (BACKUP) return
        val req = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(30, TimeUnit.MINUTES).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("updates", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Checks again soon (e.g. a few minutes after a self-built change was merged and is building). */
    fun checkIn(c: Context, minutes: Long) {
        WorkManager.getInstance(c).enqueueUniqueWork(
            "updates_soon", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<UpdateWorker>().setInitialDelay(minutes, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        )
    }
}

class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { Brain.refresh(applicationContext) }
        if (Updater.autoCheck(applicationContext)) runCatching { Updater.check(applicationContext, notify = true) }
        return Result.success()
    }
}

/** Android's installer reports back here; when it needs the user, show its confirmation screen. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> c.getSharedPreferences("updater", 0).edit()
                .putString("status", "Install didn't finish: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled"}").apply()
        }
    }
}

/**
 * Crash watch: if the app crashes, the error is kept; on the next start after an update the user is told,
 * and Cortana's self-build can be asked to fix it.
 */
object CrashWatch {
    private const val PREFS = "crash"

    fun install(c: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                c.getSharedPreferences(PREFS, 0).edit()
                    .putString("trace", e.stackTraceToString().take(4000))
                    .putInt("version", BuildConfig.VERSION_CODE)
                    .putInt("count_${BuildConfig.VERSION_CODE}", c.getSharedPreferences(PREFS, 0).getInt("count_${BuildConfig.VERSION_CODE}", 0) + 1)
                    .commit()
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun last(c: Context): String? = c.getSharedPreferences(PREFS, 0).let { p ->
        p.getString("trace", null)?.takeIf { p.getInt("version", 0) == BuildConfig.VERSION_CODE }
    }

    fun count(c: Context) = c.getSharedPreferences(PREFS, 0).getInt("count_${BuildConfig.VERSION_CODE}", 0)
    fun clear(c: Context) = c.getSharedPreferences(PREFS, 0).edit().remove("trace").apply()

    /** On start: if this version has crashed twice, offer the fix. */
    fun checkOnStart(c: Context) {
        if (count(c) >= 2 && !c.getSharedPreferences(PREFS, 0).getBoolean("told_${BuildConfig.VERSION_CODE}", false)) {
            c.getSharedPreferences(PREFS, 0).edit().putBoolean("told_${BuildConfig.VERSION_CODE}", true).apply()
            com.masterchief.v2.finance.MoneyWatch.notify(
                c, "⚠ Spartan OS v${BuildConfig.VERSION_NAME} has crashed ${count(c)} times",
                "Tap to have Cortana build a fix (you approve it before it's installed).", 53100, Sfx.ERROR,
                ask = "Spartan OS keeps crashing. Use propose_app_change to fix this crash: ${last(c)?.take(1500)}",
                channel = "updates", channelName = "Updates",
            )
        }
    }
}
