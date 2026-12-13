package com.masterchief.v2.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.masterchief.v2.docs.Docs
import com.masterchief.v2.docs.PhotoIndex
import com.masterchief.v2.ui.theme.Spartan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Thumbnails Cortana attached to a reply. Tap one to open it full screen. */
@Composable
fun PhotoStrip(paths: List<String>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        paths.forEach { path ->
            val bmp by produceState<ImageBitmap?>(null, path) {
                value = withContext(Dispatchers.IO) { PhotoIndex.load(path, 360)?.asImageBitmap() }
            }
            Box(
                Modifier.size(104.dp).background(Spartan.Panel).border(1.dp, Spartan.Holo.copy(alpha = 0.5f))
                    .clickable { Docs.open(context, path) }
            ) {
                bmp?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(104.dp)) }
            }
        }
    }
}
