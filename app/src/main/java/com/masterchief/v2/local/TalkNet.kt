package com.masterchief.v2.local

import java.io.File

/** The native engine (cpp/talk.cpp). Use [Talk], which looks after it. */
internal object TalkNet {
    /** The engine is built for these processor abilities; without them it would crash. */
    fun supported() = runCatching {
        File("/proc/cpuinfo").readText().let { it.contains(Regex("\\basimddp\\b")) && it.contains(Regex("\\basimdhp\\b")) }
    }.getOrDefault(false)

    val loaded: Boolean by lazy { runCatching { System.loadLibrary("spartantalk") }.isSuccess }

    /** 0 = it couldn't be opened. */
    @JvmStatic external fun open(path: ByteArray, size: Int, threads: Int): Long
    @JvmStatic external fun ask(h: Long, instructions: ByteArray, chat: ByteArray, most: Int): ByteArray?
    /** Of the last answer: tokens read, ms, tokens written, ms. */
    @JvmStatic external fun stats(h: Long): DoubleArray
    @JvmStatic external fun threads(h: Long, n: Int)
    @JvmStatic external fun stop(h: Long, on: Boolean)
    @JvmStatic external fun close(h: Long)
}
