package com.masterchief.v2.ai

import android.content.Context
import com.masterchief.v2.phone.PhoneData
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A function the AI may call. [parameters] is a JSON-schema object. */
data class ToolSpec(val name: String, val description: String, val parameters: JsonObject, val label: String)

/** Executes a tool call and returns its result as text for the model. */
typealias ToolExecutor = suspend (name: String, args: JsonObject) -> String

object PhoneTools {

    private fun schema(vararg props: Triple<String, String, String>, required: List<String> = emptyList()) = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject {
            props.forEach { (name, type, desc) ->
                put(name, buildJsonObject { put("type", type); put("description", desc) })
            }
        })
        if (required.isNotEmpty()) put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
    }

    val specs: List<ToolSpec> = listOf(
        ToolSpec(
            "get_notifications",
            "Recent notifications on the user's phone (WhatsApp, email, bank, social…), newest first.",
            schema(
                Triple("limit", "integer", "How many (default 25, max 100)"),
                Triple("app", "string", "Only from apps whose name contains this, e.g. WhatsApp, Gmail"),
                Triple("since_hours", "integer", "Only from the last N hours"),
            ), "notifications"
        ),
        ToolSpec(
            "get_text_messages",
            "SMS text messages on the phone, newest first. Bank alerts arrive here.",
            schema(
                Triple("limit", "integer", "How many (default 20, max 100)"),
                Triple("query", "string", "Only messages containing this text"),
                Triple("from", "string", "Only from this contact name or number"),
                Triple("include_sent", "boolean", "Also include messages the user sent"),
            ), "messages"
        ),
        ToolSpec(
            "get_calendar",
            "Calendar events on the phone.",
            schema(
                Triple("days_ahead", "integer", "Days into the future to include (default 7)"),
                Triple("days_back", "integer", "Days into the past to include (default 0)"),
            ), "calendar"
        ),
        ToolSpec(
            "search_contacts",
            "Look up a contact's phone numbers and emails by name.",
            schema(Triple("name", "string", "Name or part of a name"), required = listOf("name")), "contacts"
        ),
        ToolSpec(
            "get_call_log",
            "Recent phone calls, newest first.",
            schema(
                Triple("limit", "integer", "How many (default 20)"),
                Triple("missed_only", "boolean", "Only missed calls"),
            ), "calls"
        ),
        ToolSpec(
            "search_files",
            "Find files and photos on the phone by (part of) their file name.",
            schema(
                Triple("query", "string", "Part of the file name, e.g. cv, invoice, .pdf"),
                Triple("limit", "integer", "How many (default 20)"),
                required = listOf("query"),
            ), "files"
        ),
        ToolSpec("storage_summary", "Phone storage used/free and the largest files.", schema(), "storage"),
        ToolSpec("device_status", "Current time, battery, network and device info.", schema(), "device"),
    )

    fun labelFor(name: String) = specs.firstOrNull { it.name == name }?.label ?: name

    fun executor(context: Context): ToolExecutor = { name, args ->
        fun int(k: String, d: Int) = (args[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() } ?: d
        fun str(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        fun bool(k: String) = (args[k] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false
        try {
            when (name) {
                "get_notifications" -> PhoneData.notifications(context, int("limit", 25), str("app"), (args["since_hours"] as? JsonPrimitive)?.intOrNull)
                "get_text_messages" -> PhoneData.messages(context, int("limit", 20), str("query"), str("from"), bool("include_sent"))
                "get_calendar" -> PhoneData.calendar(context, int("days_back", 0), int("days_ahead", 7))
                "search_contacts" -> PhoneData.contacts(context, str("name") ?: "")
                "get_call_log" -> PhoneData.calls(context, int("limit", 20), bool("missed_only"))
                "search_files" -> PhoneData.searchFiles(context, str("query") ?: "", int("limit", 20))
                "storage_summary" -> PhoneData.storage(context)
                "device_status" -> PhoneData.device(context)
                else -> "Unknown tool $name"
            }
        } catch (e: Exception) {
            "Tool error: ${e.message}"
        }
    }
}
