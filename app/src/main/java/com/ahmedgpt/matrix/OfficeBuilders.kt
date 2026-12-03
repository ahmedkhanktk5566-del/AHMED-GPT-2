package com.ahmedgpt.matrix

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class PptTheme(val name: String, val bg: String, val card: String, val accent: String, val accent2: String, val text: String)

val PPT_THEMES = listOf(
    PptTheme("Cyan Cyber", "040810", "081224", "00F0FF", "10F0A0", "E2E8F0"),
    PptTheme("Royal Blue", "061126", "0D1E3F", "38BDF8", "60A5FA", "F1F5F9"),
    PptTheme("Emerald Exec", "04120E", "0A221B", "10F0A0", "34D399", "ECFDF5"),
    PptTheme("Gold Luxury", "0C0A08", "181410", "FACC15", "F59E0B", "FEFCE8"),
    PptTheme("Crimson Bold", "12060A", "220B12", "FF4D6D", "FB7185", "FFF1F2"),
    PptTheme("Clean Light", "F1F5F9", "FFFFFF", "0284C7", "0F766E", "0F172A")
)

data class SlideItem(
    var tag: String,
    var title: String,
    var bullets: List<String>,
    var kpi: String,
    var kpiLabel: String,
    var takeaway: String,
    var notes: String,
    var imageQuery: String,
    var imageCandidates: List<String> = emptyList(),
    var imageIndex: Int = 0,
    var imageBytes: ByteArray? = null
)

data class DocSection(val heading: String, val paragraphs: List<String>, val bullets: List<String>)
data class DocPayload(val title: String, val subtitle: String, val sections: List<DocSection>)
data class ExcelPayload(val title: String, val columns: List<String>, val rows: List<List<String>>)

data class StagedAttachment(
    val name: String,
    val isImage: Boolean,
    val textContent: String = "",
    val imageDataUrl: String = ""
)

object OfficeBuilders {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    fun readUriAttachment(ctx: Context, uri: Uri, name: String): StagedAttachment {
        val mime = ctx.contentResolver.getType(uri) ?: ""
        val ext = name.substringAfterLast('.', "").lowercase()
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
        return when {
            mime.startsWith("image/") || ext in listOf("png", "jpg", "jpeg", "webp") -> {
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val outMime = if (mime.startsWith("image/")) mime else "image/jpeg"
                StagedAttachment(name, true, imageDataUrl = "data:$outMime;base64,$b64")
            }
            ext == "docx" -> {
                val sb = StringBuilder()
                ZipInputStream(bytes.inputStream()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (entry.name == "word/document.xml") {
                            val parser = XmlPullParserFactory.newInstance().newPullParser()
                            parser.setInput(zis.bufferedReader())
                            var event = parser.eventType
                            while (event != XmlPullParser.END_DOCUMENT) {
                                if (event == XmlPullParser.TEXT) sb.append(parser.text)
                                else if (event == XmlPullParser.END_TAG && parser.name == "p") sb.append("\n")
                                event = parser.next()
                            }
                        }
                        entry = zis.nextEntry
                    }
                }
                StagedAttachment(name, false, textContent = sb.toString().take(50000))
            }
            else -> StagedAttachment(name, false, textContent = bytes.decodeToString().take(50000))
        }
    }

    fun saveToDownloads(ctx: Context, fileName: String, mimeType: String, bytes: ByteArray): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AhmedGPT")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            uri?.let { ctx.contentResolver.openOutputStream(it)?.use { os -> os.write(bytes) } }
            return "Downloads/AhmedGPT/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AhmedGPT").apply { mkdirs() }
            val out = File(dir, fileName)
            FileOutputStream(out).use { it.write(bytes) }
            return out.absolutePath
        }
    }

    fun buildPdfBytes(doc: DocPayload): ByteArray {
        val pdf = PdfDocument()
        val pageW = 595; val pageH = 842; val margin = 42f
        val titlePaint = Paint().apply { color = Color.rgb(0, 200, 230); textSize = 20f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val subPaint = Paint().apply { color = Color.rgb(190, 205, 220); textSize = 10f }
        val headPaint = Paint().apply { color = Color.rgb(2, 132, 199); textSize = 14f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val bodyPaint = Paint().apply { color = Color.rgb(30, 41, 59); textSize = 11f }
        val bannerPaint = Paint().apply { color = Color.rgb(8, 18, 36) }

        var pageNum = 1
        var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
        var canvas = page.canvas
        canvas.drawRect(0f, 0f, pageW.toFloat(), 92f, bannerPaint)
        canvas.drawText(doc.title.take(46), margin, 42f, titlePaint)
        canvas.drawText("${doc.subtitle.take(60)} • Ahmed GPT (Muhammad Ahmed)", margin, 68f, subPaint)
        var y = 122f

        fun nextPageIfNeeded(need: Float) {
            if (y + need > pageH - 48f) {
                pdf.finishPage(page)
                pageNum++
                page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                canvas = page.canvas
                y = 48f
            }
        }

        fun drawWrapped(text: String, paint: Paint, x: Float, maxW: Float, lineH: Float) {
            val words = text.split(" ")
            var line = ""
            for (w in words) {
                val test = if (line.isEmpty()) w else "$line $w"
                if (paint.measureText(test) > maxW) {
                    nextPageIfNeeded(lineH); canvas.drawText(line, x, y, paint); y += lineH; line = w
                } else line = test
            }
            if (line.isNotEmpty()) { nextPageIfNeeded(lineH); canvas.drawText(line, x, y, paint); y += lineH }
        }

        for (sec in doc.sections) {
            nextPageIfNeeded(24f)
            canvas.drawText(sec.heading, margin, y, headPaint); y += 18f
            sec.paragraphs.forEach { drawWrapped(it, bodyPaint, margin, pageW - margin * 2, 16f); y += 6f }
            sec.bullets.forEach { drawWrapped("• $it", bodyPaint, margin + 10f, pageW - margin * 2 - 10f, 15f); y += 3f }
            y += 10f
        }
        pdf.finishPage(page)
        val out = ByteArrayOutputStream()
        pdf.writeTo(out)
        pdf.close()
        return out.toByteArray()
    }

    fun buildDocxBytes(doc: DocPayload): ByteArray {
        val bodyXml = StringBuilder()
        bodyXml.append("<w:p><w:r><w:rPr><w:b/><w:sz w:val=\"36\"/><w:color w:val=\"0284C7\"/></w:rPr><w:t>${esc(doc.title)}</w:t></w:r></w:p>")
        bodyXml.append("<w:p><w:r><w:rPr><w:i/><w:color w:val=\"64748B\"/></w:rPr><w:t>${esc(doc.subtitle)} • Ahmed GPT (Muhammad Ahmed)</w:t></w:r></w:p>")
        for (sec in doc.sections) {
            bodyXml.append("<w:p><w:r><w:rPr><w:b/><w:sz w:val=\"28\"/><w:color w:val=\"0369A1\"/></w:rPr><w:t>${esc(sec.heading)}</w:t></w:r></w:p>")
            sec.paragraphs.forEach { bodyXml.append("<w:p><w:r><w:t>${esc(it)}</w:t></w:r></w:p>") }
            sec.bullets.forEach { bodyXml.append("<w:p><w:r><w:t>• ${esc(it)}</w:t></w:r></w:p>") }
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, xml: String) { z.putNextEntry(ZipEntry(name)); z.write(xml.toByteArray()); z.closeEntry() }
            put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""")
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""")
            put("word/document.xml", """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$bodyXml<w:sectPr/></w:body></w:document>""")
        }
        return out.toByteArray()
    }

    fun buildXlsxBytes(excel: ExcelPayload): ByteArray {
        fun colRef(col: Int, row: Int): String {
            var c = col; val sb = StringBuilder()
            while (c >= 0) { sb.insert(0, ('A' + (c % 26))); c = c / 26 - 1 }
            return "$sb$row"
        }
        val rowsXml = StringBuilder()
        val allRows = listOf(excel.columns) + excel.rows
        allRows.forEachIndexed { rIdx, row ->
            rowsXml.append("""<row r="${rIdx + 1}">""")
            row.forEachIndexed { cIdx, cell ->
                val ref = colRef(cIdx, rIdx + 1)
                val num = cell.toDoubleOrNull()
                if (rIdx > 0 && num != null) rowsXml.append("""<c r="$ref"><v>$num</v></c>""")
                else rowsXml.append("""<c r="$ref" t="inlineStr"><is><t>${esc(cell)}</t></is></c>""")
            }
            rowsXml.append("</row>")
        }
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, xml: String) { z.putNextEntry(ZipEntry(name)); z.write(xml.toByteArray()); z.closeEntry() }
            put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""")
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            put("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""")
            put("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="${esc(excel.title.take(28).ifBlank { "Sheet1" })}" sheetId="1" r:id="rId1"/></sheets></workbook>""")
            put("xl/worksheets/sheet1.xml", """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>$rowsXml</sheetData></worksheet>""")
        }
        return out.toByteArray()
    }

    fun buildPptxBytes(title: String, slides: List<SlideItem>, theme: PptTheme): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, xml: String) { z.putNextEntry(ZipEntry(name)); z.write(xml.toByteArray()); z.closeEntry() }
            fun putBytes(name: String, b: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(b); z.closeEntry() }

            val totalSlides = slides.size + 1
            val ctOverrides = StringBuilder("""<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/><Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/><Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
            val presRels = StringBuilder("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
            val sldIds = StringBuilder()

            for (i in 1..totalSlides) {
                ctOverrides.append("""<Override PartName="/ppt/slides/slide$i.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
                presRels.append("""<Relationship Id="rId${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$i.xml"/>""")
                sldIds.append("""<p:sldId id="${255 + i}" r:id="rId${i + 1}"/>""")
            }

            put("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="jpg" ContentType="image/jpeg"/><Default Extension="png" ContentType="image/png"/>$ctOverrides</Types>""")
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/></Relationships>""")
            put("ppt/_rels/presentation.xml.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$presRels</Relationships>""")
            put("ppt/presentation.xml", """<?xml version="1.0" encoding="UTF-8"?><p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>$sldIds</p:sldIdLst><p:sldSz cx="12192000" cy="6858000"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""")
            put("ppt/slideMasters/_rels/slideMaster1.xml.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>""")
            put("ppt/slideMasters/slideMaster1.xml", """<?xml version="1.0" encoding="UTF-8"?><p:sldMaster xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>""")
            put("ppt/slideLayouts/_rels/slideLayout1.xml.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>""")
            put("ppt/slideLayouts/slideLayout1.xml", """<?xml version="1.0" encoding="UTF-8"?><p:sldLayout xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank"><p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld></p:sldLayout>""")

            fun textBox(id: Int, x: Long, y: Long, w: Long, h: Long, lines: List<Pair<String, Triple<Int, String, Boolean>>>): String {
                val paras = lines.joinToString("") { (txt, style) ->
                    """<a:p><a:r><a:rPr lang="en-US" sz="${style.first * 100}" b="${if (style.third) 1 else 0}"><a:solidFill><a:srgbClr val="${style.second}"/></a:solidFill></a:rPr><a:t>${esc(txt)}</a:t></a:r></a:p>"""
                }
                return """<p:sp><p:nvSpPr><p:cNvPr id="$id" name="T$id"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr><p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$w" cy="$h"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr><p:txBody><a:bodyPr wrap="square"/><a:lstStyle/>$paras</p:txBody></p:sp>"""
            }

            // Slide 1: Cover
            put("ppt/slides/_rels/slide1.xml.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/></Relationships>""")
            put("ppt/slides/slide1.xml", """<?xml version="1.0" encoding="UTF-8"?><p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val="${theme.bg}"/></a:solidFill></p:bgPr></p:bg><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>${textBox(2, 914400, 1800000, 10363200, 3200000, listOf("EXECUTIVE PRESENTATION" to Triple(13, theme.accent2, true), title to Triple(38, theme.accent, true), "Created by Muhammad Ahmed • Ahmed GPT" to Triple(14, theme.text, false)))}</p:spTree></p:cSld></p:sld>""")

            // Content Slides
            slides.forEachIndexed { idx, s ->
                val sNum = idx + 2
                val rels = StringBuilder("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>""")
                var picXml = ""
                if (s.imageBytes != null && s.imageBytes!!.size > 1000) {
                    val imgName = "img$sNum.jpg"
                    putBytes("ppt/media/$imgName", s.imageBytes!!)
                    rels.append("""<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/$imgName"/>""")
                    picXml = """<p:pic><p:nvPicPr><p:cNvPr id="10" name="Img"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="rId2"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr><a:xfrm><a:off x="7600000" y="1500000"/><a:ext cx="3850000" cy="2400000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>"""
                }
                put("ppt/slides/_rels/slide$sNum.xml.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$rels</Relationships>""")
                val headerBox = textBox(2, 700000, 400000, 10700000, 950000, listOf(s.tag to Triple(11, theme.accent2, true), s.title to Triple(24, theme.accent, true)))
                val bulletLines = s.bullets.map { "• $it" to Triple(14, theme.text, false) }
                val bodyBox = textBox(3, 700000, 1500000, 6500000, 4500000, bulletLines)
                val sideY = if (picXml.isNotEmpty()) 4100000L else 1500000L
                val sideBox = textBox(4, 7600000, sideY, 3850000, 2200000, listOf("${s.kpi} — ${s.kpiLabel}" to Triple(18, theme.accent2, true), s.takeaway to Triple(12, theme.text, false)))
                put("ppt/slides/slide$sNum.xml", """<?xml version="1.0" encoding="UTF-8"?><p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val="${theme.bg}"/></a:solidFill></p:bgPr></p:bg><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>$headerBox$bodyBox$picXml$sideBox</p:spTree></p:cSld></p:sld>""")
            }
        }
        return out.toByteArray()
    }
}