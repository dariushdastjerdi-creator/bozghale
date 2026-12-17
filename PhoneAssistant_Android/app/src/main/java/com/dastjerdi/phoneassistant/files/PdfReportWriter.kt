package com.dastjerdi.phoneassistant.files

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextDirectionHeuristics
import android.net.Uri
import android.content.Context
import kotlin.math.ceil
import kotlin.math.max

/** Creates a paginated A4 PDF; StaticLayout handles Android's RTL/Persian text shaping. */
object PdfReportWriter {
    fun write(context: Context, uri: Uri, text: String) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        }
        val pageWidth = 595
        val pageHeight = 842
        val margin = 40
        val contentWidth = pageWidth - margin * 2
        val contentHeight = pageHeight - margin * 2 - 24
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setIncludePad(true)
            .setLineSpacing(4f, 1.0f)
            .build()
        val pageCount = max(1, ceil(layout.height.toDouble() / contentHeight).toInt())
        val document = PdfDocument()
        try {
            for (index in 0 until pageCount) {
                val page = document.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create())
                val canvas = page.canvas
                canvas.save()
                canvas.translate(margin.toFloat(), (margin - index * contentHeight).toFloat())
                canvas.clipRect(0, 0, contentWidth, contentHeight)
                layout.draw(canvas)
                canvas.restore()
                val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = 9f }
                canvas.drawText("بزغاله — صفحه ${index + 1} از $pageCount", margin.toFloat(), (pageHeight - 18).toFloat(), footerPaint)
                document.finishPage(page)
            }
            context.contentResolver.openOutputStream(uri)?.use { document.writeTo(it) }
                ?: error("امکان نوشتن فایل PDF وجود ندارد")
        } finally {
            document.close()
        }
    }
}
