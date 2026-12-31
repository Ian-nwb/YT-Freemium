package com.freetube.app

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Runs FFmpeg for one download, which can be stopped at any time. */
object Ffmpeg {

    private val running = ConcurrentHashMap<String, MutableSet<Process>>()
    private val stopped: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Throws(IOException::class, InterruptedException::class)
    fun run(context: Context, jobId: String, arguments: List<String>) {
        if (jobId in stopped) throw InterruptedException()
        val command = listOf(
            File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so").absolutePath,
            "-y", "-nostdin", "-hide_banner", "-loglevel", "error"
        ) + arguments
        val packages = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val process = ProcessBuilder(command).redirectErrorStream(true).apply {
            environment()["LD_LIBRARY_PATH"] = "$packages/python/usr/lib:$packages/ffmpeg/usr/lib"
            environment()["TMPDIR"] = context.cacheDir.absolutePath
        }.start()
        val mine = running.getOrPut(jobId) { ConcurrentHashMap.newKeySet() }
        mine.add(process)
        try {
            if (jobId in stopped) process.destroy()
            val log = try {
                process.inputStream.bufferedReader().readText()
            } catch (_: IOException) {
                "" // Closed because it was stopped
            }
            val code = process.waitFor()
            if (jobId in stopped) throw InterruptedException()
            if (code != 0) throw IOException("Converting failed ($code): ${log.takeLast(300)}")
        } finally {
            mine.remove(process)
        }
    }

    fun endProcesses(jobId: String) {
        running[jobId]?.toList()?.forEach { it.destroy() }
    }

    fun stop(jobId: String) {
        stopped.add(jobId)
        endProcesses(jobId)
    }

    fun forget(jobId: String) {
        stopped.remove(jobId)
        running.remove(jobId)
    }
}
