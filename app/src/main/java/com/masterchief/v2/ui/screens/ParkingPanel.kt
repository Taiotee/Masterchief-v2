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
import androidx.compose.runtime.LaunchedEffect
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

/** Parking: one switch. Everything after that happens by itself. */
@Composable
internal fun ParkingPanel(accent: Color, tick: Int) {
    val c = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var change by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var came by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf<String?>(null) }
    var next by remember { mutableIntStateOf(0) }
    // one permission after the other, until all are given or one is refused
    val one = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { next++; change++ }
    val locate = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { next++; change++ }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { choosing = it; change++ }
    fun allow(what: String?) {
        asked = what
        when (what) {
            "location" -> locate.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            "background" -> one.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            "activity" -> one.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }
    LaunchedEffect(next) {
        if (next == 0) return@LaunchedEffect
        val m = Parking.missing(c)
        if (m == null) Parking.arm(c) else if (m != asked) allow(m)
    }

    Text("PARKING", style = MaterialTheme.typography.titleSmall, color = accent)
    Text(
        "She follows each ride, tells a car from a bus or train, and when the car stops she tells you by herself: paid, limited or free, who says so, and how long you have. " +
            "The time left counts down in a notification, and she reminds you twice before it runs out if you haven't left. Paid by app? She takes the time from its notification or text. " +
            "At a place she knows nothing certain about she says so three times, then stays quiet there. The sign always wins, and she never pays for you. " +
            "For this, where you stopped goes to the public parking map, with where the car halted on the way (never the start of the ride) to rule out a bus, " +
            "and the car park's or place's name, street and town go to Google Search with your Gemini key, or to a web search and your online AI.",
        style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
    )
    key(change, tick) {
        AutoToggle("Notice when I've parked", "Uses your location during rides only. Android asks for up to three permissions, once.", Parking.on(c)) {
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
    if (remember(change, tick) { Parking.on(c) && !Where.switchedOn(c) }) HoloButton("Your phone's Location is off: switch it on", Modifier.fillMaxWidth(), accent = Spartan.Danger) {
        runCatching { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    val ride = remember(change, tick) { Parking.lastRide(c) }
    if (ride != null) Text("Last ride, " + java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ride.first)) + ": " + ride.second, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
    val look = remember(change, tick) { Parking.lastLook(c) }
    if (look != null) Text("Last search, " + java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(look.first)) + ": " + look.second, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
    Spacer(Modifier.height(6.dp))
    HoloButton(if (busy) "Looking…" else "Where's my car?", Modifier.fillMaxWidth(), accent = accent, enabled = !busy) {
        busy = true; came = ""
        scope.launch { try { came = Parking.where(c) } finally { busy = false; change++ } }
    }
    if (came.isNotEmpty()) Text(came, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)

    val car = remember(change, tick) { Parking.car(c) }
    Text(
        if (choosing) "Close the list" else if (car == null) "Optional: does your car connect to this phone by Bluetooth? Tap to choose it" else "Optional: your car's Bluetooth is ${car.second}. Tap to change",
        Modifier.fillMaxWidth().clickable {
            if (choosing) choosing = false else if (Build.VERSION.SDK_INT >= 31 && !Parking.canSeeBluetooth(c)) bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT) else choosing = true
        }.padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall, color = Spartan.Holo
    )
    if (choosing) {
        val paired = remember(change, tick) { Parking.paired(c) }
        if (paired.isEmpty()) Text("No paired devices. She doesn't need one.", style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim)
        paired.forEach { (address, name) ->
            Text(name, Modifier.fillMaxWidth().clickable { Parking.setCar(c, address, name); choosing = false; change++ }.padding(10.dp), style = MaterialTheme.typography.bodyMedium, color = Spartan.Holo)
        }
        if (car != null) Text("None", Modifier.fillMaxWidth().clickable { Parking.setCar(c, null, ""); choosing = false; change++ }.padding(10.dp), style = MaterialTheme.typography.bodyMedium, color = Spartan.Danger)
    }
    val quiet = remember(change, tick) { Parking.quietCount(c) }
    if (quiet > 0) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Quiet at $quiet ${if (quiet == 1) "place" else "places"}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Spartan.Text)
        Text("FORGET", Modifier.clickable { Parking.forgetQuiet(c); change++ }.padding(10.dp), style = MaterialTheme.typography.labelMedium, color = Spartan.Danger)
    }
}
