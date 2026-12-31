package com.freetube.app

import android.app.Application
import android.os.SystemClock
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Runs yt-dlp. Starting Python and loading yt-dlp takes seconds on a phone, so one process is started
 * ahead of time and waits, fully loaded, until it is told what to do. Each does one job and ends.
 */
object EngineRunner {

    private class Spare(val process: Process, val version: String?, val startedAt: Long)

    private const val KEEP_SPARE_MINUTES = 10L

    private const val SOLVE = "#solve "

    // Ends by itself when the app does, because its input closes
    private val BOOT = """
        import sys, json
        sys.path.insert(0, sys.argv[1])
        import yt_dlp
        import yt_dlp.extractor.youtube
        import yt_dlp.extractor.generic
        import yt_dlp.downloader.dash
        import yt_dlp.downloader.http
        try:
            # Keeps the prepared part of YouTube's puzzle, which is most of the work of solving it
            from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
            EJSBaseJCP._ENABLE_PREPROCESSED_PLAYER_CACHE = True
        except Exception:
            pass
        try:
            # The app solves the puzzle with a faster engine, and QuickJS stays as the backup
            import os, tempfile
            from yt_dlp.extractor.youtube.jsc._builtin.quickjs import QuickJSJCP
            with_quickjs = QuickJSJCP._run_js_runtime
            def with_app(self, script):
                fd, path = tempfile.mkstemp(suffix='.js')
                try:
                    with os.fdopen(fd, 'w', encoding='utf-8') as f:
                        f.write(script)
                    print('$SOLVE' + path, file=sys.__stdout__, flush=True)
                    if sys.stdin.readline().strip() == 'ok':
                        with open(path + '.out', encoding='utf-8') as f:
                            return f.read()
                finally:
                    for name in (path, path + '.out'):
                        if os.path.exists(name):
                            os.unlink(name)
                return with_quickjs(self, script)
            QuickJSJCP._run_js_runtime = with_app
        except Exception:
            pass
        line = sys.stdin.readline()
        if line:
            yt_dlp.main(json.loads(line))
    """.trimIndent()

    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "engine-spare").apply { isDaemon = true } }
    private val running = ConcurrentHashMap<String, Process>()
    private var spare: Spare? = null

    /** Has a process ready for the next job. Costs memory, so it goes away again when unused. */
    @Synchronized
    fun standBy(app: Application) {
        val current = spare
        if (current != null && current.process.isAlive && current.version == DownloadEngine.installedVersion(app)) return
        dismiss()
        val fresh = start(app)
        spare = fresh
        timer.schedule({ dismissIf(fresh) }, KEEP_SPARE_MINUTES, TimeUnit.MINUTES)
    }

    @Synchronized
    private fun dismissIf(old: Spare) {
        if (spare === old) dismiss()
    }

    /** Also needed before the engine's files are replaced. */
    @Synchronized
    fun dismiss() {
        spare?.process?.destroy()
        spare = null
    }

    @Synchronized
    private fun take(app: Application): Spare {
        val ready = spare?.takeIf { it.process.isAlive && it.version == DownloadEngine.installedVersion(app) }
        if (ready == null) dismiss()
        spare = null
        return ready ?: start(app)
    }

    private fun start(app: Application): Spare {
        val base = File(app.noBackupFilesDir, "youtubedl-android")
        val python = File(base, "packages/python/usr")
        val bin = app.applicationInfo.nativeLibraryDir
        val process = ProcessBuilder("$bin/libpython.so", "-c", BOOT, File(base, "yt-dlp/yt-dlp").absolutePath).apply {
            environment().apply {
                put("LD_LIBRARY_PATH", "$python/lib:$base/packages/ffmpeg/usr/lib")
                put("SSL_CERT_FILE", "$python/etc/tls/cert.pem")
                put("PATH", System.getenv("PATH").orEmpty() + ":" + bin)
                put("PYTHONHOME", python.absolutePath)
                put("HOME", python.absolutePath)
                put("TMPDIR", app.cacheDir.absolutePath)
            }
        }.start()
        return Spare(process, DownloadEngine.installedVersion(app), SystemClock.elapsedRealtime())
    }

    /** Runs to the end and returns everything it printed. */
    @Throws(YoutubeDLException::class, InterruptedException::class)
    fun run(app: Application, request: YoutubeDLRequest, id: String, onLine: (String) -> Unit = {}): String {
        val bin = app.applicationInfo.nativeLibraryDir
        val cache = File(app.cacheDir, "engine")
        request.addOption("--cache-dir", cache.absolutePath)
        trim(File(cache, "challenge-solver"))
        request.addOption("--js-runtimes", "quickjs:$bin/libqjs.so")
        request.addOption("--ffmpeg-location", "$bin/libffmpeg.so")

        val worker = take(app)
        val process = worker.process
        running[id] = process
        try {
            val told = SystemClock.elapsedRealtime()
            val input = process.outputStream.bufferedWriter()
            fun tell(line: String) = try {
                input.write(line + "\n")
                input.flush()
            } catch (e: IOException) {
                Log.w("EngineRunner", "Process ended early", e) // Its own error text follows below
            }
            val errors = StringBuffer()
            val errorReader = Thread {
                try {
                    process.errorStream.bufferedReader().forEachLine { errors.append(it).append('\n') }
                } catch (_: IOException) {
                    // Closed because the download was cancelled
                }
            }
            errorReader.start()
            val output = StringBuilder()
            tell(JSONArray(request.buildCommand()).toString())
            process.inputStream.bufferedReader().forEachLine { line ->
                if (line.startsWith(SOLVE)) {
                    val script = File(line.removePrefix(SOLVE))
                    tell(if (PuzzleSolver.solve(app, script, File(script.path + ".out"))) "ok" else "no")
                } else {
                    output.append(line).append('\n')
                    onLine(line)
                }
            }
            val code = process.waitFor()
            errorReader.join()
            Log.i(
                "EngineRunner",
                "Prepared for ${told - worker.startedAt} ms, ran for ${SystemClock.elapsedRealtime() - told} ms, code $code"
            )
            if (code != 0) throw YoutubeDLException(errors.toString())
            return output.toString()
        } finally {
            running.remove(id)
            try { process.outputStream.close() } catch (_: IOException) {}
        }
    }

    /** YouTube changes its puzzle every few days, and each prepared one takes a few MB. */
    private fun trim(folder: File) {
        folder.listFiles()?.sortedByDescending { it.lastModified() }?.drop(4)?.forEach { it.delete() }
    }

    fun stop(id: String) {
        running[id]?.destroy()
    }
}
