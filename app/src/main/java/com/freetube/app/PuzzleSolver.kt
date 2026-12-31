package com.freetube.app

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptSandbox
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs yt-dlp's own script for YouTube's puzzle in the phone's web view engine. QuickJS, which comes
 * with yt-dlp here, reads JavaScript step by step; the web view turns it into machine code first.
 */
object PuzzleSolver {

    /** False when this phone can't do it, which leaves it to QuickJS. */
    @Synchronized
    fun solve(app: Application, script: File, answer: File): Boolean {
        if (!JavaScriptSandbox.isSupported()) return false
        val started = SystemClock.elapsedRealtime()
        return try {
            JavaScriptSandbox.createConnectedInstanceAsync(app).get(5, TimeUnit.SECONDS).use { sandbox ->
                // Without this only about 1 MB fits, and the script is several
                if (!sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) return false
                sandbox.createIsolate(IsolateStartupParameters()).use { isolate ->
                    val code = "var __out = []; globalThis.console = { log: function(x) { __out.push(String(x)); } };\n" +
                        // Part of browsers, but not of the bare engine
                        "globalThis.structuredClone ??= function(x) { return JSON.parse(JSON.stringify(x)); };\n" +
                        script.readText() + "\n;__out.join('\\n');"
                    answer.writeText(isolate.evaluateJavaScriptAsync(code).get(20, TimeUnit.SECONDS))
                }
            }
            Log.i("PuzzleSolver", "Solved in ${SystemClock.elapsedRealtime() - started} ms")
            answer.length() > 0
        } catch (e: Exception) {
            Log.w("PuzzleSolver", "Leaving it to QuickJS: ${e.toString().take(300)}")
            false
        }
    }
}
