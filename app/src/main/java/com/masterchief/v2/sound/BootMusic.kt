package com.masterchief.v2.sound

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import com.masterchief.v2.R
import com.masterchief.v2.SpartanApp
import java.io.File

/** What plays while Spartan OS boots: the Spartan theme, the classic chime, the user's own track, or nothing. */
object BootMusic {

    enum class Mode(val label: String) { THEME("Spartan theme"), CLASSIC("Classic chime"), CUSTOM("My track"), OFF("Silent") }

    private const val PREFS = "boot_music"
    private var player: MediaPlayer? = null
    private val main = Handler(Looper.getMainLooper())

    fun mode(c: Context): Mode = runCatching { Mode.valueOf(c.getSharedPreferences(PREFS, 0).getString("mode", Mode.THEME.name)!!) }.getOrDefault(Mode.THEME)
    fun setMode(c: Context, m: Mode) = c.getSharedPreferences(PREFS, 0).edit().putString("mode", m.name).apply()
    fun trackName(c: Context) = c.getSharedPreferences(PREFS, 0).getString("name", "").orEmpty()
    private fun file(c: Context) = File(c.filesDir, "boot_track")
    fun hasTrack(c: Context) = file(c).let { it.exists() && it.length() > 0 }

    /** Copies a track the user picked (kept privately in the app; only the first ~15 s is played). */
    fun setTrack(c: Context, uri: Uri): Boolean = runCatching {
        var name = "Your track"
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0)?.let { n -> name = n } }
        c.contentResolver.openInputStream(uri)?.use { input -> file(c).outputStream().use { input.copyTo(it) } }
        c.getSharedPreferences(PREFS, 0).edit().putString("name", name).putString("mode", Mode.CUSTOM.name).apply()
        hasTrack(c)
    }.getOrDefault(false)

    /** Plays the boot music (respects the Sound effects switch). */
    fun play(c: Context, force: Mode? = null) {
        val app = SpartanApp.instance
        if (!app.sounds.enabled) return
        stop()
        when (force ?: mode(c)) {
            Mode.THEME -> playTheme(c)
            Mode.CLASSIC -> app.sounds.play(Sfx.BOOT)
            Mode.CUSTOM -> if (hasTrack(c)) playTrack(c) else playTheme(c)
            Mode.OFF -> Unit
        }
    }

    private fun playTheme(c: Context) = start(c, null)
    private fun playTrack(c: Context) = start(c, file(c))

    private fun start(c: Context, track: File?) {
        val mp = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                if (track != null) setDataSource(track.absolutePath)
                else c.resources.openRawResourceFd(R.raw.sfx_boot_theme).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                prepare()
                setVolume(0.9f, 0.9f)
                start()
            }
        }.getOrNull() ?: return
        player = mp
        // play the opening, then fade out over 2 seconds
        val fadeAt = 12_000L
        for (i in 0..20) {
            main.postDelayed({ if (player === mp) runCatching { val v = 0.9f * (1 - i / 20f); mp.setVolume(v, v) } }, fadeAt + i * 100L)
        }
        main.postDelayed({ if (player === mp) stop() }, fadeAt + 2_200L)
        mp.setOnCompletionListener { if (player === it) stop() }
    }

    fun stop() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
    }
}
