package com.masterchief.v2.docs

/** Photos Cortana chose to show; the conversation attaches them to her next reply. */
object ShownPhotos {
    private val pending = mutableListOf<String>()

    @Synchronized fun add(paths: List<String>) {
        paths.filter { it !in pending }.forEach { pending += it }
        while (pending.size > 12) pending.removeAt(0)
    }

    @Synchronized fun take(): List<String> = pending.toList().also { pending.clear() }
}
