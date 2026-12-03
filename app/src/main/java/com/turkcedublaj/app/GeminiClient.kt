package com.turkcedublaj.app

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class GeminiException(message: String, val code: Int = 0) : IOException(message)

/** Ham ses: 16-bit mono PCM */
class Pcm(val data: ByteArray, val sampleRate: Int) {
    val seconds: Double get() = data.size / 2.0 / sampleRate
}

/**
 * Google Gemini API istemcisi:
 *  - analyzeClip: YouTube videosunun bir bölümünü dinler, konuşmaları yazıya döker,
 *    konuşanın cinsiyetini tahmin eder ve Türkçeye çevirir.
 *  - synthesize: Türkçe metni seçilen sesle seslendirir.
 */
class GeminiClient(private val prefs: Prefs) {

    private val base = "https://generativelanguage.googleapis.com/v1beta/models/"
    private val json = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // ---------------- Sesten çeviri ----------------

    fun analyzeClip(videoId: String, clipStart: Int, clipEnd: Int): List<Segment> {
        val prompt = """
            You are a professional dubbing translator. Listen to the speech in this YouTube video clip.
            The clip covers second $clipStart to second $clipEnd of the full video.
            Transcribe every spoken sentence (any language: Chinese, English, Arabic, etc.) and translate it
            into natural, fluent, spoken Turkish suitable for voice dubbing. Keep translations concise so they
            can be spoken in about the same time as the original.
            Split into sentence-level segments of at most about 8 seconds each.
            For every segment return:
              - start, end: time in seconds measured from the BEGINNING OF THE FULL VIDEO
                (so values must be between $clipStart and $clipEnd),
              - gender: the speaker's apparent gender judged from the voice: "male", "female" or "unknown",
              - speaker: a short speaker label such as "S1", "S2",
              - lang: language code of the original speech (e.g. "zh", "en"),
              - original: the original sentence,
              - turkish: the Turkish translation.
            Ignore music, singing without meaning, and sound effects. If speech is already Turkish, copy it.
            If there is no speech, return an empty array.
        """.trimIndent()

        val segmentSchema = JSONObject()
            .put("type", "OBJECT")
            .put("properties", JSONObject()
                .put("start", JSONObject().put("type", "NUMBER"))
                .put("end", JSONObject().put("type", "NUMBER"))
                .put("gender", JSONObject().put("type", "STRING")
                    .put("enum", JSONArray(listOf("male", "female", "unknown"))))
                .put("speaker", JSONObject().put("type", "STRING"))
                .put("lang", JSONObject().put("type", "STRING"))
                .put("original", JSONObject().put("type", "STRING"))
                .put("turkish", JSONObject().put("type", "STRING")))
            .put("required", JSONArray(listOf("start", "end", "gender", "turkish")))

        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject()
                    .put("fileData", JSONObject()
                        .put("fileUri", "https://www.youtube.com/watch?v=$videoId"))
                    .put("videoMetadata", JSONObject()
                        .put("startOffset", "${clipStart}s")
                        .put("endOffset", "${clipEnd}s")
                        .put("fps", 0.2)))
                .put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject()
                .put("temperature", 0.2)
                .put("mediaResolution", "MEDIA_RESOLUTION_LOW")
                .put("responseMimeType", "application/json")
                .put("responseSchema", JSONObject().put("type", "ARRAY").put("items", segmentSchema)))

        val resp = post(prefs.model, body)
        val text = collectText(resp)
        if (text.isBlank()) return emptyList()

        val arr = JSONArray(stripFences(text))
        val raw = ArrayList<Segment>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val tr = o.optString("turkish").trim()
            if (tr.isEmpty()) continue
            val s = o.optDouble("start", Double.NaN)
            val e = o.optDouble("end", Double.NaN)
            if (s.isNaN()) continue
            raw.add(Segment(
                start = s,
                end = if (e.isNaN() || e <= s) s + 3.0 else e,
                text = o.optString("original").trim().ifEmpty { tr },
                turkish = tr,
                gender = o.optString("gender", "unknown")
            ))
        }
        return normalizeTimes(raw, clipStart, clipEnd)
    }

    /** Model zamanları klibin başına göre verdiyse tam videoya göre düzelt */
    private fun normalizeTimes(segs: List<Segment>, clipStart: Int, clipEnd: Int): List<Segment> {
        if (segs.isEmpty()) return segs
        val len = (clipEnd - clipStart).toDouble()
        val relative = clipStart > 0 &&
            segs.all { it.start < clipStart - 1 } &&
            segs.maxOf { it.start } <= len + 3
        val shift = if (relative) clipStart.toDouble() else 0.0
        return segs.map {
            val s = (it.start + shift).coerceIn(clipStart.toDouble(), clipEnd.toDouble())
            val e = (it.end + shift).coerceIn(s + 0.5, clipEnd + 5.0)
            it.copy(start = s, end = e)
        }.sortedBy { it.start }
    }

    // ---------------- Türkçe seslendirme ----------------

    fun synthesize(text: String, voiceName: String): Pcm {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("text", "Bu Türkçe metni doğal bir dublaj sesiyle oku: $text")))))
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject()
                    .put("voiceConfig", JSONObject()
                        .put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName)))))

        val resp = post(prefs.ttsModel, body)
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
            ?: throw GeminiException("Seslendirme yanıtı boş")
        for (i in 0 until parts.length()) {
            val inline = parts.getJSONObject(i).optJSONObject("inlineData") ?: continue
            val mime = inline.optString("mimeType")
            val bytes = Base64.decode(inline.getString("data"), Base64.DEFAULT)
            return toPcm(bytes, mime)
        }
        throw GeminiException("Seslendirme yanıtında ses yok")
    }

    private fun toPcm(bytes: ByteArray, mime: String): Pcm {
        val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
        // WAV gelirse başlığı atla
        if (bytes.size > 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") {
            val wavRate = (bytes[24].toInt() and 0xFF) or ((bytes[25].toInt() and 0xFF) shl 8) or
                ((bytes[26].toInt() and 0xFF) shl 16) or ((bytes[27].toInt() and 0xFF) shl 24)
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val size = (bytes[pos + 4].toInt() and 0xFF) or ((bytes[pos + 5].toInt() and 0xFF) shl 8) or
                    ((bytes[pos + 6].toInt() and 0xFF) shl 16) or ((bytes[pos + 7].toInt() and 0xFF) shl 24)
                if (id == "data") {
                    val end = minOf(bytes.size, pos + 8 + size.coerceAtLeast(0))
                    return Pcm(bytes.copyOfRange(pos + 8, end), if (wavRate > 0) wavRate else rate)
                }
                pos += 8 + size.coerceAtLeast(0)
            }
            return Pcm(bytes.copyOfRange(44, bytes.size), if (wavRate > 0) wavRate else rate)
        }
        return Pcm(bytes, rate)
    }

    // ---------------- Ortak ----------------

    private fun post(model: String, body: JSONObject): JSONObject {
        val key = prefs.apiKey
        if (key.isEmpty()) throw GeminiException("Gemini API anahtarı girilmemiş (Ayarlar)")
        val req = Request.Builder()
            .url("$base$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody(json))
            .build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = try {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                } catch (_: Exception) { null }
                throw GeminiException(
                    when (r.code) {
                        429 -> "Gemini kotası doldu, biraz bekleyin (429)"
                        400, 403 -> "Gemini hatası ${r.code}: ${msg ?: text.take(200)}"
                        else -> "Gemini hatası ${r.code}: ${msg ?: r.message}"
                    }, r.code
                )
            }
            return JSONObject(text)
        }
    }

    private fun collectText(resp: JSONObject): String {
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text"))
        }
        return sb.toString()
    }

    private fun stripFences(s: String): String =
        s.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
}
