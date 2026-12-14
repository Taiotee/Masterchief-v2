package com.masterchief.v2.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.masterchief.v2.MainActivity
import com.masterchief.v2.R
import com.masterchief.v2.auto.Reminders
import com.masterchief.v2.finance.Market
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Home-screen widget: talk to Cortana or Master Chief in one tap, the SOL price and the next reminder. */
class SpartanWidget : AppWidgetProvider() {

    override fun onUpdate(c: Context, mgr: AppWidgetManager, ids: IntArray) = ids.forEach { mgr.updateAppWidget(it, views(c)) }

    companion object {
        private const val PREFS = "widget"

        /** Called by the finance worker with fresh prices. */
        suspend fun refresh(c: Context) {
            runCatching {
                val q = Market.quotes(c, listOf(Market.SOL))[Market.SOL.id]
                if (q != null) c.getSharedPreferences(PREFS, 0).edit()
                    .putString("sol", "SOL ${Market.usd(q.price)}  ${Market.pct(q.ch24h)}").putBoolean("up", (q.ch24h ?: 0.0) >= 0).apply()
            }
            update(c)
        }

        fun update(c: Context) {
            val mgr = AppWidgetManager.getInstance(c)
            val ids = mgr.getAppWidgetIds(ComponentName(c, SpartanWidget::class.java))
            if (ids.isNotEmpty()) ids.forEach { mgr.updateAppWidget(it, views(c)) }
        }

        private fun open(c: Context, persona: String, listen: Boolean, code: Int) = PendingIntent.getActivity(
            c, code,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN, persona).putExtra(MainActivity.EXTRA_LISTEN, listen),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun views(c: Context): RemoteViews {
            val p = c.getSharedPreferences(PREFS, 0)
            val next = runCatching { Reminders.all(c).filter { it.at > System.currentTimeMillis() }.minByOrNull { it.at } }.getOrNull()
            val nextText = next?.let { "⏰ " + SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(it.at)) + " · " + it.text.take(40) } ?: "No reminders"
            return RemoteViews(c.packageName, R.layout.widget_spartan).apply {
                setTextViewText(R.id.w_market, p.getString("sol", "SOL —"))
                setTextColor(R.id.w_market, if (p.getBoolean("up", true)) 0xFF5BE3A1.toInt() else 0xFFFF6B6B.toInt())
                setTextViewText(R.id.w_next, nextText)
                setOnClickPendingIntent(R.id.w_cortana, open(c, MainActivity.OPEN_CORTANA, true, 7101))
                setOnClickPendingIntent(R.id.w_chief, open(c, MainActivity.OPEN_CHIEF, true, 7102))
                setOnClickPendingIntent(R.id.w_title, open(c, MainActivity.OPEN_CORTANA, false, 7103))
            }
        }
    }
}
