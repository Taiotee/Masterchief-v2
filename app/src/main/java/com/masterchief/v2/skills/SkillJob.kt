package com.masterchief.v2.skills

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.auto.AutoReceiver
import com.masterchief.v2.auto.Routines
import com.masterchief.v2.conversation.Persona
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One scheduled run of a skill. It always ends in a result the user can see: done, waiting for them, failed and why,
 * or missed. A run is never repeated by itself, so nothing is sent twice.
 */
class SkillJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val c = applicationContext
        val id = inputData.getLong("id", 0)
        val slot = inputData.getLong("slot", 0)
        val s = Skills.byId(c, id) ?: return Result.success()
        if (!s.approved || slot <= 0) return Result.success()
        if (s.running == slot) {
            finish(c, s, "stopped partway", "The phone closed Spartan while it was working. I haven't repeated it, because part of it may already be done.")
            return Result.success()
        }
        if (s.lastSlot >= slot) return Result.success()
        val at = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(slot))
        // Too late to start by surprise: the user decides.
        val unlocked = inputData.getBoolean("unlocked", false)      // it waited for the unlock, within the time allowed
        val partial = inputData.getBoolean("partial", false)        // it stayed locked: do what doesn't need the screen
        if (System.currentTimeMillis() - slot > LATE_MS + (if (partial) LATE_MS else if (unlocked) 60_000L else 0L)) {
            finish(c, s, "not run", "It was due at $at, but the phone was off or didn't let Spartan start it in time. Tap Run now if you still want it.", slot)
            return Result.success()
        }

        // Working in other apps needs an unlocked phone: ask, wait, then carry on.
        val chief = s.persona == "CHIEF"
        // an account that isn't linked is checked through its notifications
        val linked = SpartanApp.instance.settings.current().mailAccounts.map { it.label.lowercase().substringBefore('.') } +
            (if (com.masterchief.v2.phone.Capability.NOTIFICATIONS.granted(c)) listOf("gmail", "yahoo", "outlook", "hotmail") else emptyList())
        val hands = SkillRules.screenStep(chief, s.steps, linked)
        val rest = SkillRules.without(chief, s.steps, linked)
        if (locked(c) && hands != null && !partial) {
            show(c, s, "🔒 Unlock to run “${s.name}”", "This step needs the screen: “${hands.take(120)}”. Unlock in the next few minutes" + (if (rest.isEmpty()) " and I'll carry on." else " for all of it; otherwise I'll do the rest without it.") +
                (if (SkillRules.wantsMailLink(hands, linked)) " If you link that email account in Systems → Automations → Email, or allow notification access, I can check it without the screen." else ""), again = false)
            Routines.say("It's time for ${s.name}. Unlock your phone and I'll carry on.")
            withTimeoutOrNull(maxOf(30_000L, slot + LATE_MS - System.currentTimeMillis())) { while (locked(c)) delay(2_000) }
            if (locked(c)) {
                if (rest.isNotEmpty()) { enqueue(c, id, slot, partial = true); return Result.success() }      // a fresh run, with its full time
                finish(c, s, "not run", "It was due at $at, but the phone stayed locked, and this step needs the screen: “${hands.take(120)}”. Say “run ${s.name}”, or tap Run now on the notification, if you still want it.", slot)
                return Result.success()
            }
            delay(1_500)
            enqueue(c, id, slot, unlocked = true)          // a fresh run, with its full time
            return Result.success()
        }

        Skills.update(c, id) { it.copy(lastSlot = slot, running = slot, lastRun = System.currentTimeMillis()) }
        val left = if (partial && locked(c)) s.steps - rest.toSet() else emptyList()
        val aloud = Skills.aloud(s)
        val prompt = "Scheduled job “${s.name}” (due at $at). I approved these steps; carry them out now, in order, with your tools:\n" +
            (s.steps - left.toSet()).mapIndexed { i, st -> "${i + 1}. $st" }.joinToString("\n") +
            (if (left.isNotEmpty()) "\n\nThese steps are left out this time because the phone is locked. Don't do them or anything that depends on them, and don't say they happened: ${left.joinToString("; ")}" else "") +
            (if (locked(c)) "\n\nThe phone is locked, so work in the background: don't use the screen tools. Where a step says to open or check a mail app, use get_emails instead (and read_email for a linked account). If a step can't be done that way, say which." else "") +
            (if (aloud) "\n\nWhat you write at the end is read out to me by Spartan OS, so the steps that say to speak or read aloud are done by writing it. After the first word, " +
                "write the whole thing as it should be heard, with everything the steps ask for: natural sentences, at most 200 words, no headings, lists, symbols or links."
            else "\n\nThen report in one to three short sentences.") + " If a step can't be done, still do all the others and give me everything they found; never drop the whole job for one part. Start with exactly one word: DONE only if every step really happened, PARTLY if some steps worked and some didn't (end with one short sentence saying what's missing), WAITING if something is " +
            "waiting for my approval, or FAILED only if nothing useful came of it, followed by what didn't happen and why."
        val (report, ok) = withTimeoutOrNull(JOB_MS) {
            SpartanApp.instance.conversation.job(if (chief) Persona.CHIEF else Persona.CORTANA, prompt)
        } ?: ("It took too long, so I stopped it. Part of it may already be done." to false)
        val said = report.trim().trimStart('*').replaceFirst(Regex("^(?:DONE|PARTLY|FAILED|WAITING)[*.:,!\\s—-]*"), "").ifBlank { report }
        when (if (ok) SkillRules.outcome(report) else SkillRules.Outcome.FAILED) {
            SkillRules.Outcome.DONE -> if (left.isNotEmpty()) finish(c, s, "done, except one part", "$said\n\nNot done, because the phone was locked: ${left.joinToString("; ").take(200)}", good = true, again = true) else finish(c, s, "done", said, good = true)
            SkillRules.Outcome.PARTLY -> finish(c, s, "done, except one part", said, good = true, again = true)
            SkillRules.Outcome.WAITING -> finish(c, s, "waiting for you", said, good = true)
            SkillRules.Outcome.FAILED -> finish(c, s, "failed", said)
            SkillRules.Outcome.UNKNOWN -> finish(c, s, "please check", said)
        }
        if (aloud) {
            val worked = ok && SkillRules.outcome(report) != SkillRules.Outcome.FAILED
            val p = if (chief) Persona.CHIEF else Persona.CORTANA
            val why = Routines.readOut(if (worked) said else "${s.name} didn't work this time. ${said.take(300)}", p)
            Skills.update(c, id) { it.copy(lastResult = it.lastResult + if (why == null) ", read aloud" else ", not read out: $why") }
            if (why != null) SpartanApp.instance.conversation.note(p, "${s.name} wasn't read out: $why")
        }
        return Result.success()
    }

    private fun locked(c: Context) = c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun finish(c: Context, s: Skills.Skill, result: String, detail: String, slot: Long? = null, good: Boolean = false, again: Boolean = !good) {
        val time = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(Date())
        Skills.update(c, s.id) { it.copy(running = 0, lastSlot = maxOf(it.lastSlot, slot ?: 0), lastResult = "$result, $time") }
        if (good && !again && s.date != null) Skills.delete(c, s.id)              // a one-time job that's finished
        val p = if (s.persona == "CHIEF") Persona.CHIEF else Persona.CORTANA
        runCatching { SpartanApp.instance.conversation.note(p, (if (good) "✓ " else "⚠ ") + "${s.name}: $result" + (if (slot != null || result == "stopped partway") ". $detail" else "")) }
        show(c, s, (if (good) "✓ " else "⚠ ") + "${s.name}: $result", detail, again = again)
    }

    private fun show(c: Context, s: Skills.Skill, title: String, text: String, again: Boolean) {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 33) return
        val nid = noteId(s.id)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(c, nid, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        val ch = com.masterchief.v2.sound.Tones.channel(c, "spartan_skills", "Scheduled jobs", NotificationManager.IMPORTANCE_HIGH, com.masterchief.v2.sound.Sfx.REMINDER)
        val b = NotificationCompat.Builder(c, ch).setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open).setAutoCancel(true)
        if (again) b.addAction(0, "Run now", PendingIntent.getBroadcast(
            c, nid, Intent(c, AutoReceiver::class.java).setAction(AutoReceiver.ACTION_SKILL_NOW).putExtra("id", s.id), flags))
        c.getSystemService(NotificationManager::class.java).notify(nid, b.build())
    }

    companion object {
        private const val LATE_MS = 5 * 60_000L
        private const val JOB_MS = 9 * 60_000L           // Android allows background work 10 minutes

        fun noteId(id: Long) = (id % 100_000).toInt() + 60_000

        fun enqueue(c: Context, id: Long, slot: Long, unlocked: Boolean = false, partial: Boolean = false) {
            val req = OneTimeWorkRequestBuilder<SkillJob>().setInputData(workDataOf("id" to id, "slot" to slot, "unlocked" to unlocked, "partial" to partial))
                .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }.build()
            WorkManager.getInstance(c).enqueueUniqueWork("skill-$id-$slot" + (if (unlocked || partial) "-${System.currentTimeMillis()}" else ""), ExistingWorkPolicy.KEEP, req)
        }
    }
}
