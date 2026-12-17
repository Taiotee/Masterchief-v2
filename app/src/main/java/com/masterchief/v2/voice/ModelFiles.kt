package com.masterchief.v2.voice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** Downloads and unpacks offline Vosk models into files/vosk/<name>. */
object ModelFiles {

    fun root(context: Context) = File(context.filesDir, "vosk")
    fun dir(context: Context, name: String) = File(root(context), name)

    /** Downloads [url] (a zip whose top folder is [name]) and unpacks it, replacing only that model. */
    suspend fun fetch(context: Context, url: String, name: String, approxBytes: Long, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, "$name.zip")
        try {
            val client = OkHttpClient.Builder().addInterceptor(com.masterchief.v2.ai.ApiSwitch.interceptor).readTimeout(60, TimeUnit.SECONDS).build()
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("Download failed (${resp.code})")
                val body = resp.body ?: throw IllegalStateException("Empty download")
                val total = body.contentLength().takeIf { it > 0 } ?: approxBytes
                tmp.outputStream().use { out ->
                    val input = body.byteStream()
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        onProgress((read.toFloat() / total).coerceIn(0f, 0.99f))
                    }
                }
            }
            val dest = root(context).apply { mkdirs() }
            dir(context, name).deleteRecursively()
            ZipInputStream(tmp.inputStream().buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val f = File(dest, e.name)
                    if (!f.canonicalPath.startsWith(dest.canonicalPath + File.separator)) continue // zip-slip guard
                    if (e.isDirectory) f.mkdirs() else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { zip.copyTo(it) }
                    }
                }
            }
        } finally {
            tmp.delete()
        }
    }
}
