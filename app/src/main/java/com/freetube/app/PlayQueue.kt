package com.freetube.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Videos the user lined up. They come before whatever YouTube would play next. Main thread only. */
object PlayQueue {

    data class Item(val id: String, val title: String) {
        val url: String get() = YouTubeUrls.watch(id)
    }

    private const val KEY = "items"
    private val list = mutableListOf<Item>()
    private var store: SharedPreferences? = null

    val items: List<Item> get() = list.toList()
    val size: Int get() = list.size

    fun restore(context: Context) {
        val prefs = context.getSharedPreferences("play_queue", Context.MODE_PRIVATE)
        store = prefs
        list.clear()
        try {
            val saved = JSONArray(prefs.getString(KEY, "[]"))
            for (i in 0 until saved.length()) {
                val o = saved.getJSONObject(i)
                list += Item(o.getString("id"), o.getString("title"))
            }
        } catch (_: JSONException) {
            list.clear()
        }
    }

    /** A video that is in the queue already moves instead of being there twice. */
    fun add(item: Item, first: Boolean) {
        list.removeAll { it.id == item.id }
        if (first) list.add(0, item) else list.add(item)
        save()
    }

    fun takeFirst(): Item? = list.removeFirstOrNull()?.also { save() }

    /** Starts from this one: those before it are dropped, as they were skipped. */
    fun takeFrom(index: Int): Item? {
        if (index !in list.indices) return null
        repeat(index) { list.removeAt(0) }
        return takeFirst()
    }

    fun remove(index: Int) {
        if (index in list.indices) list.removeAt(index)
        save()
    }

    fun move(from: Int, to: Int) {
        if (from in list.indices && to in list.indices) list.add(to, list.removeAt(from))
        save()
    }

    fun clear() {
        list.clear()
        save()
    }

    private fun save() {
        val out = JSONArray()
        list.forEach { out.put(JSONObject().put("id", it.id).put("title", it.title)) }
        store?.edit()?.putString(KEY, out.toString())?.apply()
    }
}
