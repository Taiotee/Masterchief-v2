package com.masterchief.v2

import com.masterchief.v2.ai.PhoneTools
import com.masterchief.v2.voice.LiveTalk
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards against Cortana and Chief losing phone control without anyone noticing. Runs on every build: if any of
 * these fail, the build fails and no update is published.
 */
class PhoneControlSafetyTest {

    private val tools = PhoneTools.specs
    private val nameRule = Regex("^[a-zA-Z_][a-zA-Z0-9_]{0,63}$")
    private val types = setOf("string", "integer", "number", "boolean", "array", "object")

    @Test fun everyToolIsValidForGemini() {
        val problems = mutableListOf<String>()
        tools.forEach { t ->
            if (!nameRule.matches(t.name)) problems += "${t.name}: invalid name"
            if (t.description.isBlank()) problems += "${t.name}: no description"
            val params = t.parameters
            if ((params["type"] as? JsonPrimitive)?.contentOrNull != "object") problems += "${t.name}: parameters must be an object"
            val props = params["properties"] as? JsonObject ?: JsonObject(emptyMap())
            props.forEach { (p, v) ->
                val o = v as? JsonObject
                val type = (o?.get("type") as? JsonPrimitive)?.contentOrNull
                if (type == null || type !in types) problems += "${t.name}.$p: bad type $type"
                if (type == "array" && o?.get("items") == null) problems += "${t.name}.$p: array without items"
                if (type == "object" && o?.get("properties") == null) problems += "${t.name}.$p: object without properties"
            }
            (params["required"] as? JsonArray)?.forEach { r ->
                val n = (r as? JsonPrimitive)?.contentOrNull
                if (n == null || n !in props.keys) problems += "${t.name}: required '$n' is not a parameter"
            }
        }
        assertTrue("Tool definitions Gemini would refuse:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun toolNamesAreUnique() {
        val dupes = tools.groupBy { it.name }.filter { it.value.size > 1 }.keys
        assertTrue("Duplicate tool names: $dupes", dupes.isEmpty())
    }

    @Test fun screenControlToolsArePresent() {
        val names = tools.map { it.name }.toSet()
        listOf("read_screen", "tap", "type_text", "scroll", "press", "open_app").forEach {
            assertTrue("Missing phone control tool $it", it in names)
        }
    }

    @Test fun coreSetForLiveCallsOnlyNamesRealTools() {
        val names = tools.map { it.name }.toSet()
        val missing = LiveTalk.CORE_TOOLS - names
        assertTrue("Core live tools that don't exist: $missing", missing.isEmpty())
    }

    @Test fun liveSetupWithToolsDeclaresEveryTool() {
        val setup = LiveTalk.setupJson("m", "s", null, tools, lite = false)
        val decl = ((((setup["setup"] as JsonObject)["tools"] as JsonArray)[0] as JsonObject)["functionDeclarations"] as JsonArray)
        assertEquals(tools.size, decl.size)
        val noTools = LiveTalk.setupJson("m", "s", null, tools, lite = true)
        assertFalse((noTools["setup"] as JsonObject).containsKey("tools"))
    }

    @Test fun claimedActionsAreCaught() {
        listOf("I've opened WhatsApp for you.", "Done.", "I have sent the message", "I just turned on Do not disturb", "Opened it.")
            .forEach { assertTrue("Should be caught: $it", LiveTalk.CLAIM.containsMatchIn(it)) }
        listOf("What would you like me to open?", "The weather is sunny today.", "Sure, which contact?")
            .forEach { assertFalse("Should not be caught: $it", LiveTalk.CLAIM.containsMatchIn(it)) }
    }

    @Test fun spokenToolCallsAreRunForReal() {
        val said = "Opening it. call:open_app{app_name:\"Settings\"}"
        val m = LiveTalk.SPOKEN_CALL.find(said)
        assertTrue("A tool call written as text must be recognised", m != null)
        assertEquals("open_app", m!!.groupValues[1])
        val spec = tools.first { it.name == "open_app" }
        val args = LiveTalk.spokenArgs(m.groupValues[2], spec)
        assertEquals("\"Settings\"", args["name"].toString())
        assertFalse(LiveTalk.SPOKEN_CALL.containsMatchIn("I'll call your mum now if you want."))
    }
}
