package com.turkcedublaj.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Türkçe seslendirme: erkek konuşmacıya erkek, kadına kadın ses.
 * Gemini sesleri seçiliyse önceden üretilir; hazır değilse veya kota dolarsa
 * cihazın kendi Türkçe sesine geçilir.
 *
 * Tüm public fonksiyonlar ana thread'den çağrılmalıdır.
 */
class Dubber(
    private val context: Context,
    private val prefs: Prefs,
    private val gemini: GeminiClient,
    private val scope: CoroutineScope,
    private val onStatus: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())

    // ---- Cihaz sesi ----
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var maleVoice: Voice? = null
    private var femaleVoice: Voice? = null
    private var deviceSpeakingIdx = -1

    // ---- Gemini sesi ----
    private val cache = ConcurrentHashMap<Double, Pcm>()
    private val requested: MutableSet<Double> =
        Collections.newSetFromMap(ConcurrentHashMap<Double, Boolean>())
    private val synthLimit = Semaphore(2)
    @Volatile private var geminiPausedUntil = 0L
    @Volatile private var failStreak = 0
    private var track: AudioTrack? = null
    private var trackIdx = -1
    private var pending: Triple<Int, Pcm, Double>? = null
    private var finishRunnable: Runnable? = null

    init {
        tts = TextToSpeech(context) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale("tr", "TR"))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    onStatus(context.getString(R.string.tts_no_turkish))
                } else {
                    ttsReady = true
                    pickDeviceVoices()
                }
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {
                        val i = id?.toIntOrNull() ?: return
                        main.post { deviceSpeakingIdx = i }
                    }
                    override fun onDone(id: String?) {
                        val i = id?.toIntOrNull() ?: return
                        main.post { if (deviceSpeakingIdx == i) deviceSpeakingIdx = -1 }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        main.post { deviceSpeakingIdx = -1 }
                    }
                })
            } else {
                onStatus(context.getString(R.string.tts_fail))
            }
        }
    }

    private val useGemini: Boolean
        get() = prefs.voiceEngine == Prefs.VOICE_GEMINI && prefs.hasKey &&
            System.currentTimeMillis() > geminiPausedUntil

    private fun pickDeviceVoices() {
        val all = turkishVoices(tts)
        maleVoice = all.firstOrNull { it.name == prefs.deviceMale } ?: all.getOrNull(0)
        femaleVoice = all.firstOrNull { it.name == prefs.deviceFemale }
            ?: all.firstOrNull { it != maleVoice } ?: all.getOrNull(0)
    }

    /** Segment çevrilir çevrilmez çağrılır: Gemini sesini önceden üretir */
    fun prefetch(seg: Segment) {
        if (!useGemini) return
        val text = seg.turkish ?: return
        if (!requested.add(seg.start)) return
        val voice = if (seg.gender == "female") prefs.geminiFemale else prefs.geminiMale
        scope.launch {
            synthLimit.withPermit {
                if (System.currentTimeMillis() < geminiPausedUntil) {
                    requested.remove(seg.start); return@withPermit
                }
                try {
                    val pcm = withContext(Dispatchers.IO) { gemini.synthesize(text, voice) }
                    cache[seg.start] = pcm
                    failStreak = 0
                } catch (e: Exception) {
                    if (e is GeminiException && e.code == 429) {
                        geminiPausedUntil = System.currentTimeMillis() + 60_000
                        onStatus(context.getString(R.string.tts_quota))
                        requested.remove(seg.start) // kota açılınca tekrar dene
                    } else if (++failStreak >= 3) {
                        // Sürekli hata (model adı, yetki vb.): 10 dk telefon sesine geç
                        geminiPausedUntil = System.currentTimeMillis() + 600_000
                        failStreak = 0
                        onStatus(context.getString(R.string.tts_error, e.message ?: e.javaClass.simpleName))
                    }
                }
            }
        }
    }

    /**
     * Segmentin zamanı geldiğinde çağrılır.
     * @param available bu cümle için kalan süre (sn)
     */
    fun speak(idx: Int, seg: Segment, available: Double) {
        val text = seg.turkish ?: return
        val pcm = if (prefs.voiceEngine == Prefs.VOICE_GEMINI) cache.remove(seg.start) else null
        if (pcm != null) {
            stopDevice()
            playPcm(idx, pcm, available)
        } else {
            speakDevice(idx, text, seg.gender, available)
        }
    }

    // ---------------- Gemini sesi çalma ----------------

    private fun playPcm(idx: Int, pcm: Pcm, available: Double) {
        val speed = (pcm.seconds / available.coerceAtLeast(1.0)).coerceIn(1.0, 1.6)
        if (track != null) {
            if (idx - trackIdx >= 2) {
                stopTrack() // çok geride kaldı, hemen yenisine geç
            } else {
                pending = Triple(idx, pcm, speed) // bitince çal
                return
            }
        }
        startTrack(idx, pcm, speed)
    }

    private fun startTrack(idx: Int, pcm: Pcm, speed: Double) {
        try {
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(pcm.sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build())
                .setBufferSizeInBytes(pcm.data.size.coerceAtLeast(4096))
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            t.write(pcm.data, 0, pcm.data.size)
            try {
                t.playbackParams = PlaybackParams().setSpeed(speed.toFloat())
            } catch (_: Exception) { }
            t.play()
            track = t
            trackIdx = idx
            val ms = (pcm.seconds / speed * 1000).toLong() + 150
            val r = Runnable { onTrackDone() }
            finishRunnable = r
            main.postDelayed(r, ms)
        } catch (e: Exception) {
            track = null
        }
    }

    private fun onTrackDone() {
        stopTrack()
        pending?.let { (i, p, s) ->
            pending = null
            startTrack(i, p, s)
        }
    }

    private fun stopTrack() {
        finishRunnable?.let { main.removeCallbacks(it) }
        finishRunnable = null
        track?.let {
            try { it.stop() } catch (_: Exception) { }
            it.release()
        }
        track = null
        trackIdx = -1
    }

    // ---------------- Cihaz sesi ----------------

    private fun speakDevice(idx: Int, text: String, gender: String, available: Double) {
        val engine = tts ?: return
        if (!ttsReady) return
        val female = gender == "female"
        val v = if (female) femaleVoice else maleVoice
        if (v != null) engine.setVoice(v)
        // Erkek ve kadın için aynı ses düştüyse perde ile ayır
        val sameVoice = maleVoice == null || maleVoice == femaleVoice
        engine.setPitch(if (!sameVoice) 1.0f else if (female) 1.2f else 0.8f)

        val needed = text.length / 14.0
        val rate = (needed / available.coerceAtLeast(1.0)).coerceIn(1.0, 1.9)
        engine.setSpeechRate(rate.toFloat())

        val mode = if (deviceSpeakingIdx >= 0 && idx - deviceSpeakingIdx >= 2) TextToSpeech.QUEUE_FLUSH
        else TextToSpeech.QUEUE_ADD
        engine.speak(text, mode, null, idx.toString())
    }

    private fun stopDevice() {
        tts?.stop()
        deviceSpeakingIdx = -1
    }

    /** Duraklatma / sarma */
    fun stop() {
        pending = null
        stopTrack()
        stopDevice()
    }

    fun release() {
        stop()
        tts?.shutdown()
        tts = null
    }

    companion object {
        fun turkishVoices(tts: TextToSpeech?): List<Voice> = try {
            tts?.voices.orEmpty()
                .filter { it.locale.language == "tr" }
                .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
        } catch (_: Exception) {
            emptyList()
        }
    }
}
