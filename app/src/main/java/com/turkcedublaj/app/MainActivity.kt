package com.turkcedublaj.app

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var input: EditText
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private var results: List<VideoItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        input = findViewById(R.id.input)
        list = findViewById(R.id.results)
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)

        findViewById<Button>(R.id.go).setOnClickListener { submit() }
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO || enter) {
                submit(); true
            } else false
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            results.getOrNull(pos)?.let { openPlayer(it.id, it.title) }
        }

        handleShare(intent)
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
        progress.visibility = View.VISIBLE
        status.text = getString(R.string.searching)
        lifecycleScope.launch {
            try {
                val found = withContext(Dispatchers.IO) { YouTubeRepo.search(query) }
                results = found
                list.adapter = ArrayAdapter(
                    this@MainActivity,
                    R.layout.item_video,
                    R.id.title,
                    found.map { "${it.title}\n${it.channel}  •  ${formatDuration(it.durationSec)}" }
                )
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

    private fun formatDuration(sec: Long): String {
        if (sec <= 0) return "canlı"
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
