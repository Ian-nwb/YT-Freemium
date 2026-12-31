package com.freetube.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/** Native search screen: recent searches when empty, live suggestions while typing. */
class SearchOverlay(
    private val context: Context,
    private val root: View,
    private val onSearch: (String) -> Unit
) {
    private data class Row(val text: String, val fromHistory: Boolean)

    private val field: EditText = root.findViewById(R.id.etSearch)
    private val clear: View = root.findViewById(R.id.btnSearchClear)
    private val prefs = context.getSharedPreferences("freetube_search", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val rows = mutableListOf<Row>()
    private val adapter = RowAdapter()
    private val fetch = Runnable { fetchSuggestions(field.text.toString().trim()) }

    private var opened = false
    val isOpen: Boolean get() = opened

    init {
        root.findViewById<RecyclerView>(R.id.recyclerSuggest).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@SearchOverlay.adapter
            itemAnimator = null
        }
        root.findViewById<View>(R.id.btnSearchBack).setOnClickListener { close() }
        clear.setOnClickListener { field.setText("") }
        field.doAfterTextChanged { text ->
            clear.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
            main.removeCallbacks(fetch)
            if (text.isNullOrBlank()) showHistory() else main.postDelayed(fetch, 150)
        }
        field.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || event != null) {
                submit(field.text.toString())
                true
            } else {
                false
            }
        }
    }

    fun open(query: String) {
        opened = true
        root.animate().cancel()
        root.alpha = 0f
        root.visibility = View.VISIBLE
        root.animate().alpha(1f).setDuration(140).start()
        field.setText(query)
        field.setSelection(field.text.length)
        if (query.isBlank()) showHistory()
        field.requestFocus()
        field.post { keyboard().showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }
    }

    fun close() {
        if (!isOpen) return
        main.removeCallbacks(fetch)
        keyboard().hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
        root.animate().alpha(0f).setDuration(120).withEndAction { root.visibility = View.GONE }.start()
        opened = false
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private fun keyboard() = context.getSystemService(InputMethodManager::class.java)

    private fun submit(raw: String) {
        val query = raw.trim()
        if (query.isEmpty()) return
        saveHistory(listOf(query) + history().filterNot { it.equals(query, ignoreCase = true) })
        close()
        onSearch(query)
    }

    private fun history(): List<String> = try {
        val array = JSONArray(prefs.getString("history", "[]"))
        List(array.length()) { array.getString(it) }
    } catch (_: Exception) {
        emptyList()
    }

    private fun saveHistory(items: List<String>) {
        prefs.edit().putString("history", JSONArray(items.take(20)).toString()).apply()
    }

    private fun showHistory() = show(history().map { Row(it, true) })

    private fun show(items: List<Row>) {
        rows.clear()
        rows.addAll(items)
        adapter.notifyDataSetChanged()
    }

    private fun fetchSuggestions(query: String) {
        if (query.isEmpty() || executor.isShutdown) return
        executor.execute {
            val found = try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val conn = URL(
                    "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&oe=utf-8&q=$encoded"
                ).openConnection() as HttpURLConnection
                conn.connectTimeout = 4000
                conn.readTimeout = 4000
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val array = JSONArray(body).getJSONArray(1)
                List(array.length()) { array.getString(it) }
            } catch (_: Exception) {
                emptyList()
            }
            main.post {
                // Ignore answers for text the user has already changed
                if (isOpen && field.text.toString().trim() == query) {
                    val past = history().filter { it.startsWith(query, ignoreCase = true) }.take(3)
                    show(past.map { Row(it, true) } + found.filterNot { it in past }.map { Row(it, false) })
                }
            }
        }
    }

    private inner class RowAdapter : RecyclerView.Adapter<RowAdapter.Holder>() {
        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.ivSuggestIcon)
            val text: TextView = view.findViewById(R.id.tvSuggest)
            val insert: View = view.findViewById(R.id.btnSuggestInsert)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_suggestion, parent, false))

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            holder.icon.setImageResource(if (row.fromHistory) R.drawable.ic_history else R.drawable.ic_search)
            holder.text.text = row.text
            holder.itemView.setOnClickListener { submit(row.text) }
            holder.itemView.setOnLongClickListener {
                if (row.fromHistory) {
                    saveHistory(history() - row.text)
                    val index = rows.indexOf(row)
                    if (index >= 0) {
                        rows.removeAt(index)
                        notifyItemRemoved(index)
                    }
                }
                row.fromHistory
            }
            holder.insert.setOnClickListener {
                field.setText(row.text)
                field.setSelection(field.text.length)
            }
        }
    }
}
