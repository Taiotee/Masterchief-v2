package com.masterchief.v2.extras

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Environment
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import com.masterchief.v2.ai.Http
import com.masterchief.v2.conversation.Persona
import com.masterchief.v2.phone.NotificationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Speech-to-text for voice notes and recordings, with Gemini (the user's key). */
object Audio {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    private fun mime(f: File) = when (f.extension.lowercase()) {
        "opus", "ogg", "oga" -> "audio/ogg"
        "mp3" -> "audio/mp3"
        "wav" -> "audio/wav"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "m4a", "mp4" -> "audio/mp4"
        "amr" -> "audio/amr"
        else -> "audio/ogg"
    }

    /** The best general Gemini model for listening (cached for a week). */
    private suspend fun model(c: Context, key: String): String? {
        val p = c.getSharedPreferences("audio", 0)
        p.getString("model", null)?.let { if (System.currentTimeMillis() - p.getLong("t", 0) < 7 * 86_400_000L) return it }
        val names = runCatching {
            Http.get("$BASE/models?pageSize=1000", mapOf("x-goog-api-key" to key)).jsonObject["models"]!!.jsonArray.mapNotNull {
                (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull?.removePrefix("models/")
            }
        }.getOrNull() ?: return null
        fun ver(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val pick = names.filter { it.startsWith("gemini") && it.contains("flash") && listOf("tts", "image", "live", "audio", "embedding", "thinking").none { x -> it.contains(x) } }
            .sortedWith(compareByDescending<String> { ver(it) }.thenBy { it.contains("preview") || it.contains("exp") }.thenBy { it.contains("lite") })
            .firstOrNull() ?: return null
        p.edit().putString("model", pick).putLong("t", System.currentTimeMillis()).apply()
        return pick
    }

    /**
     * Live conversation: a word-for-word transcript of one short spoken request (16 kHz WAV), fast — no summary,
     * no "thinking". Null when there's no Gemini key or it fails (the caller falls back); "" when nothing was said.
     */
    suspend fun hear(c: Context, wav: ByteArray, lastReply: String): String? {
        val key = SpartanApp.instance.settings.current().geminiKey
        if (key.isBlank()) return null
        val m = model(c, key) ?: return null
        val p = c.getSharedPreferences("audio", 0)
        val b64 = Base64.encodeToString(wav, Base64.NO_WRAP)
        val prompt = "This is someone talking to their phone assistant (called Cortana or Master Chief). " +
            "Write down exactly what they say, word for word, in the language they speak (English, Nigerian Pidgin, Yoruba…). " +
            "They may speak softly, change their mind or correct themselves mid-sentence: keep all of it as said. " +
            "Output only their words: no quotes, labels, notes or translation. " +
            "The assistant's own voice may be faintly audible at the very start: leave it out. " +
            "If there is no clear speech, output exactly: [none]" +
            (if (lastReply.isNotBlank()) "\nFor context, the assistant had just said: \"${lastReply.takeLast(300).replace("\"", "'")}\"" else "")
        fun body(noThink: Boolean) = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("inline_data", buildJsonObject { put("mime_type", "audio/wav"); put("data", b64) }) })
                        add(buildJsonObject { put("text", prompt) })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0)
                put("maxOutputTokens", 1024)
                if (noThink) put("thinkingConfig", buildJsonObject { put("thinkingBudget", 0) })
            })
        }
        suspend fun ask(noThink: Boolean) =
            Http.post("$BASE/models/$m:generateContent", body(noThink), mapOf("x-goog-api-key" to key)).jsonObject
        val noThink = p.getBoolean("hearNoThink", true)
        val r = runCatching { ask(noThink) }.recoverCatching { e ->
            // some models can't switch thinking off; remember that and ask normally
            if (noThink && (e.message ?: "").contains("think", ignoreCase = true)) {
                p.edit().putBoolean("hearNoThink", false).apply(); ask(false)
            } else throw e
        }.getOrNull() ?: return null
        val text = r["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
            ?.mapNotNull { (it.jsonObject["text"] as? JsonPrimitive)?.contentOrNull }?.joinToString(" ")?.trim() ?: return null
        val clean = text.replace(Regex("\\s+"), " ").trim().trim('"', '“', '”').trim()
        return if (clean.isBlank() || clean.contains("[none]", ignoreCase = true) && clean.length < 12) "" else clean
    }

    /** Transcript + summary + to-dos for one audio file. */
    suspend fun transcribe(c: Context, f: File, context: String = ""): String {
        val key = SpartanApp.instance.settings.current().geminiKey
        if (key.isBlank()) return "Transcription needs a Gemini API key (Systems → AI Core)."
        if (!f.isFile) return "Audio file not found: ${f.path}"
        if (f.length() > 18L * 1024 * 1024) return "That recording is too long to transcribe in one go (over 18 MB)."
        val m = model(c, key) ?: return "Couldn't find a Gemini model to listen with."
        val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        val body = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("inline_data", buildJsonObject { put("mime_type", mime(f)); put("data", b64) }) })
                        add(buildJsonObject {
                            put("text", "Transcribe this audio accurately in its original language (Nigerian Pidgin, Yoruba, etc. included; " +
                                "add an English translation if it isn't English). Mark speakers if there are several. Then:\n" +
                                "SUMMARY: 1–3 lines.\nTO-DO: dates, promises and tasks mentioned, as a short list (or 'none').\n$context")
                        })
                    })
                })
            })
        }
        val r = runCatching { Http.post("$BASE/models/$m:generateContent", body, mapOf("x-goog-api-key" to key)).jsonObject }
            .getOrElse { return "Transcription failed: ${it.message}" }
        val text = r["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
            ?.mapNotNull { (it.jsonObject["text"] as? JsonPrimitive)?.contentOrNull }?.joinToString("\n")?.trim()
        if (text.isNullOrBlank()) return "No speech could be made out in that audio."
        Medals.award(c, "field_notes")
        return text
    }

    // ---------------------------------------------------------------- WhatsApp voice notes

    private val noteDirs = listOf(
        "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes",
        "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes",
        "WhatsApp/Media/WhatsApp Voice Notes",
        "Android/media/org.telegram.messenger/Telegram/Telegram Audio",
        "Telegram/Telegram Audio",
    )

    fun voiceNotes(limit: Int): List<File> {
        val root = Environment.getExternalStorageDirectory()
        return noteDirs.map { File(root, it) }.filter { it.isDirectory }
            .flatMap { d -> d.walkTopDown().maxDepth(3).filter { it.isFile && it.length() > 1000 && it.extension.lowercase() in setOf("opus", "ogg", "oga", "m4a", "mp3") }.toList() }
            .sortedByDescending { it.lastModified() }.take(limit)
    }

    /** Who probably sent a voice note: the chat notification that arrived around the same time. */
    private fun senderOf(f: File): String? = NotificationStore.items.value.firstOrNull { n ->
        kotlin.math.abs(n.time - f.lastModified()) < 3 * 60_000L && Regex("voice message|audio|🎤|ptt", RegexOption.IGNORE_CASE).containsMatchIn(n.text + " " + n.title)
    }?.let { "${it.title} (${it.app})" }

    suspend fun transcribeVoiceNotes(c: Context, count: Int, from: String?): String {
        if (!com.masterchief.v2.phone.Capability.FILES.granted(c)) return "NO ACCESS: voice notes need All-files access (Systems → Phone Access)."
        var notes = voiceNotes(30)
        if (!from.isNullOrBlank()) notes = notes.filter { senderOf(it)?.contains(from, true) == true }
        if (notes.isEmpty()) return if (from.isNullOrBlank()) "No voice notes found on the phone." else "No recent voice notes matched “$from”."
        val fmt = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault())
        val out = StringBuilder()
        for (f in notes.take(count.coerceIn(1, 5))) {
            out.append("VOICE NOTE — ${fmt.format(Date(f.lastModified()))}${senderOf(f)?.let { " from $it" } ?: ""} (${f.length() / 1024} KB)\n")
            out.append(transcribe(c, f)).append("\n\n")
        }
        return out.toString().trim()
    }
}

/** Meeting / lecture / idea recorder: records in the background, then transcribes, summarises and lists to-dos. */
class RecorderService : Service() {

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var title = "Recording"
    private var started = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> stopAndTranscribe()
            else -> start(intent?.getStringExtra(TITLE) ?: "Recording")
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Recorder", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, RecorderService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CH).setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("● Recording: $title").setContentText(text).setOngoing(true)
            .addAction(0, "Stop & transcribe", stop).setUsesChronometer(true).setWhen(started).build()
    }

    private fun start(t: String) {
        if (recorder != null) return
        title = t; started = System.currentTimeMillis()
        startForeground(ID, notification("Tap Stop when you're done — Cortana will transcribe and summarise it."), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "SpartanOS/Recordings").apply { mkdirs() }
        val name = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date()) + " " + t.replace(Regex("[^A-Za-z0-9 _-]"), "").take(40)
        val f = File(dir, "$name.aac").takeIf { dir.canWrite() } ?: File(filesDir, "$name.aac")
        file = f
        recorder = runCatching {
            MediaRecorder(this).apply {
                setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16000); setAudioEncodingBitRate(32000); setAudioChannels(1)
                setMaxDuration(70 * 60_000)
                setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) stopAndTranscribe() }
                setOutputFile(f.path)
                prepare(); start()
            }
        }.getOrNull()
        active = recorder != null
        if (recorder == null) { stopSelf(); return }
    }

    private fun stopAndTranscribe() {
        val r = recorder ?: run { stopSelf(); return }
        runCatching { r.stop() }; r.release(); recorder = null; active = false
        val f = file ?: return
        val minutes = (System.currentTimeMillis() - started) / 60_000
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        val ctx = applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val text = Audio.transcribe(ctx, f, "This is a recording titled “$title” (${minutes} min).")
            runCatching { File(f.parentFile, f.nameWithoutExtension + ".txt").writeText("$title\n${Date()}\n\n$text") }
            runCatching { SpartanApp.instance.conversation.note(Persona.CORTANA, "🎙 RECORDING — $title (${minutes} min)\n$text") }
            com.masterchief.v2.finance.MoneyWatch.notify(
                ctx, "🎙 $title — transcript ready", text.substringAfter("SUMMARY:", text).take(300).trim(), 54000,
                com.masterchief.v2.sound.Sfx.DONE, ask = "Go over my recording “$title”: key points and to-dos.",
                channel = "recorder_done", channelName = "Recordings",
            )
        }
    }

    override fun onDestroy() {
        recorder?.let { runCatching { it.stop() }; it.release() }
        recorder = null; active = false
        super.onDestroy()
    }

    companion object {
        private const val CH = "recorder"
        private const val ID = 54001
        const val STOP = "stop"
        const val TITLE = "title"
        @Volatile var active = false
            private set

        fun start(c: Context, title: String): String {
            if (active) return "Already recording."
            if (androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                return "Microphone permission is off for Spartan OS."
            return runCatching {
                c.startForegroundService(Intent(c, RecorderService::class.java).putExtra(TITLE, title))
                "Recording “$title”. Say “stop recording” or tap Stop in the notification; I'll transcribe it, summarise it and list the to-dos."
            }.getOrElse { "Couldn't start recording from the background — open Spartan OS and try again." }
        }

        fun stop(c: Context): String {
            if (!active) return "Nothing is being recorded."
            c.startService(Intent(c, RecorderService::class.java).setAction(STOP))
            return "Stopped. Transcribing now — the transcript, summary and to-dos will appear in Cortana's chat in a minute or two."
        }
    }
}
