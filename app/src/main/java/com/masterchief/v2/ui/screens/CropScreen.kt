package com.masterchief.v2.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.masterchief.v2.data.PortraitOwner
import com.masterchief.v2.ui.components.HoloButton
import com.masterchief.v2.ui.theme.Spartan
import kotlin.math.roundToInt

/**
 * Frame a portrait: pinch to zoom, drag to move. The circle shows exactly what the
 * floating icon will display. Returns the square crop in image pixels.
 */
@Composable
fun CropScreen(
    owner: PortraitOwner,
    bitmap: Bitmap,
    onSave: (left: Int, top: Int, size: Int) -> Unit,
    onCancel: () -> Unit,
) {
    BackHandler(onBack = onCancel)
    val accent = if (owner == PortraitOwner.CHIEF) Spartan.Armor else Spartan.Holo
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var boxPx by remember { mutableFloatStateOf(0f) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("FRAME PORTRAIT", style = MaterialTheme.typography.titleLarge, color = accent)
        Text(
            "Pinch to zoom, drag to move. The circle is exactly what the floating icon shows.",
            style = MaterialTheme.typography.bodySmall, color = Spartan.TextDim
        )

        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f)) {
            val side = with(LocalDensity.current) { maxWidth.toPx() }
            boxPx = side
            // Scale at which the image just covers the square.
            val base = side / minOf(bitmap.width, bitmap.height)

            fun clamp(o: Offset, z: Float): Offset {
                val scale = base * z
                val maxX = ((bitmap.width * scale - side) / 2f).coerceAtLeast(0f)
                val maxY = ((bitmap.height * scale - side) / 2f).coerceAtLeast(0f)
                return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
            }

            Canvas(
                Modifier.fillMaxSize().pointerInput(bitmap) {
                    detectTransformGestures { _, pan, gestureZoom, _ ->
                        val z = (zoom * gestureZoom).coerceIn(1f, 6f)
                        zoom = z
                        offset = clamp(offset + pan, z)
                    }
                }
            ) {
                val scale = base * zoom
                val w = bitmap.width * scale
                val h = bitmap.height * scale
                val left = size.width / 2f - w / 2f + offset.x
                val top = size.height / 2f - h / 2f + offset.y
                drawImage(
                    image,
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize(w.roundToInt(), h.roundToInt()),
                )
                // Dim everything outside the circle.
                val r = size.minDimension / 2f
                val mask = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(0f, 0f, size.width, size.height))
                    addOval(Rect(center, r))
                }
                drawPath(mask, Color.Black.copy(alpha = 0.6f))
                drawCircle(accent, r - 2.dp.toPx(), center, style = Stroke(2.dp.toPx()))
                drawCircle(accent.copy(alpha = 0.25f), r - 2.dp.toPx(), center, style = Stroke(8.dp.toPx()))
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HoloButton("Cancel", Modifier.weight(1f), accent = Spartan.TextDim, onClick = onCancel)
            HoloButton("Reset view", Modifier.weight(1f), accent = Spartan.TextDim) { zoom = 1f; offset = Offset.Zero }
            HoloButton("Save", Modifier.weight(1f), accent = accent, filled = true) {
                val side = boxPx
                if (side <= 0f) return@HoloButton
                val scale = side / minOf(bitmap.width, bitmap.height) * zoom
                val cropSize = side / scale
                val cropLeft = bitmap.width / 2f - (side / 2f + offset.x) / scale
                val cropTop = bitmap.height / 2f - (side / 2f + offset.y) / scale
                onSave(cropLeft.roundToInt(), cropTop.roundToInt(), cropSize.roundToInt())
            }
        }
        Box(Modifier.weight(1f))
    }
}
