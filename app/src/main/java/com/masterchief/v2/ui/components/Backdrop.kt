package com.masterchief.v2.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.data.BackdropStore
import com.masterchief.v2.ui.theme.Spartan

/** The picture behind a whole screen, darkened so the panels on top stay readable. */
@Composable
fun Backdrop(screen: BackdropStore.Screen, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val v by BackdropStore.version.collectAsState()
    if (!remember(v) { BackdropStore.on(context) }) return
    val dim = remember(v) { BackdropStore.dim(context) }
    Crossfade(targetState = screen, animationSpec = tween(450), label = "backdrop", modifier = modifier.fillMaxSize()) { s ->
        val custom = remember(s, v) { BackdropStore.load(context, s) }
        Box(Modifier.fillMaxSize()) {
            if (custom == null) return@Box   // no picture: the normal HUD background shows
            Image(custom.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
            // darken: evenly, plus a little more at the top and bottom where the bars are
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Spartan.Void.copy(alpha = (dim + 0.15f).coerceAtMost(0.95f)),
                        0.25f to Spartan.Void.copy(alpha = dim),
                        0.8f to Spartan.Void.copy(alpha = dim),
                        1f to Spartan.Void.copy(alpha = (dim + 0.3f).coerceAtMost(0.95f)),
                    )
                )
            )
        }
    }
}
