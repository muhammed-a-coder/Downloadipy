package com.muhammed.downloadipy

/** Shared state between the download service and the screen. */
object JobState {

    class Item(
        val id: Int,
        val title: String,
        val artist: String,
        var status: String = "queued",   // queued, working, saved, nomatch, failed
        var message: String = "",
        var file: String = ""
    )

    private val items = LinkedHashMap<Int, Item>()

    var running = false
        private set
    var percent = ""
        private set

    @Synchronized
    fun start(selected: List<Track>) {
        items.clear()
        for (track in selected) {
            items[track.id] = Item(track.id, track.title, track.artist)
        }
        running = true
        percent = ""
    }

    @Synchronized
    fun item(id: Int): Item? = items[id]

    @Synchronized
    fun setPercent(value: String) {
        percent = value
    }

    /** The screen marks the run as started before the service gets going. */
    @Synchronized
    fun markRunning() {
        running = true
    }

    @Synchronized
    fun finish() {
        running = false
        percent = ""
    }

    @Synchronized
    fun snapshot(): List<Item> = items.values.map { it.copy() }

    /** saved, nomatch, failed, pending */
    @Synchronized
    fun counts(): IntArray {
        var saved = 0
        var nomatch = 0
        var failed = 0
        var pending = 0
        for (item in items.values) {
            when (item.status) {
                "saved" -> saved++
                "nomatch" -> nomatch++
                "failed" -> failed++
                else -> pending++
            }
        }
        return intArrayOf(saved, nomatch, failed, pending)
    }

    private fun Item.copy() = Item(id, title, artist, status, message, file)
}
