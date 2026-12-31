package com.jarvis.assistant.control

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.jarvis.assistant.data.AssistantConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * On-device Album / Gallery / Documents / Downloads scanner using Google ML Kit OCR
 * and PdfRenderer. Finds Aadhaar numbers, PAN numbers, phone numbers, or keywords
 * across user's local albums & documents completely offline!
 */
class PersonalVaultAndOcr(
    private val context: Context,
    private val config: AssistantConfig
) {
    data class ScanMatch(val sourceName: String, val extractedText: String, val matchedValue: String?)

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun findInAlbumsAndDocuments(keyword: String): ScanMatch? = withContext(Dispatchers.IO) {
        val kw = keyword.lowercase().trim()

        // 1. Check Personal Memory Vault first
        val vault = config.getPersonalFacts()
        vault.entries.firstOrNull { it.key.contains(kw) || kw.contains(it.key) }?.let {
            return@withContext ScanMatch("Personal Memory (${it.key})", it.value, it.value)
        }

        // 2. Scan Downloads & Documents folders (PDFs + Images)
        val folders = listOfNotNull(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        )

        val candidateFiles = folders
            .filter { it.exists() && it.isDirectory }
            .flatMap { dir ->
                dir.walkTopDown().maxDepth(3).filter { it.isFile }.toList()
            }
            .sortedByDescending { file ->
                val nameHit = if (file.name.lowercase().contains(kw)) 1_000_000_000_000L else 0L
                nameHit + file.lastModified()
            }
            .take(18)

        for (file in candidateFiles) {
            val text = when {
                file.name.endsWith(".pdf", true) -> ocrPdfFile(file)
                file.name.endsWith(".jpg", true) || file.name.endsWith(".jpeg", true) ||
                    file.name.endsWith(".png", true) || file.name.endsWith(".webp", true) -> ocrFileImage(file)
                file.name.endsWith(".txt", true) -> runCatching { file.readText().take(3000) }.getOrNull()
                else -> null
            } ?: continue

            val extracted = extractStructuredField(kw, text)
            if (extracted != null || text.contains(kw, ignoreCase = true)) {
                if (extracted != null) config.savePersonalFact(kw, extracted)
                return@withContext ScanMatch(file.name, text.take(400), extracted)
            }
        }

        // 3. Scan MediaStore Gallery Albums (Screenshots, Documents Album, Camera, WhatsApp Images)
        val uris = queryRecentGalleryImages(limit = 20)
        for ((name, uri) in uris) {
            val text = ocrContentUri(uri) ?: continue
            val extracted = extractStructuredField(kw, text)
            if (extracted != null || text.contains(kw, ignoreCase = true)) {
                if (extracted != null) config.savePersonalFact(kw, extracted)
                return@withContext ScanMatch("Album: $name", text.take(400), extracted)
            }
        }
        null
    }

    private fun extractStructuredField(kw: String, text: String): String? {
        if (kw.contains("aadhar") || kw.contains("aadhaar")) {
            val m = Regex("""\b(\d{4}[\s-]?\d{4}[\s-]?\d{4})\b""").find(text)
            if (m != null) return m.groupValues[1].replace(Regex("""[\s-]"""), "")
        }
        if (kw.contains("pan")) {
            val m = Regex("""\b([A-Z]{5}\d{4}[A-Z])\b""").find(text.uppercase())
            if (m != null) return m.groupValues[1]
        }
        if (kw.contains("phone") || kw.contains("mobile")) {
            val m = Regex("""\b([6-9]\d{9})\b""").find(text)
            if (m != null) return m.groupValues[1]
        }
        return null
    }

    private fun queryRecentGalleryImages(limit: Int): List<Pair<String, Uri>> {
        val result = mutableListOf<Pair<String, Uri>>()
        val proj = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                while (c.moveToNext() && result.size < limit) {
                    val id = c.getLong(0)
                    val name = c.getString(1) ?: "photo"
                    val bucket = c.getString(2) ?: ""
                    val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                    // Prioritize Document / Screenshot / Download / Aadhaar albums first
                    if (bucket.contains("doc", true) || name.contains("aadhar", true) ||
                        name.contains("aadhaar", true) || name.contains("pan", true)
                    ) {
                        result.add(0, "$bucket/$name" to uri)
                    } else {
                        result.add("$bucket/$name" to uri)
                    }
                }
            }
        }
        return result
    }

    private suspend fun ocrContentUri(uri: Uri): String? = runCatching {
        val img = InputImage.fromFilePath(context, uri)
        runMlKit(img)
    }.getOrNull()

    private suspend fun ocrFileImage(file: File): String? = runCatching {
        val img = InputImage.fromFilePath(context, Uri.fromFile(file))
        runMlKit(img)
    }.getOrNull()

    private suspend fun ocrPdfFile(file: File): String? = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                if (renderer.pageCount <= 0) return null
                renderer.openPage(0).use { page ->
                    val bmp = Bitmap.createBitmap(
                        (page.width * 2).coerceAtMost(1800),
                        (page.height * 2).coerceAtMost(2400),
                        Bitmap.Config.ARGB_8888
                    )
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val res = runMlKit(InputImage.fromBitmap(bmp, 0))
                    bmp.recycle()
                    res
                }
            }
        }
    }.getOrNull()

    private suspend fun runMlKit(image: InputImage): String? = suspendCancellableCoroutine { cont ->
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result.text)
            }
            .addOnFailureListener {
                if (cont.isActive) cont.resume(null)
            }
    }
}
