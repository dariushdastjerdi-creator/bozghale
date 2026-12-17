package com.dastjerdi.phoneassistant.files

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.util.zip.ZipInputStream

/** Bounded, local-only extraction for TXT/Markdown, DOCX and text-based PDFs. */
object DocumentTextExtractor {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_CHARS = 40000

    fun read(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri).orEmpty().lowercase()
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty().lowercase() else ""
        }.orEmpty()
        val ext = name.substringAfterLast('.', "")
        val raw = resolver.openInputStream(uri) ?: error("فایل قابل خواندن نیست.")
        val bytes = raw.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= MAX_BYTES) { "حجم فایل بیش از حد مجاز ۸ مگابایت است." }
                output.write(buffer, 0, n)
            }
            output.toByteArray()
        }
        val text = when {
            ext in setOf("txt", "md", "markdown") || mime.startsWith("text/") -> bytes.toString(Charsets.UTF_8)
            ext == "docx" || mime.contains("wordprocessingml") -> extractDocx(bytes)
            ext == "pdf" || mime == "application/pdf" -> extractPdf(context, bytes)
            else -> error("این نوع فایل پشتیبانی نمی‌شود. فرمت‌های مجاز: TXT، Markdown، DOCX و PDF.")
        }
        return text.take(MAX_CHARS).also { require(it.isNotBlank()) { "متن قابل استخراجی در فایل پیدا نشد؛ ممکن است PDF تصویری باشد." } }
    }

    private fun extractDocx(bytes: ByteArray): String {
        val zip = ZipInputStream(bytes.inputStream())
        val entry = generateSequence { zip.nextEntry }.firstOrNull { it.name == "word/document.xml" }
            ?: error("ساختار DOCX معتبر نیست.")
        val xmlBytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val count = zip.read(buffer)
            if (count < 0) break
            total += count
            require(total <= MAX_BYTES) { "بخش متنی فایل DOCX بیش از حد مجاز است." }
            xmlBytes.write(buffer, 0, count)
        }
        val xml = xmlBytes.toString("UTF-8")
        require(entry.name == "word/document.xml")
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newPullParser()
        parser.setInput(xml.reader())
        val out = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && out.length < MAX_CHARS) {
            if (event == XmlPullParser.START_TAG && parser.name == "t") {
                val value = parser.nextText()
                out.append(value)
            } else if (event == XmlPullParser.END_TAG && parser.name == "p") out.append('\n')
            event = parser.eventType
        }
        return out.toString()
    }

    private fun extractPdf(context: Context, bytes: ByteArray): String {
        PDFBoxResourceLoader.init(context.applicationContext)
        PDDocument.load(bytes).use { document ->
            require(!document.isEncrypted) { "PDF رمزگذاری‌شده پشتیبانی نمی‌شود." }
            return PDFTextStripper().getText(document).take(MAX_CHARS)
        }
    }
}
