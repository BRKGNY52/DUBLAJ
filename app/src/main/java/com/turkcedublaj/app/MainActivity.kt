package com.turkcedublaj.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var input: AutoCompleteTextView
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private var results: List<VideoItem> = emptyList()
    private var suggestJob: Job? = null
    private var ignoreTextChange = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        input = findViewById(R.id.input)
        list = findViewById(R.id.results)
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)

        findViewById<Button>(R.id.go).setOnClickListener { submit() }
        findViewById<Button>(R.id.settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO || enter) {
                submit(); true
            } else false
        }
        input.setOnItemClickListener { parent, _, pos, _ ->
            val q = parent.getItemAtPosition(pos)?.toString() ?: return@setOnItemClickListener
            ignoreTextChange = true
            input.setText(q)
            input.setSelection(q.length)
            ignoreTextChange = false
            search(q)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!ignoreTextChange) loadSuggestions(s?.toString().orEmpty())
            }
        })
        list.setOnItemClickListener { _, _, pos, _ ->
            results.getOrNull(pos)?.let { openPlayer(it.id, it.title) }
        }

        handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        if (results.isEmpty()) {
            status.text = if (Prefs(this).hasKey) getString(R.string.intro)
            else getString(R.string.intro) + "\n\n" + getString(R.string.intro_key)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** YouTube uygulamasından "Paylaş" ile gelen linki aç */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val id = YouTubeRepo.extractVideoId(text)
        if (id != null) openPlayer(id, "") else input.setText(text)
    }

    private fun loadSuggestions(q: String) {
        suggestJob?.cancel()
        if (q.length < 2 || YouTubeRepo.extractVideoId(q) != null) return
        suggestJob = lifecycleScope.launch {
            delay(300)
            val s = withContext(Dispatchers.IO) { YouTubeRepo.suggestions(q) }
            if (s.isEmpty() || input.text.toString() != q) return@launch
            input.setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, s))
            if (input.hasFocus()) input.showDropDown()
        }
    }

    private fun submit() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        val id = YouTubeRepo.extractVideoId(text)
        if (id != null) {
            openPlayer(id, "")
            return
        }
        search(text)
    }

    private fun search(query: String) {
        suggestJob?.cancel()
        input.dismissDropDown()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(input.windowToken, 0)
        progress.visibility = View.VISIBLE
        status.text = getString(R.string.searching)
        lifecycleScope.launch {
            try {
                val found = withContext(Dispatchers.IO) { YouTubeRepo.search(query) }
                results = found
                list.adapter = VideoAdapter(this@MainActivity, found)
                // Sonuç gelince arama alanı yukarı çıksın, liste ekranı doldursun
                findViewById<View>(R.id.top_space).visibility =
                    if (found.isEmpty()) View.VISIBLE else View.GONE
                status.text = if (found.isEmpty()) getString(R.string.no_results) else ""
                if (found.isNotEmpty()) list.requestFocus()
            } catch (e: Exception) {
                status.text = getString(R.string.search_error, e.message ?: e.javaClass.simpleName)
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    private fun openPlayer(id: String, title: String) {
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra(PlayerActivity.EXTRA_ID, id)
                .putExtra(PlayerActivity.EXTRA_TITLE, title)
        )
    }

    /** YouTube tarzı sonuç satırı: küçük resim + başlık + kanal/süre */
    private class VideoAdapter(context: Context, items: List<VideoItem>) :
        ArrayAdapter<VideoItem>(context, R.layout.item_video, items) {

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_video, parent, false)
            val item = getItem(position)!!
            v.findViewById<ImageView>(R.id.thumb).load("https://i.ytimg.com/vi/${item.id}/mqdefault.jpg")
            v.findViewById<TextView>(R.id.title).text = item.title
            v.findViewById<TextView>(R.id.meta).text = "${item.channel}  •  ${formatDuration(item.durationSec)}"
            return v
        }

        private fun formatDuration(sec: Long): String {
            if (sec <= 0) return "canlı"
            val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }
    }
}
