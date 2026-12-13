package com.masterchief.v2.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.masterchief.v2.R
import com.masterchief.v2.data.PortraitOwner
import com.masterchief.v2.data.PortraitStore

/** Shows the custom portrait if one is set, otherwise the built-in artwork. */
@Composable
fun PortraitImage(owner: PortraitOwner, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val version by PortraitStore.version.collectAsState()
    val custom = remember(version, owner) { PortraitStore.load(context, owner)?.asImageBitmap() }
    if (custom != null) {
        Image(custom, owner.name, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
    } else {
        Image(
            painterResource(if (owner == PortraitOwner.CHIEF) R.drawable.portrait_chief else R.drawable.portrait_cortana),
            owner.name, modifier.clip(CircleShape), contentScale = ContentScale.Crop
        )
    }
}
