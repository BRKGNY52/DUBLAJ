package com.turkcedublaj.app

/** Bir altyazı parçası. Süreler saniye cinsinden. */
data class Segment(
    val start: Double,
    val end: Double,
    val text: String,
    @Volatile var turkish: String? = null,
    /** "male", "female" veya "unknown" */
    val gender: String = "unknown"
)

/**
 * YouTube altyazı dosyalarını (srv1, srv3, WebVTT) okur ve
 * seslendirmeye uygun cümlelere birleştirir. Android'e bağımlı değildir.
 */
object CaptionParser {

    fun parse(raw: String): List<Segment> {
        val body = raw.trimStart('﻿', ' ', '\n', '\r', '\t')
        val segs = when {
            body.startsWith("WEBVTT") -> parseVtt(body)
            body.contains("<transcript") -> parseSrv1(body)
            body.contains("<timedtext") -> parseSrv3(body)
            else -> emptyList()
        }
        return segs.filter { it.text.isNotBlank() }.sortedBy { it.start }
    }

    // <text start="1.2" dur="3.4">metin</text>
    private val srv1Regex = Regex(
        """<text\s+start="([\d.]+)"(?:\s+dur="([\d.]+)")?[^>]*>(.*?)</text>""",
        RegexOption.DOT_MATCHES_ALL
    )

    fun parseSrv1(xml: String): List<Segment> = srv1Regex.findAll(xml).map { m ->
        val start = m.groupValues[1].toDouble()
        val dur = m.groupValues[2].toDoubleOrNull() ?: 2.0
        Segment(start, start + dur, clean(m.groupValues[3]))
    }.toList()

    // <p t="1234" d="2000">metin veya <s>kelime</s></p>
    private val srv3Regex = Regex(
        """<p\s+t="(\d+)"(?:\s+d="(\d+)")?[^>]*>(.*?)</p>""",
        RegexOption.DOT_MATCHES_ALL
    )

    fun parseSrv3(xml: String): List<Segment> = srv3Regex.findAll(xml).map { m ->
        val start = m.groupValues[1].toLong() / 1000.0
        val dur = (m.groupValues[2].toLongOrNull() ?: 2000L) / 1000.0
        Segment(start, start + dur, clean(m.groupValues[3]))
    }.toList()

    private val vttTime = Regex(
        """((?:\d+:)?\d{1,2}:\d{2}[.,]\d{3})\s*-->\s*((?:\d+:)?\d{1,2}:\d{2}[.,]\d{3})"""
    )

    fun parseVtt(vtt: String): List<Segment> {
        // Satır satır oku: zaman satırı yeni ipucu başlatır, sonraki satırlar metindir.
        data class Cue(val start: Double, val end: Double, val lines: MutableList<String>)
        val cues = ArrayList<Cue>()
        for (line in vtt.replace("\r", "").lines()) {
            val m = vttTime.find(line)
            if (m != null) {
                cues.add(Cue(vttSeconds(m.groupValues[1]), vttSeconds(m.groupValues[2]), ArrayList()))
            } else if (cues.isNotEmpty()) {
                val c = clean(line)
                if (c.isNotBlank()) cues.last().lines.add(c)
            }
        }
        val out = ArrayList<Segment>()
        var lastLine = ""
        for (cue in cues) {
            // Otomatik altyazılarda her satır bir sonraki ipucunda tekrar eder; tekrarları at.
            val fresh = cue.lines.filter { it != lastLine }
            if (fresh.isEmpty()) continue
            lastLine = fresh.last()
            out.add(Segment(cue.start, cue.end, fresh.joinToString(" ")))
        }
        return out
    }

    private fun vttSeconds(s: String): Double {
        val p = s.replace(',', '.').split(":")
        return when (p.size) {
            3 -> p[0].toInt() * 3600 + p[1].toInt() * 60 + p[2].toDouble()
            else -> p[0].toInt() * 60 + p[1].toDouble()
        }
    }

    private val tagRegex = Regex("<[^>]+>")
    private val numEntity = Regex("&#(x?)([0-9a-fA-F]+);")

    fun clean(s: String): String {
        var t = s
        // srv1'de varlıklar iki kez kodlanmış olabilir (&amp;#39;), iki tur çöz
        repeat(2) {
            t = t.replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&nbsp;", " ")
            t = numEntity.replace(t) { m ->
                val radix = if (m.groupValues[1].isNotEmpty()) 16 else 10
                m.groupValues[2].toIntOrNull(radix)?.let { String(Character.toChars(it)) } ?: ""
            }
        }
        t = tagRegex.replace(t, "")
        t = t.replace("\n", " ").replace(Regex("\\[[^\\]]*\\]"), " ") // [Müzik] vb.
        return t.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Parçaları seslendirmeye uygun cümlelere birleştirir.
     * Noktalama varsa ona göre, yoksa süre/kelime sınırına göre böler.
     */
    fun mergeSentences(
        segs: List<Segment>,
        maxSeconds: Double = 7.0,
        maxWords: Int = 24,
        maxGap: Double = 1.2
    ): List<Segment> {
        val out = ArrayList<Segment>()
        var start = 0.0
        var end = 0.0
        val sb = StringBuilder()
        var words = 0

        fun flush() {
            if (sb.isNotBlank()) out.add(Segment(start, end, sb.toString().trim()))
            sb.clear(); words = 0
        }

        for ((i, s) in segs.withIndex()) {
            if (sb.isEmpty()) { start = s.start; end = s.end }
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(s.text)
            words += s.text.split(' ').size
            end = maxOf(end, s.end)
            val next = segs.getOrNull(i + 1)
            val endsSentence = s.text.trimEnd().lastOrNull()?.let { it in ".?!…" } == true
            val gapBig = next != null && next.start - s.end > maxGap
            if (next == null || endsSentence || gapBig ||
                end - start >= maxSeconds || words >= maxWords
            ) flush()
        }
        // Bitiş zamanı bir sonraki cümlenin başlangıcını geçmesin
        for (i in 0 until out.size - 1) {
            val a = out[i]
            val nextStart = out[i + 1].start
            if (a.end > nextStart) out[i] = a.copy(end = nextStart)
        }
        return out
    }
}
