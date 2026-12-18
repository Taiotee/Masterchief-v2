package com.masterchief.v2.finance

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.masterchief.v2.phone.Capability
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Every 15 minutes: price alerts and watched wallets. Hourly: news early warnings. Every 6 hours: new bank
 * alerts from SMS. Sunday evening: the weekly money review.
 */
class FinanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val c = applicationContext
        runCatching { com.masterchief.v2.auto.Presence.ensure(c, "background job") }
        runCatching { com.masterchief.v2.auto.ScreenAccess.watch(c) }
        runCatching { com.masterchief.v2.voice.LiveTalk.checkPhoneControl(c) }
        runCatching { PriceAlerts.check(c) }
        runCatching { SolWallet.check(c) }
        runCatching { Market.earlyWarnings(c) }
        val p = c.getSharedPreferences("finance", 0)
        if (Capability.SMS.granted(c) && System.currentTimeMillis() - p.getLong("sms_auto", 0) > 6 * 3_600_000L) {
            p.edit().putLong("sms_auto", System.currentTimeMillis()).apply()
            runCatching { Ledger.scanSms(c) }
        }
        if (MoneyWatch.weeklyDue(c)) runCatching { MoneyWatch.weekly(c, deliver = true) }
        runCatching { com.masterchief.v2.extras.Wellbeing.sampleSteps(c) }
        if (com.masterchief.v2.extras.Wellbeing.debriefDue(c)) runCatching { com.masterchief.v2.extras.Wellbeing.debrief(c, deliver = true) }
        runCatching { com.masterchief.v2.widget.SpartanWidget.refresh(c) }
        runCatching { com.masterchief.v2.auto.NotificationTidy.ensureListener(c) }
        runCatching { com.masterchief.v2.auto.CleanupWorker.catchUp(c) }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<FinanceWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("finance_periodic", ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun runNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("finance_now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<FinanceWorker>().build())
        }
    }
}

/** Draws a price chart as a picture, in the HUD style, so Cortana can show it in the chat. */
object ChartImage {

    fun render(c: Context, coin: Market.Coin, points: List<Pair<Long, Double>>, range: String): String? {
        if (points.size < 2) return null
        val w = 1200; val h = 700
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(0xFF03070B.toInt())
        val first = points.first().second; val last = points.last().second
        val up = last >= first
        val lineColor = if (up) 0xFF52F2A8.toInt() else 0xFFFF4D5E.toInt()
        val min = points.minOf { it.second }; val max = points.maxOf { it.second }
        val span = (max - min).takeIf { it > 0 } ?: 1.0
        val left = 40f; val right = w - 170f; val top = 150f; val bottom = h - 70f
        val t0 = points.first().first; val t1 = points.last().first
        fun x(t: Long) = left + (t - t0).toFloat() / (t1 - t0).coerceAtLeast(1) * (right - left)
        fun y(v: Double) = (bottom - (v - min) / span * (bottom - top)).toFloat()

        val grid = Paint().apply { color = 0x334FD8FF; strokeWidth = 1.5f; pathEffect = DashPathEffect(floatArrayOf(6f, 10f), 0f) }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF7FA3B5.toInt(); textSize = 26f; typeface = Typeface.MONOSPACE }
        for (i in 0..4) {
            val v = min + span * i / 4
            val yy = y(v)
            cv.drawLine(left, yy, right, yy, grid)
            cv.drawText(Market.usd(v), right + 12f, yy + 9f, label)
        }
        val path = Path()
        points.forEachIndexed { i, (t, v) -> if (i == 0) path.moveTo(x(t), y(v)) else path.lineTo(x(t), y(v)) }
        val fill = Path(path).apply { lineTo(x(t1), bottom); lineTo(x(t0), bottom); close() }
        cv.drawPath(fill, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, top, 0f, bottom, (lineColor and 0x00FFFFFF) or 0x55000000, lineColor and 0x00FFFFFF, Shader.TileMode.CLAMP)
        })
        cv.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor and 0x00FFFFFF or 0x44000000; strokeWidth = 12f; style = Paint.Style.STROKE })
        cv.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor; strokeWidth = 4f; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND })
        cv.drawCircle(x(t1), y(last), 9f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor })

        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD9F4FF.toInt(); textSize = 46f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
        cv.drawText("${coin.symbol}  ${Market.usd(last)}", left, 70f, title)
        val ch = (last - first) / first * 100
        cv.drawText("${Market.pct(ch)}  ·  $range  ·  high ${Market.usd(max)}  low ${Market.usd(min)}", left, 115f,
            Paint(label).apply { color = lineColor; textSize = 30f })
        val fmt = SimpleDateFormat(if (t1 - t0 <= 2 * 86_400_000L) "HH:mm" else "d MMM", Locale.getDefault())
        listOf(t0, (t0 + t1) / 2, t1).forEachIndexed { i, t ->
            val s = fmt.format(Date(t))
            val tx = when (i) { 0 -> left; 1 -> (left + right) / 2 - label.measureText(s) / 2; else -> right - label.measureText(s) }
            cv.drawText(s, tx, h - 28f, label)
        }
        cv.drawText("SPARTAN OS · MARKETS", w - 360f, 40f, Paint(label).apply { color = 0x664FD8FF; textSize = 22f })

        val dir = File(c.filesDir, "shared/charts").apply { mkdirs() }
        dir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(20)?.forEach { it.delete() }
        val f = File(dir, "${coin.symbol.lowercase()}-${range.lowercase().replace(' ', '-')}-${System.currentTimeMillis() / 1000}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f.absolutePath
    }
}
