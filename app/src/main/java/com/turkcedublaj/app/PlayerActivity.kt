package com.turkcedublaj.app

import android.os.Bundle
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "video_id"
        const val EXTRA_TITLE = "video_title"

        // Sesten çeviri parçaları: ilk parça kısa (hızlı başlasın), sonrakiler 60 sn
        private const val FIRST_CHUNK = 30
        private const val CHUNK = 60
        private fun chunkStart(k: Int) = if (k == 0) 0 else FIRST_CHUNK + (k - 1) * CHUNK
        private fun chunkIndexFor(t: Double) =
            if (t < FIRST_CHUNK) 0 else 1 + ((t - FIRST_CHUNK) / CHUNK).toInt()
    }

    private lateinit var prefs: Prefs
    private lateinit var gemini: GeminiClient
    private lateinit var dubber: Dubber

    private lateinit var playerView: YouTubePlayerView
    private lateinit var subtitle: TextView
    private lateinit var status: TextView
    private lateinit var dubBox: CheckBox
    private lateinit var subBox: CheckBox
    private lateinit var volumeBar: SeekBar

    private lateinit var videoId: String
    private var player: YouTubePlayer? = null
    private var translator: TurkishTranslator? = null

    // Aşağıdaki durum yalnızca ana thread'de değiştirilir
    private var segments: List<Segment> = emptyList()
    private var lastT = -10.0
    private var lastIdx = -1
    private var shownIdx = -1
    private var playing = false
    private var duration = 0.0
    private var holdUntilReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        prefs = Prefs(this)
        gemini = GeminiClient(prefs)
        dubber = Dubber(this, prefs, gemini, lifecycleScope) { msg -> runOnUiThread { status.text = msg } }

        playerView = findViewById(R.id.player)
        subtitle = findViewById(R.id.subtitle)
        status = findViewById(R.id.status)
        dubBox = findViewById(R.id.dub)
        subBox = findViewById(R.id.subs)
        volumeBar = findViewById(R.id.volume)

        dubBox.isChecked = prefs.dub
        subBox.isChecked = prefs.subs
        volumeBar.progress = prefs.origVolume

        dubBox.setOnCheckedChangeListener { _, on ->
            prefs.dub = on
            if (!on) dubber.stop()
            applyVolume()
        }
        subBox.setOnCheckedChangeListener { _, on ->
            prefs.subs = on
            if (!on) hideSubtitle()
        }
        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) = applyVolume()
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { prefs.origVolume = volumeBar.progress }
        })

        videoId = intent.getStringExtra(EXTRA_ID) ?: run { finish(); return }
        intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }?.let { title = it }

        setupPlayer()
        startTranslation()
        startPrefetchLoop()
    }

    // ---------------- Oynatıcı ----------------

    private fun setupPlayer() {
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

            override fun onVideoDuration(youTubePlayer: YouTubePlayer, duration: Float) {
                this@PlayerActivity.duration = duration.toDouble()
            }

            override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerConstants.PlayerState) {
                playing = state == PlayerConstants.PlayerState.PLAYING
                if (playing && holdUntilReady) {
                    youTubePlayer.pause() // ilk çeviri hazır olana kadar bekle
                    return
                }
                if (state == PlayerConstants.PlayerState.PAUSED ||
                    state == PlayerConstants.PlayerState.ENDED ||
                    state == PlayerConstants.PlayerState.BUFFERING
                ) dubber.stop()
            }

            override fun onError(youTubePlayer: YouTubePlayer, error: PlayerConstants.PlayerError) {
                status.text = getString(R.string.player_error, error.name)
            }
        }, options)
    }

    private fun applyVolume() {
        player?.setVolume(if (dubBox.isChecked) volumeBar.progress else 100)
    }

    private fun onTime(t: Double) {
        if (abs(t - lastT) > 2.5) { // ileri/geri sarma
            dubber.stop()
            lastIdx = -1
            hideSubtitle()
        }
        lastT = t
        if (segments.isEmpty()) return

        val idx = indexAt(t)
        if (idx >= 0 && idx != lastIdx) {
            lastIdx = idx
            if (t <= segments[idx].end + 0.3) onSegment(idx)
        }
        if (shownIdx in segments.indices && t > segments[shownIdx].end + 0.8) hideSubtitle()
    }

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
        if (tr != null && dubBox.isChecked && playing) {
            val nextStart = segments.getOrNull(idx + 1)?.start ?: (seg.end + 2.0)
            dubber.speak(idx, seg, nextStart - seg.start)
        }
    }

    private fun hideSubtitle() {
        subtitle.visibility = View.GONE
        shownIdx = -1
    }

    /** Önümüzdeki ~45 saniyenin Gemini seslerini önceden hazırla */
    private fun startPrefetchLoop() {
        lifecycleScope.launch {
            while (isActive) {
                if (dubBox.isChecked && prefs.voiceEngine == Prefs.VOICE_GEMINI && prefs.hasKey) {
                    val from = lastT.coerceAtLeast(0.0)
                    for (s in segments) {
                        if (s.start + 1 >= from && s.start <= from + 45 && s.turkish != null) {
                            dubber.prefetch(s)
                        }
                    }
                }
                delay(1000)
            }
        }
    }

    // ---------------- Çeviri kaynağını seç ----------------

    private fun startTranslation() {
        lifecycleScope.launch {
            val source = prefs.source
            var track: CaptionTrack? = null
            if (source != Prefs.SOURCE_AUDIO) {
                status.text = getString(R.string.loading_captions)
                track = try {
                    withContext(Dispatchers.IO) { YouTubeRepo.fetchCaptions(videoId) }
                } catch (e: Exception) {
                    null
                }
            }

            when {
                track != null && track.segments.isNotEmpty() -> runCaptionMode(track)
                source == Prefs.SOURCE_CAPTIONS -> status.text = getString(R.string.no_captions)
                !prefs.hasKey -> status.text = getString(R.string.need_key)
                else -> runAudioMode()
            }
        }
    }

    // ---------------- Mod 1: altyazıdan çeviri (ücretsiz) ----------------

    private suspend fun runCaptionMode(track: CaptionTrack) {
        if (track.isTurkish) {
            track.segments.forEach { it.turkish = it.text }
            segments = track.segments
            status.text = getString(R.string.turkish_captions)
            return
        }
        segments = track.segments
        val tr = TurkishTranslator(track.languageTag)
        translator = tr
        try {
            status.text = getString(R.string.preparing_model)
            tr.prepare()
            var done = 0
            while (true) {
                val i = nextToTranslate() ?: break
                val seg = segments[i]
                seg.turkish = try { tr.translate(seg.text) } catch (e: Exception) { seg.text }
                done++
                if (done % 5 == 0 || done == segments.size) {
                    status.text = getString(
                        R.string.translating, track.languageTag,
                        if (track.auto) getString(R.string.auto) else "", done, segments.size
                    )
                }
            }
            status.text = getString(R.string.ready_captions, track.languageTag)
        } catch (e: Exception) {
            status.text = getString(R.string.translate_error, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun nextToTranslate(): Int? {
        val from = indexAt(lastT).coerceAtLeast(0)
        for (i in from until segments.size) if (segments[i].turkish == null) return i
        for (i in 0 until from) if (segments[i].turkish == null) return i
        return null
    }

    // ---------------- Mod 2: sesten çeviri (Gemini) ----------------

    private suspend fun runAudioMode() {
        val done = HashSet<Int>()
        val failures = HashMap<Int, Int>()
        holdUntilReady = true
        player?.pause()
        status.text = getString(R.string.audio_first)

        while (lifecycleScope.isActive) {
            val current = chunkIndexFor(lastT.coerceAtLeast(0.0))
            // İzlenen parça ve bir sonraki parça hazır olsun
            val target = (current..current + 1).firstOrNull { k ->
                k !in done && (failures[k] ?: 0) < 3 && (duration <= 0 || chunkStart(k) < duration)
            }
            if (target == null) {
                if (duration > 0 && chunkStart(current + 1) >= duration && done.isNotEmpty()) {
                    status.text = getString(R.string.ready_audio)
                }
                delay(1000)
                continue
            }

            val s = chunkStart(target)
            var e = chunkStart(target + 1)
            if (duration > 0) e = minOf(e, kotlin.math.ceil(duration).toInt())
            status.text = getString(R.string.audio_working, mmss(s), mmss(e))
            try {
                val newSegs = withContext(Dispatchers.IO) { gemini.analyzeClip(videoId, s, e) }
                segments = (segments.filter { it.start < s || it.start >= e } + newSegs)
                    .sortedBy { it.start }
                if (s <= lastT) lastIdx = -1
                done.add(target)
                status.text = getString(R.string.audio_ok, mmss(e), newSegs.size)
                if (holdUntilReady) {
                    holdUntilReady = false
                    player?.play()
                }
            } catch (ex: Exception) {
                failures[target] = (failures[target] ?: 0) + 1
                status.text = getString(R.string.audio_error, ex.message ?: ex.javaClass.simpleName)
                val code = (ex as? GeminiException)?.code ?: 0
                if (holdUntilReady && failures[target]!! >= 3) {
                    holdUntilReady = false
                    player?.play()
                }
                if (target == 0 && (code == 400 || code == 403 || code == 404) && failures[target]!! >= 2) {
                    // Anahtar/model/video sorunu: videoyu bekletme, orijinal sesle oynat
                    holdUntilReady = false
                    player?.play()
                    return
                }
                delay(if (code == 429) 30_000L else 4_000L)
            }
        }
    }

    private fun mmss(sec: Int) = "%d:%02d".format(sec / 60, sec % 60)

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
        if (::dubber.isInitialized) dubber.release()
        translator?.close()
        super.onDestroy()
    }
}
