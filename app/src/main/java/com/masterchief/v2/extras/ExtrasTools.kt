package com.masterchief.v2.extras

import android.content.Context
import com.masterchief.v2.ai.ToolSpec
import com.masterchief.v2.docs.Docs
import com.masterchief.v2.selfbuild.SelfBuild
import com.masterchief.v2.skills.Skills
import com.masterchief.v2.update.Brain
import com.masterchief.v2.update.Updater
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Phase 8 and 9 tools: scam checks, audio, wellbeing, medals, updates, skills and self-build. */
object ExtrasTools {

    private fun schema(vararg props: Triple<String, String, String>, required: List<String> = emptyList()) = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            props.forEach { (n, t, d) ->
                put(n, buildJsonObject {
                    put("type", t); put("description", d)
                    if (t == "array") put("items", buildJsonObject { put("type", "string") })
                })
            }
        })
        if (required.isNotEmpty()) put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
    }

    val specs = listOf(
        ToolSpec("scam_check", "Check a message, link or offer for scam signs (rules + your judgement). Use when the user asks 'is this a scam?'.",
            schema(Triple("text", "string", "The message or link"), required = listOf("text")), "scam check"),
        ToolSpec("transcribe_voice_notes", "Transcribe and summarise the latest WhatsApp/Telegram voice notes on the phone.",
            schema(Triple("count", "integer", "How many (default 3, max 8)"), Triple("from", "string", "Only from this sender (optional)")), "voice notes"),
        ToolSpec("transcribe_audio", "Transcribe an audio file on the phone and give summary + to-dos.",
            schema(Triple("path", "string", "File path or name"), required = listOf("path")), "audio"),
        ToolSpec("start_recording", "Record a meeting/lecture/memo with the microphone (up to 70 min). It is transcribed, summarised and to-dos listed when stopped.",
            schema(Triple("title", "string", "A name for the recording")), "recorder"),
        ToolSpec("stop_recording", "Stop the current recording and transcribe it.", schema(), "recorder"),
        ToolSpec("screen_time", "Screen time: total, per app, unlocks, late-night use.", schema(Triple("days", "integer", "1 = today (default), up to 14")), "screen time"),
        ToolSpec("steps", "Steps walked per day.", schema(Triple("days", "integer", "How many days (default 7)")), "steps"),
        ToolSpec("phone_health", "Battery level/temperature/health, storage, data use this month, and AI health (rampancy).", schema(), "phone health"),
        ToolSpec("weekly_debrief", "The weekly debrief: screen time, steps, money, medals, suggestions.", schema(), "debrief"),
        ToolSpec("medals", "The user's service medals and progress.", schema(), "medals"),
        ToolSpec("check_for_update", "Check GitHub for a newer Spartan OS build and what's new.", schema(), "updates"),
        ToolSpec("install_update", "Download the newest build, verify it's signed with the same key, and show Android's install prompt (the user confirms).", schema(), "updates"),
        ToolSpec("update_brain", "Fetch the latest scam patterns / blocked domains without reinstalling.", schema(), "updates"),
        ToolSpec("create_skill",
            "Draft a skill or a scheduled job: steps to carry out (plain words, each doable with your tools), run by a trigger phrase and/or by itself at a time. " +
                "Use it whenever the user wants something DONE at a time ('at 12:00 open X and send Y', once or repeating); set_reminder only tells them something. " +
                "It stays off until the USER approves it. Spartan reads the steps out and takes their approval by itself; you cannot approve it.",
            schema(
                Triple("name", "string", "Short name, e.g. Wind down"),
                Triple("trigger", "string", "Phrase that runs it, e.g. 'wind down'"),
                Triple("steps", "array", "Steps in order"),
                Triple("time", "string", "Optional HH:mm to run by itself"),
                Triple("date", "string", "Only for a one-time job: yyyy-MM-dd (needs time). Leave out for repeating"),
                Triple("days", "string", "Optional: weekdays, weekends, mon-fri, sat,sun (default every day)"),
                Triple("persona", "string", "cortana (default) or chief (for steps that operate other apps)"),
                required = listOf("name", "steps"),
            ), "skills"),
        ToolSpec("list_skills", "The user's skills, with steps and whether approved.", schema(), "skills"),
        ToolSpec("run_skill", "Run one of the user's approved skills: returns its steps for you to carry out now.",
            schema(Triple("name", "string", "Skill name or trigger"), required = listOf("name")), "skills"),
        ToolSpec("delete_skill", "Delete a skill.", schema(Triple("name", "string", "Skill name"), required = listOf("name")), "skills"),
        ToolSpec("propose_app_change",
            "Change Spartan OS's own code (a new feature, a fix, a crash). Writes the change and builds it on GitHub on a side branch; " +
                "NOTHING changes on the phone until the user reviews and approves it with their fingerprint. Protected core (wallet, security, " +
                "updates, self-build, build files, manifest) can't be changed. Use only when the user asks for a change to the app or to fix a crash.",
            schema(Triple("request", "string", "What to change, in clear detail"), required = listOf("request")), "self-build"),
        ToolSpec("self_build_status", "Progress of the current self-build change.", schema(), "self-build"),
        ToolSpec("power_off",
            "Power the phone off or restart it, through the phone's power menu. ONLY when the user has clearly asked in this conversation " +
                "(e.g. 'turn my phone off', 'restart in 10 minutes', 'power off at 11pm'). Now: you say goodbye first because the phone goes dark. " +
                "With 'at': schedules it once, with a 20-second warning the user can cancel.",
            schema(
                Triple("restart", "boolean", "true to restart instead of powering off"),
                Triple("at", "string", "Optional: a time like 23:00 / 11pm or 'in 30 minutes'. Leave out for right now."),
            ), "power"),
        ToolSpec("smart_clean",
            "Smart clean: by itself, finds and clears useless files — junk (thumbnails, viewed statuses, installers of installed apps, " +
                "unfinished downloads, empty folders) is deleted; probably-useless files (near-identical burst shots, black/blurry " +
                "photos, old OTP/delivery/ticket/payment screenshots, forwarded greeting images, old WhatsApp GIFs) go to the Spartan Bin " +
                "for 30 days. action: run (now), status (what it did + bin contents), on, off.",
            schema(Triple("action", "string", "run (default), status, on, off")), "smart clean"),
        ToolSpec("spartan_bin",
            "The Spartan Bin (files Smart clean moved out, kept 30 days). action: list, restore (match by file name, folder, reason or id), " +
                "restore_all, empty (deletes for good — only when the user clearly asks).",
            schema(Triple("action", "string", "list, restore, restore_all, empty"), Triple("query", "string", "For restore: file name, folder, reason or id"),
                required = listOf("action")), "smart clean"),
        ToolSpec("protect_folder", "Stop Smart clean from ever touching a folder (or remove that protection).",
            schema(Triple("folder", "string", "Folder name or path, e.g. DCIM/Camera or WhatsApp Images"), Triple("remove", "boolean", "true to remove protection"),
                required = listOf("folder")), "smart clean"),
        ToolSpec("cancel_power_off", "Cancel a scheduled power off / restart.", schema(), "power"),
        ToolSpec("schedule_power",
            "Set the phone to switch itself ON (and/or OFF) at set times, using the phone's built-in Scheduled power on/off setting " +
                "(apps can't turn a phone on — only this system setting can). Opens the screen; then you fill it in with the screen tools.",
            schema(
                Triple("power_on", "string", "Time to switch on, HH:mm (optional)"),
                Triple("power_off", "string", "Time to switch off, HH:mm (optional)"),
                Triple("days", "string", "Repeat: every day (default), weekdays, weekends, or named days"),
            ), "power"),
    )

    private val names = specs.map { it.name }.toSet()
    fun handles(name: String) = name in names

    suspend fun run(c: Context, name: String, args: JsonObject): String {
        fun str(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        fun int(k: String, d: Int) = (args[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() } ?: d
        fun list(k: String): List<String> = when (val v = args[k]) {
            is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> v.contentOrNull.orEmpty().split('\n', ';').map { it.trim().removePrefix("-").trim() }.filter { it.isNotBlank() }
            else -> emptyList()
        }
        return when (name) {
            "scam_check" -> ScamShield.explain(str("text") ?: return "Give me the message to check.")
            "transcribe_voice_notes" -> Audio.transcribeVoiceNotes(c, int("count", 3).coerceIn(1, 8), str("from"))
            "transcribe_audio" -> {
                val f = Docs.resolve(c, str("path") ?: return "Which file?") ?: return "File not found: ${str("path")}"
                Audio.transcribe(c, f).also { Medals.award(c, "field_notes") }
            }
            "start_recording" -> RecorderService.start(c, str("title") ?: "Recording")
            "stop_recording" -> RecorderService.stop(c)
            "screen_time" -> Wellbeing.screenTime(c, int("days", 1))
            "steps" -> { Wellbeing.sampleSteps(c); Wellbeing.steps(c, int("days", 7)) }
            "phone_health" -> Wellbeing.phoneHealth(c)
            "weekly_debrief" -> Wellbeing.debrief(c, deliver = false)
            "medals" -> Medals.text(c)
            "check_for_update" -> Updater.check(c, notify = false)
            "install_update" -> Updater.install(c)
            "update_brain" -> Brain.refresh(c, force = true)
            "create_skill" -> Skills.create(c, str("name") ?: "", str("trigger"), list("steps"), str("time"), str("days"), str("persona"), str("date"))
            "list_skills" -> Skills.listText(c)
            "run_skill" -> Skills.run(c, str("name") ?: return "Which skill?")
            "delete_skill" -> Skills.delete(c, str("name") ?: return "Which skill?")
            "propose_app_change" -> SelfBuild.propose(c, str("request") ?: return "Describe the change.")
            "self_build_status" -> SelfBuild.statusText(c)
            "smart_clean" -> when (str("action")?.lowercase() ?: "run") {
                "status" -> com.masterchief.v2.auto.SmartClean.report(c)
                "on" -> { com.masterchief.v2.auto.SmartClean.setEnabled(c, true); "Smart clean is on — it runs by itself about twice a day." }
                "off" -> { com.masterchief.v2.auto.SmartClean.setEnabled(c, false); "Smart clean is off. Duplicates are still removed automatically." }
                else -> com.masterchief.v2.auto.SmartClean.run(c, manual = true)
            }
            "spartan_bin" -> when (str("action")?.lowercase()) {
                "restore" -> com.masterchief.v2.auto.SmartClean.restoreMatching(c, str("query") ?: return "What should I restore?")
                "restore_all" -> com.masterchief.v2.auto.SmartClean.restore(c, null)
                "empty" -> com.masterchief.v2.auto.SmartClean.emptyBin(c)
                else -> com.masterchief.v2.auto.SmartClean.report(c)
            }
            "protect_folder" -> com.masterchief.v2.auto.SmartClean.protect(c, str("folder") ?: return "Which folder?",
                on = (args["remove"] as? JsonPrimitive)?.contentOrNull != "true")
            "power_off" -> {
                val restart = (args["restart"] as? JsonPrimitive)?.contentOrNull == "true"
                val at = str("at")
                if (at == null || Regex("^(now|right now|immediately)$", RegexOption.IGNORE_CASE).matches(at)) {
                    com.masterchief.v2.screen.Mission.step(if (restart) "Restarting the phone" else "Powering off the phone")
                    com.masterchief.v2.screen.Power.now(c, restart)
                } else {
                    val t = com.masterchief.v2.screen.Power.parseAt(at) ?: return "Give the time like 23:00, 11pm or 'in 30 minutes'."
                    com.masterchief.v2.screen.Power.later(c, t, restart)
                }
            }
            "cancel_power_off" -> com.masterchief.v2.screen.Power.cancel(c)
            "schedule_power" -> {
                if (str("power_on") == null && str("power_off") == null) return "Which time — switch on, switch off, or both?"
                com.masterchief.v2.screen.Mission.step("Opening Scheduled power on/off")
                com.masterchief.v2.screen.Power.openSchedule(c, str("power_on"), str("power_off"), str("days"))
            }
            else -> "Unknown tool $name"
        }
    }
}
