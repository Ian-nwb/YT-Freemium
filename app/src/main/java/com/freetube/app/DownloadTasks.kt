package com.freetube.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** One download as shown on the Downloads page. */
data class DownloadTask(
    val id: String,
    val url: String,
    val title: String,
    val format: String,
    val quality: String,
    val isPlaylist: Boolean,
    val state: State = State.QUEUED,
    /** 0 to 100, or -1 while there is nothing to measure. */
    val percent: Int = -1,
    val detail: String = "Waiting"
) {
    enum class State { QUEUED, RUNNING, FAILED }

    val label: String get() = format.uppercase() + if (isPlaylist) " playlist" else ""
}

/** Every queued, running and failed download. The service writes to it and the screens watch it. */
object DownloadTasks {

    private val state = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = state.asStateFlow()

    val active: List<DownloadTask> get() = state.value.filter { it.state != DownloadTask.State.FAILED }

    fun find(id: String): DownloadTask? = state.value.firstOrNull { it.id == id }

    fun isActive(url: String, format: String, isPlaylist: Boolean): Boolean =
        active.any { it.format == format && it.isPlaylist == isPlaylist && sameVideo(it.url, url) }

    fun add(task: DownloadTask) = state.update { it + task }

    fun change(id: String, block: (DownloadTask) -> DownloadTask) =
        state.update { list -> list.map { if (it.id == id) block(it) else it } }

    fun remove(id: String) = state.update { list -> list.filterNot { it.id == id } }

    private fun sameVideo(a: String, b: String): Boolean {
        val id = YouTubeUrls.videoId(a)
        return a == b || (id != null && id == YouTubeUrls.videoId(b))
    }
}

/** Turns yt-dlp's output lines into one steady percentage. */
class DownloadProgress(private val hasSeparateAudio: Boolean) {

    private var file = 0
    private var item = 0
    private var items = 0
    private var best = 0

    data class Reading(val percent: Int, val detail: String)

    /** Null when the line says nothing about progress. */
    fun read(line: String, etaSeconds: Long): Reading? {
        ITEM.find(line)?.let {
            item = it.groupValues[1].toInt()
            items = it.groupValues[2].toInt()
            file = 0
            best = 0
            return Reading(overall(0), prefix() + "Starting")
        }
        if (line.contains("[download] Destination:")) {
            file++
            return null
        }
        if (CONVERTING.any { line.contains(it) }) return Reading(overall(99), prefix() + "Converting")
        if (!line.contains("[download]")) return null
        val raw = PERCENT.find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: return null

        // Video and audio arrive as two files that each count to 100. Video is most of the size.
        val current = when {
            !hasSeparateAudio -> raw
            file <= 1 -> raw * VIDEO_SHARE
            else -> 100f * VIDEO_SHARE + raw * (1f - VIDEO_SHARE)
        }.toInt().coerceIn(0, 99)
        best = maxOf(best, current)
        val eta = if (etaSeconds in 1..35999) " • " + formatEta(etaSeconds) else ""
        return Reading(overall(best), prefix() + "Downloading" + eta)
    }

    private fun prefix() = if (items > 1) "$item of $items • " else ""

    private fun overall(current: Int) =
        if (items > 1) ((item - 1) * 100 + current) / items else current

    private fun formatEta(seconds: Long) =
        if (seconds < 60) "${seconds}s left" else "${(seconds + 59) / 60}m left"

    private companion object {
        const val VIDEO_SHARE = 0.9f
        val PERCENT = Regex("""(\d+(?:\.\d+)?)%""")
        val ITEM = Regex("""Downloading (?:item|video) (\d+) of (\d+)""")
        val CONVERTING = listOf("[ExtractAudio]", "[Merger]", "[Fixup", "[Metadata]")
    }
}
