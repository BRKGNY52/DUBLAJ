package com.turkcedublaj.app

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await

/**
 * Google ML Kit ile cihaz üstünde, ücretsiz ve anahtarsız çeviri.
 * İlk kullanımda dil modeli (~30 MB) bir kez indirilir, sonra internetsiz çalışır.
 */
class TurkishTranslator(sourceLanguageTag: String) : AutoCloseable {

    private val translator: Translator

    init {
        val code = sourceLanguageTag.substringBefore('-').lowercase()
        val source = TranslateLanguage.fromLanguageTag(code) ?: TranslateLanguage.ENGLISH
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(source)
            .setTargetLanguage(TranslateLanguage.TURKISH)
            .build()
        translator = Translation.getClient(options)
    }

    suspend fun prepare() {
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
    }

    suspend fun translate(text: String): String = translator.translate(text).await()

    override fun close() = translator.close()
}
