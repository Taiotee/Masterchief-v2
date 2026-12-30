package com.masterchief.v2.auto

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.voice.Listening
import com.masterchief.v2.voice.WakeWord

/** Brightness, Do Not Disturb and the Night / Wake-up / Drive routines. */
object Routines {

    // ---------------------------------------------------------------- device controls

    fun canWriteSettings(context: Context) = Settings.System.canWrite(context)
    fun canDnd(context: Context) = context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted

    /** [percent] 0–100, or null for automatic brightness. */
    fun brightness(context: Context, percent: Int?): String {
        if (!canWriteSettings(context)) return "NO ACCESS: brightness control is off — grant “Brightness & settings” in Systems → Permissions & startup → Phone Access."
        val cr = context.contentResolver
        return if (percent == null) {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
            "Brightness set to automatic."
        } else {
            val p = percent.coerceIn(1, 100)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            // the slider is roughly logarithmic: square the fraction so 50% looks like half
            val v = (255 * (p / 100.0) * (p / 100.0)).toInt().coerceIn(1, 255)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, v)
            "Brightness set to $p%."
        }
    }

    fun dnd(context: Context, on: Boolean): String {
        if (!canDnd(context)) return "NO ACCESS: Do Not Disturb control is off — grant it in Systems → Permissions & startup → Phone Access."
        context.getSystemService(NotificationManager::class.java).setInterruptionFilter(
            if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        return if (on) "Do Not Disturb on (priority only — starred contacts and alarms still get through)." else "Do Not Disturb off."
    }

    // ---------------------------------------------------------------- routines

    suspend fun run(context: Context, name: String): String {
        val out = mutableListOf<String>()
        fun tryDo(block: () -> String) { out += runCatching(block).getOrElse { "⚠ ${it.message}" } }
        when (name.trim().lowercase()) {
            "night", "sleep", "bed", "bedtime" -> {
                AutoPrefs.setDriving(context, false)
                tryDo { brightness(context, 8) }
                tryDo { dnd(context, true) }
                val wake = Reminders.nextAt(AutoPrefs.wakeTime(context))
                val minutes = ((wake - System.currentTimeMillis()) / 60_000L).toInt().coerceIn(1, 24 * 60)
                if (SpartanApp.instance.settings.current().voice.wakeWord) out += Listening.stop(context, minutes)
                out.add(0, "Night mode on.")
            }
            "wake", "wake-up", "wakeup", "morning" -> {
                tryDo { dnd(context, false) }
                tryDo { brightness(context, null) }
                out.add(0, "Good morning — wake-up routine done.")
                if (AutoPrefs.briefingOn(context)) BriefingWorker.runNow(context)
            }
            "drive", "driving", "car" -> {
                AutoPrefs.setDriving(context, true)
                tryDo { dnd(context, false) }
                tryDo { brightness(context, 100) }
                out.add(0, "Drive mode on: I'll read new messages aloud. Say “normal mode” when you arrive.")
            }
            "normal", "off", "stop", "day" -> {
                AutoPrefs.setDriving(context, false)
                tryDo { dnd(context, false) }
                tryDo { brightness(context, null) }
                out.add(0, "Back to normal.")
            }
            else -> return "Unknown routine \"$name\". Routines: night, wake, drive, normal."
        }
        return out.joinToString(" ")
    }

    /** Sets the daily alarms for the Night and Wake-up routines. */
    fun schedule(context: Context) {
        val am = context.getSystemService(android.app.AlarmManager::class.java)
        val night = pi(context, AutoReceiver.ACTION_NIGHT, 9101)
        val wake = pi(context, AutoReceiver.ACTION_WAKE, 9102)
        am.cancel(night); am.cancel(wake)
        if (AutoPrefs.nightOn(context)) Alarms.exact(context, Reminders.nextAt(AutoPrefs.nightTime(context)), night)
        if (AutoPrefs.nightOn(context) || AutoPrefs.briefingOn(context)) Alarms.exact(context, Reminders.nextAt(AutoPrefs.wakeTime(context)), wake)
    }

    private fun pi(context: Context, action: String, code: Int) = PendingIntent.getBroadcast(
        context, code, Intent(context, AutoReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Reads out something the user set to be read at this time, like the briefing. Null when it was heard, otherwise why it wasn't.
     * [briefing]: the user wants the morning and news briefings heard on silent too, and with the volume at zero. */
    suspend fun readOut(text: String, p: Persona = Persona.CORTANA, briefing: Boolean = false): String? {
        val app = SpartanApp.instance
        val why = try {
            val am = app.getSystemService(android.media.AudioManager::class.java)
            val nm = app.getSystemService(NotificationManager::class.java)
            // never over a phone call, or a conversation with Cortana or Chief
            fun talking() = am.mode != android.media.AudioManager.MODE_NORMAL
            if (talking()) kotlinx.coroutines.withTimeoutOrNull(90_000) { while (talking()) kotlinx.coroutines.delay(2_000) }
            if (talking()) "you were on a call."
            else if (!briefing && Pocket.quietNow(app)) "your phone was on silent."
            else if (!briefing && Pocket.mute(app)) { Pocket.vibrate(app); "the phone's media volume is at zero, so it buzzed instead." }
            else if (!Pocket.maySpeak(app, asked = true)) "the phone seemed to be in a pocket or bag, so it vibrated instead."
            else {
                val before = app.voice.played
                suspend fun read() = WakeWord.pausedWhile { app.voice.speak(p, text, app.settings.current().voice) }
                if (briefing) com.masterchief.v2.voice.Loud.answering(app) { read() } else read()
                when {
                    app.voice.played == before -> "the voice didn't start."
                    nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE -> "Do Not Disturb is set to total silence."
                    else -> null
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { "the voice stopped with an error (${e.message ?: e.javaClass.simpleName})." }
        AutoPrefs.setReadOut(app, why ?: "read aloud")
        return why
    }

    /**
     * A reminder the user called urgent: always a vibration, and spoken as well unless the phone is in a pocket or bag. During a
     * phone call or a live conversation it only vibrates, and is spoken within a minute of the end ([tries]: minutes waited, two hours at most).
     */
    suspend fun urgent(c: Context, id: Long, text: String, tries: Int, note: Int) {
        if (c.getSystemService(android.media.AudioManager::class.java).mode != android.media.AudioManager.MODE_NORMAL) {
            if (tries == 0) Pocket.buzz(c, PocketRules.Buzz.LONG)
            if (tries < 120) Alarms.exact(c, System.currentTimeMillis() + 60_000, PendingIntent.getBroadcast(
                c, (id % Int.MAX_VALUE).toInt(),
                Intent(c, AutoReceiver::class.java).setAction(AutoReceiver.ACTION_URGENT).putExtra("id", id).putExtra("text", text).putExtra("tries", tries + 1),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ))
            return
        }
        if (Pocket.tell(c, PocketRules.Weight.URGENT, note)) speak("Urgent reminder. $text")
    }

    /** Speaks a line nobody asked for, in Cortana's voice. In a pocket or on silent it's a buzz instead, or nothing ([Pocket]). */
    internal suspend fun say(text: String, what: PocketRules.Weight = PocketRules.Weight.REMINDER, note: Int = 0) {
        if (Pocket.tell(SpartanApp.instance, what, note)) speak(text)
    }

    private suspend fun speak(text: String) {
        val app = SpartanApp.instance
        runCatching { WakeWord.pausedWhile { app.voice.speak(Persona.CORTANA, text, app.settings.current().voice) } }
    }
}
