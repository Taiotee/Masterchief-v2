package com.masterchief.v2.phone

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import com.masterchief.v2.MainActivity
import com.masterchief.v2.local.Pages
import com.masterchief.v2.ui.screens.SettingsJump
import com.masterchief.v2.ui.screens.SysPanel
import com.masterchief.v2.ui.screens.SystemsIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Takes the user to one of Spartan's own pages. It only opens them: nothing there can be pressed or approved from here. */
internal object OwnPages {

    /** What really happened. First = the page is up. */
    suspend fun open(c: Context, page: String): Pair<Boolean, String> {
        if (c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return false to "Your phone is locked. Unlock it, then ask me again."
        val id = page.trim().uppercase()
        val tab = Pages.TABS.firstOrNull { it == id }
        val skills = id == Pages.SKILLS || id == "SKILL"
        val panel = when {
            tab != null -> null
            skills -> SysPanel.UPDATES
            else -> SystemsIndex.panel(page) ?: SystemsIndex.search(page).firstOrNull()?.panel ?: return false to "I don't have a page called $page."
        }
        withContext(Dispatchers.Main) {
            if (panel != null) SettingsJump.open(panel, skills)
            c.startActivity(
                Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .apply { if (tab != null) putExtra(MainActivity.EXTRA_OPEN, tab) }
            )
        }
        // Android can refuse without telling, so look before saying it's open
        for (i in 0 until 16) { delay(250); if (MainActivity.inFront) break }
        val name = when { tab != null -> tab.lowercase().replaceFirstChar { it.uppercase() }; skills -> "Skills"; else -> panel!!.title }
        return when {
            !MainActivity.inFront -> { SettingsJump.done(); false to "I tried to open $name, but Android didn't bring Spartan up." }
            MainActivity.asksWho -> true to "Spartan is locked. Unlock it with your fingerprint and $name will be there."
            else -> true to "$name is open."
        }
    }
}
