package com.turkcedublaj.app

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private var tts: TextToSpeech? = null
    private var voiceNames: List<String> = emptyList()

    private lateinit var key: EditText
    private lateinit var sourceGroup: RadioGroup
    private lateinit var engineGroup: RadioGroup
    private lateinit var model: EditText
    private lateinit var ttsModel: EditText
    private lateinit var gMale: EditText
    private lateinit var gFemale: EditText
    private lateinit var dMale: Spinner
    private lateinit var dFemale: Spinner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        title = getString(R.string.settings)
        prefs = Prefs(this)

        key = findViewById(R.id.api_key)
        sourceGroup = findViewById(R.id.source_group)
        engineGroup = findViewById(R.id.engine_group)
        model = findViewById(R.id.model)
        ttsModel = findViewById(R.id.tts_model)
        gMale = findViewById(R.id.gemini_male)
        gFemale = findViewById(R.id.gemini_female)
        dMale = findViewById(R.id.device_male)
        dFemale = findViewById(R.id.device_female)

        key.setText(prefs.apiKey)
        sourceGroup.check(when (prefs.source) {
            Prefs.SOURCE_CAPTIONS -> R.id.src_captions
            Prefs.SOURCE_AUDIO -> R.id.src_audio
            else -> R.id.src_auto
        })
        engineGroup.check(if (prefs.voiceEngine == Prefs.VOICE_DEVICE) R.id.eng_device else R.id.eng_gemini)
        model.setText(prefs.model)
        ttsModel.setText(prefs.ttsModel)
        gMale.setText(prefs.geminiMale)
        gFemale.setText(prefs.geminiFemale)

        findViewById<Button>(R.id.save).setOnClickListener { save() }
        findViewById<Button>(R.id.test_male).setOnClickListener { test(dMale, "Merhaba, ben erkek sesiyim.") }
        findViewById<Button>(R.id.test_female).setOnClickListener { test(dFemale, "Merhaba, ben kadın sesiyim.") }

        tts = TextToSpeech(this) { st ->
            if (st == TextToSpeech.SUCCESS) {
                tts?.setLanguage(Locale("tr", "TR"))
                runOnUiThread { fillVoices() }
            }
        }
    }

    private fun fillVoices() {
        val voices = Dubber.turkishVoices(tts)
        voiceNames = listOf("") + voices.map { it.name }
        val labels = listOf(getString(R.string.voice_auto)) + voices.map {
            it.name + if (it.isNetworkConnectionRequired) " (internet)" else ""
        }
        for ((spinner, current) in listOf(dMale to prefs.deviceMale, dFemale to prefs.deviceFemale)) {
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
            spinner.setSelection(voiceNames.indexOf(current).coerceAtLeast(0))
        }
    }

    private fun test(spinner: Spinner, text: String) {
        val engine = tts ?: return
        val name = voiceNames.getOrNull(spinner.selectedItemPosition).orEmpty()
        Dubber.turkishVoices(engine).firstOrNull { it.name == name }?.let { engine.setVoice(it) }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "test")
    }

    private fun save() {
        prefs.apiKey = key.text.toString()
        prefs.source = when (sourceGroup.checkedRadioButtonId) {
            R.id.src_captions -> Prefs.SOURCE_CAPTIONS
            R.id.src_audio -> Prefs.SOURCE_AUDIO
            else -> Prefs.SOURCE_AUTO
        }
        prefs.voiceEngine = if (engineGroup.checkedRadioButtonId == R.id.eng_device)
            Prefs.VOICE_DEVICE else Prefs.VOICE_GEMINI
        prefs.model = model.text.toString()
        prefs.ttsModel = ttsModel.text.toString()
        prefs.geminiMale = gMale.text.toString()
        prefs.geminiFemale = gFemale.text.toString()
        prefs.deviceMale = voiceNames.getOrNull(dMale.selectedItemPosition).orEmpty()
        prefs.deviceFemale = voiceNames.getOrNull(dFemale.selectedItemPosition).orEmpty()
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
