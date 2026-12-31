package com.masterchief.v2.phone

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Telephony
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Reads phone data on the device. Every function returns compact plain text meant for
 * the AI (or a clear "no permission" line), and never leaves the phone by itself.
 */
object PhoneData {

    private val dayTime = SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault())
    private val day = SimpleDateFormat("EEE d MMM", Locale.getDefault())
    private fun t(ms: Long) = dayTime.format(Date(ms))

    private fun Cursor.str(col: String): String = getColumnIndex(col).let { if (it >= 0) getString(it).orEmpty() else "" }
    private fun Cursor.long(col: String): Long = getColumnIndex(col).let { if (it >= 0) getLong(it) else 0L }
    private fun Cursor.int(col: String): Int = getColumnIndex(col).let { if (it >= 0) getInt(it) else 0 }

    private fun noAccess(c: Capability) =
        "NO ACCESS: ${c.label} permission is off. Tell the user to enable it in Spartan OS → Systems → Permissions & startup → Phone Access."

    // ---------------- notifications ----------------

    fun notifications(context: Context, limit: Int, app: String?, sinceHours: Int?): String {
        if (!Capability.NOTIFICATIONS.granted(context)) return noAccess(Capability.NOTIFICATIONS)
        NotificationStore.load(context)
        val since = sinceHours?.let { System.currentTimeMillis() - it * 3_600_000L } ?: 0L
        val list = NotificationStore.items.value
            .filter { it.time >= since }
            .filter { app.isNullOrBlank() || it.app.contains(app, true) || it.pkg.contains(app, true) }
            .take(limit.coerceIn(1, 100))
        if (list.isEmpty()) return "No matching notifications."
        return list.joinToString("\n") {
            val reply = if (!it.removed && QuickReply.canReply(QuickReply.ref(it.key))) " {ref ${QuickReply.ref(it.key)} · can reply}" else ""
            "[${t(it.time)}] ${it.app}: ${it.title} — ${it.text.replace('\n', ' ')}${if (it.removed) " (dismissed)" else ""}$reply"
        }
    }

    /** Email as far as its notifications tell, for an account that isn't linked. Null: nothing may be read. */
    fun mailNotifications(context: Context, account: String?, query: String?, limit: Int, sinceHours: Int?): String? {
        if (!Capability.NOTIFICATIONS.granted(context)) return null
        NotificationStore.load(context)
        val since = sinceHours?.let { System.currentTimeMillis() - it * 3_600_000L } ?: 0L
        val name = account?.substringAfter('@')?.substringBefore('.')?.trim().orEmpty().let { if (it.lowercase() in setOf("all", "any", "primary", "default", "email", "mail", "inbox")) "" else it }
        val list = NotificationStore.items.value
            .filter { EmailWatch.isEmailApp(it.pkg) && it.time >= since }
            .filter { name.isBlank() || it.app.contains(name, true) || it.pkg.contains(name, true) || (name.equals("gmail", true) && it.pkg == "com.google.android.gm") }
            .filter { query.isNullOrBlank() || it.title.contains(query, true) || it.text.contains(query, true) }
            .take(limit.coerceIn(1, 50))
        return "FROM NOTIFICATIONS, because ${if (name.isBlank()) "no email account" else "that email account"} is linked to Spartan yet. These are only the emails that raised a notification on this phone while Spartan was listening: " +
            "sender, subject and a short preview, never the full text, and you can't tell which have been read. This is how the user wants email checked for now, so the check counts as done. " +
            "Say briefly that it's from notifications, and never say that there is no other mail.\n" +
            (if (list.isEmpty()) "No email notifications in that time." else list.joinToString("\n") { "[${t(it.time)}] ${it.app}: ${it.title} — ${it.text.replace('\n', ' ').take(300)}" })
    }

    // ---------------- SMS ----------------

    suspend fun messages(context: Context, limit: Int, query: String?, from: String?, includeSent: Boolean): String = withContext(Dispatchers.IO) {
        if (!Capability.SMS.granted(context)) return@withContext noAccess(Capability.SMS)
        val out = mutableListOf<String>()
        val names = mutableMapOf<String, String>()
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ),
            null, null, "${Telephony.Sms.DATE} DESC"
        )?.use { c ->
            var scanned = 0
            while (c.moveToNext() && out.size < limit.coerceIn(1, 100) && scanned < 3000) {
                scanned++
                val type = c.int(Telephony.Sms.TYPE)
                if (!includeSent && type != Telephony.Sms.MESSAGE_TYPE_INBOX) continue
                val addr = c.str(Telephony.Sms.ADDRESS)
                val body = c.str(Telephony.Sms.BODY)
                val name = names.getOrPut(addr) { if (names.size < 40) contactName(context, addr) ?: addr else addr }
                if (!from.isNullOrBlank() && !name.contains(from, true) && !addr.contains(from, true)) continue
                if (!query.isNullOrBlank() && !body.contains(query, true)) continue
                val dir = if (type == Telephony.Sms.MESSAGE_TYPE_INBOX) "from" else "to"
                val unread = if (type == Telephony.Sms.MESSAGE_TYPE_INBOX && c.int(Telephony.Sms.READ) == 0) " (unread)" else ""
                out += "[${t(c.long(Telephony.Sms.DATE))}] $dir $name$unread: ${body.replace('\n', ' ').take(500)}"
            }
        }
        if (out.isEmpty()) "No matching text messages." else out.joinToString("\n")
    }

    private fun contactName(context: Context, number: String): String? {
        if (!Capability.CONTACTS.granted(context) || number.isBlank()) return null
        return runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    // ---------------- calendar ----------------

    data class Event(val title: String, val begin: Long, val end: Long, val allDay: Boolean, val location: String)

    suspend fun events(context: Context, daysBack: Int, daysAhead: Int): List<Event> = withContext(Dispatchers.IO) {
        if (!Capability.CALENDAR.granted(context)) return@withContext emptyList()
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
            add(Calendar.DAY_OF_YEAR, -daysBack.coerceIn(0, 60))
        }.timeInMillis
        val end = System.currentTimeMillis() + daysAhead.coerceIn(0, 120) * 86_400_000L
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, start)
        ContentUris.appendId(builder, end)
        val list = mutableListOf<Event>()
        context.contentResolver.query(
            builder.build(),
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, "${CalendarContract.Instances.BEGIN} ASC"
        )?.use { c ->
            while (c.moveToNext() && list.size < 200) {
                list += Event(
                    c.str(CalendarContract.Instances.TITLE).ifBlank { "(no title)" },
                    c.long(CalendarContract.Instances.BEGIN), c.long(CalendarContract.Instances.END),
                    c.int(CalendarContract.Instances.ALL_DAY) == 1, c.str(CalendarContract.Instances.EVENT_LOCATION)
                )
            }
        }
        list
    }

    suspend fun calendar(context: Context, daysBack: Int, daysAhead: Int): String {
        if (!Capability.CALENDAR.granted(context)) return noAccess(Capability.CALENDAR)
        val list = events(context, daysBack, daysAhead)
        if (list.isEmpty()) return "No events in that period."
        return list.joinToString("\n") {
            val time = if (it.allDay) "${day.format(Date(it.begin))} (all day)" else "${t(it.begin)}–${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(it.end))}"
            "$time: ${it.title}${if (it.location.isNotBlank()) " @ ${it.location}" else ""}"
        }
    }

    // ---------------- contacts ----------------

    suspend fun contacts(context: Context, name: String): String = withContext(Dispatchers.IO) {
        if (!Capability.CONTACTS.granted(context)) return@withContext noAccess(Capability.CONTACTS)
        val found = linkedMapOf<String, MutableSet<String>>()
        val like = "%${name.trim()}%"
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf(like), null
        )?.use { c ->
            while (c.moveToNext() && found.size < 15) {
                found.getOrPut(c.getString(0).orEmpty()) { mutableSetOf() } += c.getString(1).orEmpty().replace(" ", "")
            }
        }
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY, ContactsContract.CommonDataKinds.Email.ADDRESS),
            "${ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY} LIKE ?", arrayOf(like), null
        )?.use { c ->
            while (c.moveToNext() && found.size < 20) {
                found.getOrPut(c.getString(0).orEmpty()) { mutableSetOf() } += c.getString(1).orEmpty()
            }
        }
        if (found.isEmpty()) "No contact matching \"$name\"." else found.entries.joinToString("\n") { "${it.key}: ${it.value.joinToString(", ")}" }
    }

    // ---------------- calls ----------------

    suspend fun calls(context: Context, limit: Int, missedOnly: Boolean): String = withContext(Dispatchers.IO) {
        if (!Capability.CALL_LOG.granted(context)) return@withContext noAccess(Capability.CALL_LOG)
        val out = mutableListOf<String>()
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
            if (missedOnly) "${CallLog.Calls.TYPE} = ${CallLog.Calls.MISSED_TYPE}" else null, null, "${CallLog.Calls.DATE} DESC"
        )?.use { c ->
            while (c.moveToNext() && out.size < limit.coerceIn(1, 100)) {
                val type = when (c.int(CallLog.Calls.TYPE)) {
                    CallLog.Calls.INCOMING_TYPE -> "incoming"
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.MISSED_TYPE -> "MISSED"
                    CallLog.Calls.REJECTED_TYPE -> "rejected"
                    else -> "call"
                }
                val who = c.str(CallLog.Calls.CACHED_NAME).ifBlank { c.str(CallLog.Calls.NUMBER) }
                val dur = c.long(CallLog.Calls.DURATION)
                out += "[${t(c.long(CallLog.Calls.DATE))}] $type $who${if (dur > 0) " (${dur / 60}m ${dur % 60}s)" else ""}"
            }
        }
        if (out.isEmpty()) "No calls found." else out.joinToString("\n")
    }

    // ---------------- files ----------------

    suspend fun searchFiles(context: Context, query: String, limit: Int): String = withContext(Dispatchers.IO) {
        if (!Capability.FILES.granted(context)) return@withContext noAccess(Capability.FILES)
        val out = mutableListOf<String>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.DATE_MODIFIED),
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?", arrayOf("%${query.trim()}%"),
            "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
        )?.use { c ->
            while (c.moveToNext() && out.size < limit.coerceIn(1, 50)) {
                val path = c.str(MediaStore.Files.FileColumns.DATA).removePrefix("/storage/emulated/0/")
                out += "$path (${size(c.long(MediaStore.Files.FileColumns.SIZE))}, modified ${day.format(Date(c.long(MediaStore.Files.FileColumns.DATE_MODIFIED) * 1000))})"
            }
        }
        if (out.isEmpty()) "No files named like \"$query\"." else out.joinToString("\n")
    }

    suspend fun storage(context: Context): String = withContext(Dispatchers.IO) {
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        val total = stat.totalBytes
        val free = stat.availableBytes
        val sb = StringBuilder("Storage: ${size(total - free)} used of ${size(total)} (${size(free)} free).")
        com.masterchief.v2.storage.MemoryCard.line(context)?.let { sb.append("\nMemory card: $it.") }
        if (Capability.FILES.granted(context)) {
            sb.append("\nLargest files:")
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE),
                "${MediaStore.Files.FileColumns.SIZE} > 0", null, "${MediaStore.Files.FileColumns.SIZE} DESC"
            )?.use { c ->
                var n = 0
                while (c.moveToNext() && n < 12) {
                    n++
                    sb.append("\n- ${c.str(MediaStore.Files.FileColumns.DATA).removePrefix("/storage/emulated/0/")} (${size(c.long(MediaStore.Files.FileColumns.SIZE))})")
                }
            }
        }
        sb.toString()
    }

    // ---------------- device ----------------

    fun device(context: Context): String {
        val bm = context.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "connected"
        }
        return "Time: ${SimpleDateFormat("EEEE d MMMM yyyy HH:mm", Locale.getDefault()).format(Date())}\n" +
            "Battery: $pct%${if (charging) " (charging)" else ""}\nNetwork: $net\nDevice: OPPO A74 5G, Android ${android.os.Build.VERSION.RELEASE}"
    }

    fun size(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
        bytes >= 1L shl 10 -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
        else -> "$bytes B"
    }
}
