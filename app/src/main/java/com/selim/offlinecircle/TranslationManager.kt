package com.selim.offlinecircle

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicInteger

data class TranslatedBlock(
    val rect: Rect,
    val originalText: String,
    val translatedText: String
)

object TranslationManager {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val translator: Translator by lazy {
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.TURKISH)
            .build()
        Translation.getClient(options)
    }

    fun isModelDownloaded(callback: (Boolean) -> Unit) {
        val modelManager = RemoteModelManager.getInstance()
        val trModel = TranslateRemoteModel.Builder(TranslateLanguage.TURKISH).build()
        val enModel = TranslateRemoteModel.Builder(TranslateLanguage.ENGLISH).build()

        modelManager.isModelDownloaded(trModel)
            .addOnSuccessListener { trReady ->
                if (!trReady) {
                    callback(false)
                } else {
                    modelManager.isModelDownloaded(enModel)
                        .addOnSuccessListener { enReady -> callback(enReady) }
                        .addOnFailureListener { callback(false) }
                }
            }
            .addOnFailureListener { callback(false) }
    }

    fun downloadModel(onSuccess: () -> Unit, onError: (String) -> Unit) {
        val conditions = DownloadConditions.Builder().build()
        translator.downloadModelIfNeeded(conditions)
            .addOnSuccessListener { onSuccess() }
            .addOnFailureListener { e -> onError(e.localizedMessage ?: "Dil paketi indirilemedi.") }
    }

    fun recognizeText(bitmap: Bitmap, onResult: (Text) -> Unit, onError: (String) -> Unit) {
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { visionText -> onResult(visionText) }
            .addOnFailureListener { e -> onError(e.localizedMessage ?: "Metin okunamadı.") }
    }

    fun translateText(text: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) {
            onResult("")
            return
        }
        translator.translate(cleaned)
            .addOnSuccessListener { translated -> onResult(translated) }
            .addOnFailureListener { e ->
                onError("Çeviri hatası (Dil paketi yüklü mü?): ${e.localizedMessage ?: ""}")
            }
    }

    fun translateBlocks(
        blocks: List<Text.TextBlock>,
        onResult: (List<TranslatedBlock>) -> Unit
    ) {
        val validBlocks = blocks.filter { it.boundingBox != null && it.text.isNotBlank() }
        if (validBlocks.isEmpty()) {
            onResult(emptyList())
            return
        }

        val results = arrayOfNulls<TranslatedBlock>(validBlocks.size)
        val remaining = AtomicInteger(validBlocks.size)

        validBlocks.forEachIndexed { index, block ->
            val rect = block.boundingBox!!
            val text = block.text.replace("-\n", "").replace("\n", " ").trim()
            translator.translate(text)
                .addOnSuccessListener { translated ->
                    results[index] = TranslatedBlock(rect, text, translated)
                    if (remaining.decrementAndGet() == 0) {
                        onResult(results.filterNotNull())
                    }
                }
                .addOnFailureListener {
                    results[index] = TranslatedBlock(rect, text, text)
                    if (remaining.decrementAndGet() == 0) {
                        onResult(results.filterNotNull())
                    }
                }
        }
    }
}
