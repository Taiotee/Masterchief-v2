package com.masterchief.v2.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

enum class PortraitOwner(val fileName: String) { CORTANA("portrait_cortana.png"), CHIEF("portrait_chief.png") }

/**
 * Custom portraits (AI-generated or from the gallery) used by the floating icons
 * and chat headers. Without a custom portrait the built-in artwork is used.
 */
object PortraitStore {
    private const val SIZE = 512

    private val _version = MutableStateFlow(0)
    /** Bumps whenever a portrait changes, so UI and the floating icons reload. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private fun file(context: Context, owner: PortraitOwner) = File(context.filesDir, owner.fileName)

    fun load(context: Context, owner: PortraitOwner): Bitmap? =
        file(context, owner).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }

    suspend fun saveBitmap(context: Context, owner: PortraitOwner, source: Bitmap) = withContext(Dispatchers.IO) {
        val square = centerSquare(source)
        file(context, owner).outputStream().use { square.compress(Bitmap.CompressFormat.PNG, 100, it) }
        _version.value++
    }

    suspend fun saveBytes(context: Context, owner: PortraitOwner, bytes: ByteArray) {
        val bmp = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
            ?: throw IllegalStateException("The image could not be read")
        saveBitmap(context, owner, bmp)
    }

    /** Decodes a gallery image (downscaled to at most 1600 px) for the crop screen. */
    suspend fun decode(context: Context, uri: Uri): Bitmap = withContext(Dispatchers.IO) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > 1600) {
                val scale = 1600f / longest
                decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    /** Saves the square region the user framed on the crop screen. */
    suspend fun saveCropped(context: Context, owner: PortraitOwner, src: Bitmap, left: Int, top: Int, size: Int) =
        withContext(Dispatchers.IO) {
            val side = size.coerceIn(1, minOf(src.width, src.height))
            val x = left.coerceIn(0, src.width - side)
            val y = top.coerceIn(0, src.height - side)
            val region = Bitmap.createBitmap(src, x, y, side, side)
            val out = if (side == SIZE) region else Bitmap.createScaledBitmap(region, SIZE, SIZE, true)
            file(context, owner).outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            _version.value++
        }

    suspend fun saveFromUri(context: Context, owner: PortraitOwner, uri: Uri) {
        val bmp = withContext(Dispatchers.IO) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > 1600) {
                    val scale = 1600f / longest
                    decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        saveBitmap(context, owner, bmp)
    }

    fun reset(context: Context, owner: PortraitOwner) {
        file(context, owner).delete()
        _version.value++
    }

    private fun centerSquare(src: Bitmap): Bitmap {
        val side = minOf(src.width, src.height)
        val x = (src.width - side) / 2
        // portraits usually have the face in the upper half: bias the crop upward
        val y = ((src.height - side) * 0.35f).toInt()
        val cropped = Bitmap.createBitmap(src, x, y, side, side)
        return if (side == SIZE) cropped else Bitmap.createScaledBitmap(cropped, SIZE, SIZE, true)
    }
}
