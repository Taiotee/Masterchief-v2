package com.masterchief.v2.phone

import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo

/** Every app on the phone: list and open. */
object Apps {

    data class App(val label: String, val pkg: String)

    @Suppress("DEPRECATION")
    fun all(context: Context): List<App> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0)
            .map { r: ResolveInfo -> App(r.loadLabel(pm).toString(), r.activityInfo.packageName) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    fun list(context: Context, query: String?): String {
        val apps = all(context).filter { query.isNullOrBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }
        if (apps.isEmpty()) return "No installed app matches \"$query\"."
        return "${apps.size} apps: " + apps.joinToString(", ") { it.label }
    }

    fun find(context: Context, name: String): App? {
        val apps = all(context)
        val q = name.trim()
        return apps.firstOrNull { it.label.equals(q, true) || it.pkg.equals(q, true) }
            ?: apps.firstOrNull { it.label.startsWith(q, true) }
            ?: apps.firstOrNull { it.label.contains(q, true) || it.pkg.contains(q, true) }
    }

    fun open(context: Context, name: String): String {
        val app = find(context, name) ?: return "No installed app called \"$name\"."
        val intent = context.packageManager.getLaunchIntentForPackage(app.pkg) ?: return "${app.label} can't be opened directly."
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
            "Opened ${app.label}."
        } catch (e: Exception) {
            "Couldn't open ${app.label}: ${e.message}"
        }
    }
}
