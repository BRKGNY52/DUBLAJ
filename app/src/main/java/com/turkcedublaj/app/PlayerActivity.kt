package com.turkcedublaj.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "video_id"
        const val EXTRA_TITLE = "video_title"
        private const val PREFS = "ayarlar"
    }

    private lateinit var playerView: YouTubePlayerView
    private lateinit var subtitle: TextView
    private lateinit var status: TextView
    private lateinit var dubBox: CheckBox
    private lateinit var subBox: CheckBox
    private lateinit var volumeBar: SeekBar

    private var player: YouTubePlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var translator: TurkishTranslator? = null

    // Tüm aşağıdaki durum ana thread'de okunur/yazılır
    private var segments: List<Segment> = emptyList()
    private var lastT = -10.0
    private var lastIdx = -1
    private var shownIdx = -1
    private var speakingIdx = -1
    private var playing = false
    private var translatedCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        playerView = findViewById(R.id.player)
        subtitle = findViewById(R.id.subtitle)
        status = findViewById(R.id.status)
        dubBox = findViewById(R.id.dub)
        subBox = findViewById(R.id.subs)
        volumeBar = findViewById(R.id.volume)

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        dubBox.isChecked = prefs.getBoolean("dub", true)
        subBox.isChecked = prefs.getBoolean("subs", true)
        volumeBar.progress = prefs.getInt("vol", 15)

        dubBox.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean("dub", on).apply()
            if (!on) tts?.stop()
            applyVolume()
        }
        subBox.setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean("subs", on).apply()
            if (!on) subtitle.visibility = View.GONE
        }
        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) = applyVolume()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {
                prefs.edit().putInt("vol", volumeBar.progress).apply()
            }
        })

        val videoId = intent.getStringExtra(EXTRA_ID) ?: run { finish(); return }
        intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }?.let { title = it }

        setupTts()
        setupPlayer(videoId)
        loadAndTranslate(videoId)
    }

    // ---------------- Oynatıcı ----------------

    private fun setupPlayer(videoId: String) {
        lifecycle.addObserver(playerView)
        val options = IFramePlayerOptions.Builder(this)
            .controls(1)
            .ivLoadPolicy(3)
            .build()
        playerView.initialize(object : AbstractYouTubePlayerListener() {
            override fun onReady(youTubePlayer: YouTubePlayer) {
                player = youTubePlayer
                applyVolume()
                youTubePlayer.loadVideo(videoId, 0f)
            }

            override fun onCurrentSecond(youTubePlayer: YouTubePlayer, second: Float) {
                onTime(second.toDouble())
            }

            override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerConstants.PlayerState) {
                playing = state == PlayerConstants.PlayerState.PLAYING
                if (state == PlayerConstants.PlayerState.PAUSED ||
                    state == PlayerConstants.PlayerState.ENDED ||
                    state == PlayerConstants.PlayerState.BUFFERING
                ) {
                    tts?.stop()
                    speakingIdx = -1
                }
            }

            override fun onError(youTubePlayer: YouTubePlayer, error: PlayerConstants.PlayerError) {
                status.text = getString(R.string.player_error, error.name)
            }
        }, options)
    }

    private fun applyVolume() {
        val p = player ?: return
        p.setVolume(if (dubBox.isChecked) volumeBar.progress else 100)
    }

    /** Oynatıcı her zaman bilgisi gönderdiğinde çağrılır */
    private fun onTime(t: Double) {
        if (segments.isEmpty()) { lastT = t; return }

        // İleri/geri sarma algılandı
        if (abs(t - lastT) > 2.5) {
            tts?.stop()
            speakingIdx = -1
            lastIdx = -1
            hideSubtitle()
        }
        lastT = t

        val idx = indexAt(t)
        if (idx >= 0 && idx != lastIdx) {
            lastIdx = idx
            if (t <= segments[idx].end + 0.3) onSegment(idx)
        }

        if (shownIdx >= 0 && t > segments[shownIdx].end + 0.8) hideSubtitle()
    }

    /** start <= t olan son segmentin indeksi (ikili arama) */
    private fun indexAt(t: Double): Int {
        var lo = 0; var hi = segments.size - 1; var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (segments[mid].start <= t) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    private fun onSegment(idx: Int) {
        val seg = segments[idx]
        val tr = seg.turkish
        if (subBox.isChecked) {
            subtitle.text = tr ?: seg.text
            subtitle.alpha = if (tr == null) 0.6f else 1f
            subtitle.visibility = View.VISIBLE
            shownIdx = idx
        }
        if (tr != null && dubBox.isChecked && playing) speak(idx, tr)
    }

    private fun hideSubtitle() {
        subtitle.visibility = View.GONE
        shownIdx = -1
    }

    // ---------------- Türkçe seslendirme ----------------

    private fun setupTts() {
        tts = TextToSpeech(this) { st ->
            if (st != TextToSpeech.SUCCESS) {
                status.text = getString(R.string.tts_fail)
            } else {
                val r = tts?.setLanguage(Locale("tr", "TR"))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    status.text = getString(R.string.tts_no_turkish)
                    try {
                        startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                    } catch (_: Exception) { }
                } else {
                    ttsReady = true
                }
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    val i = utteranceId?.toIntOrNull() ?: return
                    runOnUiThread { speakingIdx = i }
                }
                override fun onDone(utteranceId: String?) {
                    val i = utteranceId?.toIntOrNull() ?: return
                    runOnUiThread { if (speakingIdx == i) speakingIdx = -1 }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread { speakingIdx = -1 }
                }
            })
        }
    }

    private fun speak(idx: Int, text: String) {
        val engine = tts ?: return
        if (!ttsReady) return
        val seg = segments[idx]
        // Bu cümle için ne kadar süre var? (bir sonraki cümleye kadar)
        val nextStart = segments.getOrNull(idx + 1)?.start ?: (seg.end + 2.0)
        val available = (nextStart - seg.start).coerceAtLeast(1.0)
        // Türkçe TTS normal hızda saniyede ~14 karakter okur
        val needed = text.length / 14.0
        val rate = (needed / available).coerceIn(1.0, 1.9)
        engine.setSpeechRate(rate.toFloat())

        // Ses 2+ cümle geride kaldıysa kuyruğu temizleyip yakala
        val mode = if (speakingIdx >= 0 && idx - speakingIdx >= 2) TextToSpeech.QUEUE_FLUSH
        else TextToSpeech.QUEUE_ADD
        engine.speak(text, mode, null, idx.toString())
    }

    // ---------------- Altyazı + çeviri ----------------

    private fun loadAndTranslate(videoId: String) {
        lifecycleScope.launch {
            status.text = getString(R.string.loading_captions)
            val track = try {
                withContext(Dispatchers.IO) { YouTubeRepo.fetchCaptions(videoId) }
            } catch (e: Exception) {
                status.text = getString(R.string.caption_error, e.message ?: e.javaClass.simpleName)
                return@launch
            }
            if (track == null || track.segments.isEmpty()) {
                status.text = getString(R.string.no_captions)
                return@launch
            }

            if (track.isTurkish) {
                track.segments.forEach { it.turkish = it.text }
                segments = track.segments
                status.text = getString(R.string.turkish_captions)
                return@launch
            }

            segments = track.segments
            val tr = TurkishTranslator(track.languageTag)
            translator = tr
            try {
                status.text = getString(R.string.preparing_model)
                tr.prepare()
                translatedCount = 0
                while (true) {
                    val i = nextToTranslate() ?: break
                    val seg = segments[i]
                    seg.turkish = try { tr.translate(seg.text) } catch (e: Exception) { seg.text }
                    translatedCount++
                    if (translatedCount % 5 == 0 || translatedCount == segments.size) {
                        status.text = getString(
                            R.string.translating, track.languageTag,
                            if (track.auto) getString(R.string.auto) else "",
                            translatedCount, segments.size
                        )
                    }
                }
                status.text = getString(R.string.ready, track.languageTag)
            } catch (e: Exception) {
                status.text = getString(R.string.translate_error, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Önce izlenen yerden ileriye doğru çevir (anlık his için), sonra kalanlar */
    private fun nextToTranslate(): Int? {
        val from = indexAt(lastT).coerceAtLeast(0)
        for (i in from until segments.size) if (segments[i].turkish == null) return i
        for (i in 0 until from) if (segments[i].turkish == null) return i
        return null
    }

    // ---------------- Kumanda tuşları (TV) ----------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val p = player
        if (p != null && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                    if (playing) p.pause() else p.play(); return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { p.play(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { p.pause(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    p.seekTo((lastT + 10).toFloat()); return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    p.seekTo((lastT - 10).coerceAtLeast(0.0).toFloat()); return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        translator?.close()
        super.onDestroy()
    }
}
