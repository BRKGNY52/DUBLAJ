package com.turkcedublaj.app

import android.content.Context
import android.content.SharedPreferences

/** Uygulama ayarları. API anahtarı yalnızca bu cihazda saklanır. */
class Prefs(context: Context) {
    private val p: SharedPreferences =
        context.getSharedPreferences("ayarlar", Context.MODE_PRIVATE)

    companion object {
        const val SOURCE_AUTO = "auto"       // altyazı varsa altyazı, yoksa ses
        const val SOURCE_CAPTIONS = "captions"
        const val SOURCE_AUDIO = "audio"

        const val VOICE_GEMINI = "gemini"
        const val VOICE_DEVICE = "device"

        const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_TTS_MODEL = "gemini-3.8-flash-lite-tts"
        const val DEFAULT_MALE = "Charon"
        const val DEFAULT_FEMALE = "Kore"
    }

    var apiKey: String
        get() = p.getString("api_key", "")!!.trim()
        set(v) = p.edit().putString("api_key", v.trim()).apply()

    var source: String
        get() = p.getString("source", SOURCE_AUTO)!!
        set(v) = p.edit().putString("source", v).apply()

    var voiceEngine: String
        get() = p.getString("voice_engine", VOICE_GEMINI)!!
        set(v) = p.edit().putString("voice_engine", v).apply()

    var model: String
        get() = p.getString("model", DEFAULT_MODEL)!!.ifBlank { DEFAULT_MODEL }
        set(v) = p.edit().putString("model", v.trim()).apply()

    var ttsModel: String
        get() = p.getString("tts_model", DEFAULT_TTS_MODEL)!!.ifBlank { DEFAULT_TTS_MODEL }
        set(v) = p.edit().putString("tts_model", v.trim()).apply()

    var geminiMale: String
        get() = p.getString("gemini_male", DEFAULT_MALE)!!.ifBlank { DEFAULT_MALE }
        set(v) = p.edit().putString("gemini_male", v.trim()).apply()

    var geminiFemale: String
        get() = p.getString("gemini_female", DEFAULT_FEMALE)!!.ifBlank { DEFAULT_FEMALE }
        set(v) = p.edit().putString("gemini_female", v.trim()).apply()

    /** Cihaz seslendirme motorundaki ses adları (boş = otomatik) */
    var deviceMale: String
        get() = p.getString("device_male", "")!!
        set(v) = p.edit().putString("device_male", v).apply()

    var deviceFemale: String
        get() = p.getString("device_female", "")!!
        set(v) = p.edit().putString("device_female", v).apply()

    var dub: Boolean
        get() = p.getBoolean("dub", true)
        set(v) = p.edit().putBoolean("dub", v).apply()

    var subs: Boolean
        get() = p.getBoolean("subs", true)
        set(v) = p.edit().putBoolean("subs", v).apply()

    var origVolume: Int
        get() = p.getInt("vol", 15)
        set(v) = p.edit().putInt("vol", v).apply()

    val hasKey: Boolean get() = apiKey.isNotEmpty()
}
