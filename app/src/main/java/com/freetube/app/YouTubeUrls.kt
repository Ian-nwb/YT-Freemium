package com.freetube.app

import android.net.Uri

/** URL rules shared by the player, the browse surface and incoming links. */
object YouTubeUrls {

    private const val BASE = "https://m.youtube.com"

    fun watch(id: String) = "$BASE/watch?v=$id"

    fun isYouTubeHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return h == "youtube.com" || h.endsWith(".youtube.com")
    }

    /** YouTube plus the Google hosts that sign-in and consent pages use. */
    fun isInAppHost(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return isYouTubeHost(h) || h == "youtu.be" || h == "accounts.google.com" ||
            h == "consent.google.com" || h == "myaccount.google.com" ||
            h.startsWith("accounts.google.") || h == "accounts.youtube.com"
    }

    /** Google's "unusual traffic" check has to be answered in the app, or the video never opens. */
    fun staysInApp(uri: Uri): Boolean =
        isInAppHost(uri.host) ||
            (uri.host?.lowercase() == "www.google.com" && uri.path?.startsWith("/sorry") == true)

    /** Turns any YouTube link into its m.youtube.com form, or null if it isn't a YouTube link. */
    fun normalize(raw: String): String? {
        val uri = try { Uri.parse(raw.trim()) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase() ?: return null
        val segments = uri.pathSegments
        val id = when {
            host == "youtu.be" -> segments.firstOrNull() ?: return null
            !isYouTubeHost(host) -> return null
            segments.size >= 2 && (segments[0] == "live" || segments[0] == "embed") -> segments[1]
            else -> return uri.buildUpon().scheme("https").encodedAuthority("m.youtube.com").build().toString()
        }
        val watch = Uri.parse("$BASE/watch").buildUpon().appendQueryParameter("v", id)
        listOf("list", "t").forEach { key ->
            uri.getQueryParameter(key)?.let { watch.appendQueryParameter(key, it) }
        }
        return watch.build().toString()
    }

    fun isShorts(url: String): Boolean {
        val path = pathOf(url)
        return path == "/shorts" || path.startsWith("/shorts/")
    }

    fun isVideo(url: String): Boolean {
        val path = pathOf(url)
        return path == "/watch" || isShorts(url)
    }

    fun videoId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val uri = Uri.parse(url)
            uri.getQueryParameter("v")?.takeIf { it.isNotBlank() }
                ?: uri.pathSegments.takeIf { it.size >= 2 && it[0] == "shorts" }?.get(1)
        } catch (_: Exception) {
            null
        }
    }

    fun search(query: String): String =
        Uri.parse("$BASE/results").buildUpon()
            .appendQueryParameter("search_query", query.trim()).build().toString()

    fun searchQuery(url: String?): String? {
        if (url == null || pathOf(url) != "/results") return null
        return try {
            Uri.parse(url).getQueryParameter("search_query")
        } catch (_: Exception) {
            null
        }
    }

    private fun pathOf(url: String): String =
        try { Uri.parse(url).path.orEmpty().trimEnd('/') } catch (_: Exception) { "" }
}
