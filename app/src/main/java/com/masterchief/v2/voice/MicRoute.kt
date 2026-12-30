package com.masterchief.v2.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The microphone for voice conversations: the phone's own (the default), or Bluetooth earbuds if the user chose them.
 * The earbuds' mic is only switched on while a conversation runs, because it lowers their music quality and drains
 * them. The wake word always stays on the phone's mic and doesn't use this.
 *
 * [now] is what Android reports is really being recorded from, not what was asked for.
 */
object MicRoute {
    const val PHONE = "phone"
    const val BLUETOOTH = "bluetooth"
    const val AUTO = "auto"

    private val main = Handler(Looper.getMainLooper())
    private val _now = MutableStateFlow("")
    /** The microphone in use, by name; "" when nothing is listening. */
    val now: StateFlow<String> = _now

    @Volatile private var device: AudioDeviceInfo? = null
    @Volatile private var recording: AudioRecord? = null
    private var undo: (() -> Unit)? = null

    private const val BT = " (Bluetooth)"
    /** The earbuds whose mic is really being recorded from, by name; null = the phone's or another mic. */
    fun earbuds(): String? = _now.value.let { n -> if (n.isBlank()) device?.let { name(it) } else if (n.endsWith(BT)) n.removeSuffix(BT) else null }

    fun line(): String = _now.value.let { if (it.isBlank()) "" else "Listening through: $it" }

    private fun audio(c: Context) = c.applicationContext.getSystemService(AudioManager::class.java)
    private fun isBluetooth(d: AudioDeviceInfo?) =
        d != null && (d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && d.type == AudioDeviceInfo.TYPE_BLE_HEADSET))
    private fun name(d: AudioDeviceInfo) = d.productName?.toString()?.trim().orEmpty().ifBlank { "Bluetooth" }

    @RequiresApi(31)
    private fun mics(am: AudioManager) = am.availableCommunicationDevices.filter { isBluetooth(it) }

    /** Connected Bluetooth devices with a microphone Android can use, by name. */
    fun connected(c: Context): List<String> =
        if (Build.VERSION.SDK_INT < 31) emptyList() else runCatching { mics(audio(c)).map { name(it) }.distinct() }.getOrDefault(emptyList())

    /**
     * Call before a conversation opens the microphone, and [stop] when it's over. Returns something to tell the user
     * if the Bluetooth mic was wanted but can't be used (the phone's mic is used then). [onLost] is called, on the
     * main thread, if it drops out during the conversation. [keep]: the phone's mic listens until then, so what the user already says isn't
     * lost; see [chimeNow] and [takeLead].
     */
    suspend fun start(context: Context, choice: String, keep: Boolean = false, onLost: (String) -> Unit): String? {
        stop(context)
        if (choice == PHONE) return null
        if (Build.VERSION.SDK_INT < 31) return "Bluetooth mics need Android 12 or newer, so I'm using the phone's."
        return try {
            connect(context.applicationContext, choice, keep, onLost)
        } catch (e: kotlinx.coroutines.CancellationException) {
            stop(context); throw e
        } catch (e: Exception) {
            stop(context); "The Bluetooth mic didn't start, so I'm using the phone's."
        }
    }

    @RequiresApi(31)
    private suspend fun connect(c: Context, choice: String, keep: Boolean, onLost: (String) -> Unit): String? {
        val am = audio(c)
        if (am.mode != AudioManager.MODE_NORMAL) return "A call is using the audio, so I'm using the phone's mic."
        val found = mics(am)
        val music = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }.map { name(it) }.toSet()
        val pick = MicPick.pick(choice, found.map { MicPick.Dev(it.id, name(it)) }, music)
        val dev = found.firstOrNull { it.id == pick?.id }
            ?: return if (choice == BLUETOOTH) "No Bluetooth mic is connected, so I'm using the phone's." else null
        suspend fun open() = withContext(Dispatchers.IO) { am.setCommunicationDevice(dev) } && withTimeoutOrNull(4_000) {
            while (am.communicationDevice?.id != dev.id || !linkUp(c, am, dev)) delay(80)
            true
        } == true
        val prefs = c.getSharedPreferences("mic_route", 0)
        val alone = "alone_" + name(dev)                 // these earbuds only connect while the phone's mic is free
        if (keep && !prefs.getBoolean(alone, false)) lead = Lead.open(c)
        var on = open()
        if (!on && lead != null) {
            dropLead(); am.clearCommunicationDevice(); delay(300)
            on = open()
            if (on) prefs.edit().putBoolean(alone, true).apply()
        }
        if (!on) {
            am.clearCommunicationDevice()
            return "${name(dev)}'s mic didn't answer, so I'm using the phone's."
        }
        device = dev
        fun lost() = main.post {
            if (device?.id != dev.id) return@post
            val ar = recording
            stop(c)
            if (ar != null) {                            // the recorder carries on, on the phone's mic
                recording = ar
                main.postDelayed({ if (recording === ar) started(ar) }, 700)
            }
            onLost("The Bluetooth mic dropped out, so I'm listening through the phone now.")
        }
        val changed = AudioManager.OnCommunicationDeviceChangedListener { if (!isBluetooth(it)) lost() }
        val removed = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(gone: Array<out AudioDeviceInfo>?) { if (gone.orEmpty().any { it.id == dev.id }) lost() }
        }
        am.addOnCommunicationDeviceChangedListener(c.mainExecutor, changed)
        am.registerAudioDeviceCallback(removed, main)
        undo = {
            runCatching { am.removeOnCommunicationDeviceChangedListener(changed) }
            runCatching { am.unregisterAudioDeviceCallback(removed) }
            runCatching { am.clearCommunicationDevice() }
        }
        return null
    }

    /** Is the voice link to the earbuds really open? It takes a second or so after asking. */
    @Suppress("DEPRECATION")
    private fun linkUp(c: Context, am: AudioManager, dev: AudioDeviceInfo): Boolean {
        if (dev.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO || am.isBluetoothScoOn) return true
        val s = c.registerReceiver(null, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        return s?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED
    }

    /** Back to normal: earbuds return to full music quality, everything uses the phone's mic. */
    fun stop(context: Context) {
        dropLead()
        val u = undo
        undo = null
        device = null
        runCatching { recording?.setPreferredDevice(null) }
        recording = null
        _now.value = ""
        u?.invoke()
    }

    /** Spartan's voice must go out over the same link, or it would be silent (or come from the phone) during a Bluetooth conversation. */
    fun usage(): Int = if (device != null) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT

    /** Points a conversation's recorder at the chosen mic and follows what it really uses. Call before it starts. */
    fun attach(context: Context, ar: AudioRecord) {
        recording = ar
        device?.let { d ->
            audio(context).getDevices(AudioManager.GET_DEVICES_INPUTS).filter { isBluetooth(it) }
                .let { l -> l.firstOrNull { it.type == d.type && name(it) == name(d) } ?: l.firstOrNull { it.type == d.type } }
                ?.let { runCatching { ar.setPreferredDevice(it) } }
        }
        runCatching { ar.addOnRoutingChangedListener(AudioRouting.OnRoutingChangedListener { r -> if (recording === ar) seen(r?.routedDevice) }, main) }
    }

    /** Call once it's recording. */
    fun started(ar: AudioRecord) { runCatching { seen(ar.routedDevice) } }

    private fun seen(d: AudioDeviceInfo?) {
        d ?: return
        _now.value = when {
            isBluetooth(d) -> name(d) + BT
            d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired headset"
            d.type == AudioDeviceInfo.TYPE_USB_HEADSET || d.type == AudioDeviceInfo.TYPE_USB_DEVICE -> "USB mic"
            else -> "phone"
        }
    }

    // ---------------------------------------------------------------- said while the earbuds were connecting

    @Volatile private var lead: Lead? = null
    /** Also before the phone's own speech service listens: it needs the microphone. */
    fun dropLead() { lead?.close(); lead = null }

    /** Time for the "go ahead" chime? Not if the user is already talking: then what they say is kept and nobody chimes over it. */
    fun chimeNow(): Boolean {
        val l = lead ?: return true
        if (VoiceRules.saidMeanwhile(l.levels()) != null) return false
        dropLead()
        return true
    }

    /** What the user said to the phone's mic while the earbuds were connecting (16 kHz), once; the caller opens the conversation's mic now. */
    fun takeLead(): ShortArray? {
        val l = lead ?: return null
        lead = null
        l.close()
        val from = VoiceRules.saidMeanwhile(l.levels()) ?: return null
        return l.sound(from)
    }

    /** The phone's own mic, for the few seconds that takes. */
    private class Lead(private val ar: AudioRecord) {
        private val pieces = ArrayList<ShortArray>()
        @Volatile private var going = true
        private val reader = Thread {
            while (going) {
                val b = ShortArray(800)
                var n = 0
                while (n < b.size && going) { val r = ar.read(b, n, b.size - n); if (r <= 0) { going = false; break }; n += r }
                if (n == b.size) synchronized(pieces) { if (pieces.size < 300) pieces += b }
            }
            runCatching { ar.stop() }
            ar.release()
        }
        fun close() { going = false; runCatching { reader.join(300) } }
        fun levels(): List<Float> = synchronized(pieces) { pieces.map { VoiceRules.rms(it) } }
        fun sound(from: Int): ShortArray = synchronized(pieces) { ShortArray((pieces.size - from) * 800) { pieces[from + it / 800][it % 800] } }

        companion object {
            @SuppressLint("MissingPermission")
            fun open(c: Context): Lead? = runCatching {
                val min = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val ar = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 32_000))
                if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); return@runCatching null }
                audio(c).getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.let { ar.setPreferredDevice(it) }
                ar.startRecording()
                Lead(ar).also { it.reader.start() }
            }.getOrNull()
        }
    }

    /** The phone's own speech service is recording, not Spartan: Android doesn't say which mic it uses. */
    fun byService() { _now.value = "the phone's speech service (it picks the mic)" }
}
