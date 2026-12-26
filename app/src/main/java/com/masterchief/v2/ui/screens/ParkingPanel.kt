package com.masterchief.v2.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.drive.Parking
import com.masterchief.v2.phone.Where
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.launch

/** Parking: the switch, what it still needs, which Bluetooth is the car, and buttons to try it by hand. */
@Composable
internal fun ParkingPanel(accent: Color, tick: Int) {
    val c = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var change by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var came by remember { mutableStateOf("") }
    val always = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Parking.arm(c); change++ }
    val locate = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { Parking.arm(c); change++ }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { choosing = it; change++ }
    fun allow(what: String?) = when (what) {
        "location" -> locate.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        "background" -> always.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        "activity" -> always.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        else -> Unit
    }
    fun run(block: suspend () -> String) { busy = true; came = ""; scope.launch { try { came = block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { came = "It didn't work: ${e.message}" } finally { busy = false; change++ } } }

    Text("PARKING", style = MaterialTheme.typography.titleSmall, color = accent)
    Text(
        "Notices when you've parked, looks up the rules, tells you if it's paid or limited and who says so, and warns you in time to walk back. " +
            "The sign always wins: tell her “free for 2 hours” or “paid until 4”, or photograph it. She never pays for you. " +
            "For this, the spot goes to the public parking map, and the car park's name and town to a web search and your online AI.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    key(change, tick) {
        AutoToggle("Notice when I've parked", "Looks at where you are when you stop, and when your time is running out. Not in between.", Parking.on(c)) {
            Parking.setOn(c, it); change++
            if (it) allow(Parking.missing(c))
        }
        if (Parking.on(c)) Parking.missing(c)?.let { m ->
            HoloButton(
                when (m) { "location" -> "Allow location: “Precise”"; "background" -> "Location: choose “Allow all the time”"; else -> "Allow physical activity" },
                Modifier.fillMaxWidth(), accent = Spartan.Danger
            ) { allow(m) }
        }
    }
    val car = remember(change, tick) { Parking.car(c) }
    Spacer(Modifier.height(6.dp))
    Text(
        if (car != null) "Your car: ${car.second}. When its Bluetooth goes off, you've parked."
        else "Without your car's Bluetooth she goes by movement, which can't tell your car from a bus and may take a few minutes.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.Text
    )
    HoloButton(if (choosing) "Close the list" else if (car == null) "Choose my car's Bluetooth" else "Change my car", Modifier.fillMaxWidth(), accent = accent) {
        if (choosing) choosing = false else if (Build.VERSION.SDK_INT >= 31 && !Parking.canSeeBluetooth(c)) bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT) else choosing = true
    }
    if (choosing) {
        val paired = remember(change, tick) { Parking.paired(c) }
        if (paired.isEmpty()) Text("No paired devices. Is Bluetooth on, and has the phone been paired with your car?", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        paired.forEach { (address, name) ->
            Text(name, Modifier.fillMaxWidth().clickable { Parking.setCar(c, address, name); choosing = false; change++ }.padding(10.dp), style = MaterialTheme.typography.bodyMedium, color = Spartan.Holo)
        }
        if (car != null) Text("No car: go by movement", Modifier.fillMaxWidth().clickable { Parking.setCar(c, null, ""); choosing = false; change++ }.padding(10.dp), style = MaterialTheme.typography.bodyMedium, color = Spartan.Danger)
    }
    Spacer(Modifier.height(6.dp))
    HoloButton(if (busy) "Looking…" else "I've parked here: check the rules", Modifier.fillMaxWidth(), accent = accent, enabled = !busy) {
        if (!Where.precise(c)) allow("location") else run { Parking.here(c) }
    }
    Spacer(Modifier.height(4.dp))
    HoloButton("Where's my car?", Modifier.fillMaxWidth(), accent = accent, enabled = !busy) { run { Parking.where(c) } }
    if (came.isNotEmpty()) Text(came, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
    val quiet = remember(change, tick) { Parking.quietCount(c) }
    if (quiet > 0) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Quiet at $quiet ${if (quiet == 1) "place" else "places"}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        Text("FORGET", Modifier.clickable { Parking.forgetQuiet(c); change++ }.padding(10.dp), style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
    }
}
