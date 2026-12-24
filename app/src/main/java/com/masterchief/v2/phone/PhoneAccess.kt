package com.masterchief.v2.phone

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Each kind of phone data Spartan OS can read, and how to grant it. */
enum class Capability(val label: String, val description: String, val permissions: List<String>) {
    NOTIFICATIONS("Notifications", "Read and summarise incoming notifications (WhatsApp, email, bank alerts…)", emptyList()),
    SMS("Text messages", "Read SMS, e.g. bank debit/credit alerts and messages from people", listOf(Manifest.permission.READ_SMS)),
    SEND_SMS("Send texts", "Send an SMS for you in the background, only after you've heard it and said yes", listOf(Manifest.permission.SEND_SMS)),
    CALENDAR("Calendar", "See your schedule and upcoming events", listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)),
    CONTACTS("Contacts", "Know who people are by name", listOf(Manifest.permission.READ_CONTACTS)),
    CALL_LOG("Call log", "Recent and missed calls", listOf(Manifest.permission.READ_CALL_LOG)),
    FILES("All files", "Find and read your documents and photos; needed for duplicate cleanup later", emptyList()),
    PHOTO_PLACES("Photo places", "Know where photos were taken, e.g. “photos from Lagos”", listOf(Manifest.permission.ACCESS_MEDIA_LOCATION)),
    USAGE("App usage", "Learn your routines from which apps you use and when", emptyList()),
    SCREEN("Screen control", "Read your screen and let Master Chief tap, type and scroll in apps for you (Accessibility)", emptyList()),
    SYSTEM_SETTINGS("Brightness & settings", "Change screen brightness for routines (Night, Drive) and on request", emptyList()),
    DND("Do Not Disturb", "Turn Do Not Disturb on and off for Night mode and on request", emptyList()),
    BACKGROUND("Run in background", "Stop the phone's battery saver from killing reminders, clean-up and the briefing (important on OPPO)", emptyList());

    fun granted(context: Context): Boolean = when (this) {
        NOTIFICATIONS -> NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        FILES -> Environment.isExternalStorageManager()
        USAGE -> com.masterchief.v2.memory.Habits.usageGranted(context)
        SCREEN -> com.masterchief.v2.screen.ScreenControl.instance != null || run {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            enabled.contains(context.packageName + "/")
        }
        SYSTEM_SETTINGS -> Settings.System.canWrite(context)
        DND -> context.getSystemService(android.app.NotificationManager::class.java).isNotificationPolicyAccessGranted
        BACKGROUND -> context.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        else -> permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    /** Settings screen for special accesses (null = use the runtime permission dialog). */
    fun settingsIntent(context: Context): Intent? = when (this) {
        NOTIFICATIONS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(context, SpartanNotificationListener::class.java).flattenToString()
            )
        FILES -> Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
        USAGE -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}"))
        SCREEN -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        SYSTEM_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
        DND -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        BACKGROUND -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        else -> null
    }

    companion object {
        fun appInfoIntent(context: Context) =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }
}
