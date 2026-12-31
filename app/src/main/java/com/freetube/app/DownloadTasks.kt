package com.freetube.app

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
    val detail: String = "Waiting",
    /** How often it was picked up again after the app was closed. */
    val resumes: Int = 0
) {
    enum class State { QUEUED, RUNNING, FAILED }

    val isAudio: Boolean get() = format != DownloadService.FORMAT_MP4

    /** Null for no limit. */
    val maxHeight: Int? get() = quality.toIntOrNull()

    val label: String get() = format.uppercase() + if (isPlaylist) " playlist" else ""
}

/** Every queued, running and failed download. The service writes to it and the screens watch it. */
object DownloadTasks {

    private val state = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = state.asStateFlow()

    val active: List<DownloadTask> get() = state.value.filter { it.state != DownloadTask.State.FAILED }

    private var store: SharedPreferences? = null

    /**
     * Many phones end the whole app when it is swiped away, downloads included. The unfinished ones
     * are kept here, along with what they already fetched, so they can go on from there.
     */
    fun restore(context: Context) {
        val prefs = context.getSharedPreferences("download_queue", Context.MODE_PRIVATE)
        val saved = try {
            val list = JSONArray(prefs.getString(KEY_QUEUE, "[]"))
            (0 until list.length()).map { i ->
                val o = list.getJSONObject(i)
                DownloadTask(
                    id = o.getString("id"), url = o.getString("url"), title = o.getString("title"),
                    format = o.getString("format"), quality = o.getString("quality"),
                    isPlaylist = o.getBoolean("playlist"), detail = "Paused", resumes = o.getInt("resumes") + 1
                )
            }.filter { it.resumes <= MAX_RESUMES }
        } catch (_: Exception) {
            emptyList()
        }
        state.value = saved
        store = prefs
        save()
        val kept = saved.map { folderName(it.id) }.toSet()
        Thread {
            context.cacheDir.listFiles { f -> f.name.startsWith("dl_") && f.name !in kept }
                ?.forEach { it.deleteRecursively() }
        }.start()
    }

    fun folder(context: Context, id: String) = File(context.cacheDir, folderName(id))

    private fun folderName(id: String) = "dl_$id"

    // Written right away: the app can be gone a moment later
    @Synchronized
    private fun save() {
        val list = JSONArray()
        active.forEach {
            list.put(
                JSONObject().put("id", it.id).put("url", it.url).put("title", it.title)
                    .put("format", it.format).put("quality", it.quality)
                    .put("playlist", it.isPlaylist).put("resumes", it.resumes)
            )
        }
        store?.edit()?.putString(KEY_QUEUE, list.toString())?.commit()
    }

    fun find(id: String): DownloadTask? = state.value.firstOrNull { it.id == id }

    fun isActive(url: String, format: String, isPlaylist: Boolean): Boolean =
        active.any { it.format == format && it.isPlaylist == isPlaylist && sameVideo(it.url, url) }

    fun add(task: DownloadTask) {
        state.update { it + task }
        save()
    }

    fun change(id: String, block: (DownloadTask) -> DownloadTask) {
        state.update { list -> list.map { if (it.id == id) block(it) else it } }
        if (find(id)?.state == DownloadTask.State.FAILED) save()
    }

    fun remove(id: String) {
        state.update { list -> list.filterNot { it.id == id } }
        save()
    }

    private const val KEY_QUEUE = "queue"
    private const val MAX_RESUMES = 5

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
    fun read(line: String): Reading? {
        ITEM.find(line)?.let {
            item = it.groupValues[1].toInt()
            items = it.groupValues[2].toInt()
            file = 0
            best = 0
            return Reading(overall(0), prefix() + DownloadService.GETTING_READY)
        }
        if (WAITING.containsMatchIn(line)) {
            return Reading(overall(best), prefix() + DownloadService.GETTING_READY)
        }
        if (line.contains("[download] Destination:")) {
            file++
            return null
        }
        if (CONVERTING.any { line.contains(it) }) return Reading(overall(99), prefix() + "Finishing")
        if (!line.contains("[download]")) return null
        val raw = PERCENT.find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: return null

        // Video and audio arrive as two files that each count to 100. Video is most of the size.
        val current = when {
            !hasSeparateAudio -> raw
            file <= 1 -> raw * VIDEO_SHARE
            else -> 100f * VIDEO_SHARE + raw * (1f - VIDEO_SHARE)
        }.toInt().coerceIn(0, 99)
        best = maxOf(best, current)
        val etaSeconds = ETA.find(line)?.groupValues?.get(1)?.split(":")?.fold(0L) { sum, n -> sum * 60 + n.toLong() } ?: 0L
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
        val ETA = Regex("""ETA (\d+(?::\d+)+)""")
        val WAITING = Regex("""Sleeping (\d+)(?:\.\d+)? seconds as required""")
        val CONVERTING = listOf("[ExtractAudio]", "[Merger]", "[Fixup", "[Metadata]")
    }
}
