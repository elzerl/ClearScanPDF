package com.clearscan.pdf.io

import android.content.Context
import com.clearscan.pdf.engine.CleanParams
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.DetectedTextLine
import com.clearscan.pdf.engine.DocumentAspect
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.EraseStroke
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.PointF2D
import com.clearscan.pdf.state.ScanDocument
import com.clearscan.pdf.state.ScannedPage
import java.io.File

/**
 * Pure-Kotlin persistent repository for named multi-page [ScanDocument] folders.
 * Uses a self-contained JSON codec (zero `org.json` dependency) so it runs cleanly
 * on both Android devices and JVM unit tests.
 */
object DocumentRepository {

    private const val FILE_NAME = "documents.json"

    fun load(context: Context): List<ScanDocument> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val parsed = runCatching { deserializeDocuments(raw) }.getOrDefault(emptyList())
        return parsed
            .map { doc ->
                val validPages = doc.pages.filter { File(it.sourceFilePath).exists() }
                doc.copy(pages = validPages)
            }
            .sortedByDescending { it.updatedAtMillis }
    }

    fun save(context: Context, documents: List<ScanDocument>) {
        val target = File(context.filesDir, FILE_NAME)
        val tmp = File(context.filesDir, "$FILE_NAME.tmp")
        val json = serializeDocuments(documents)
        tmp.writeText(json, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(json, Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun serializeDocuments(documents: List<ScanDocument>): String {
        val sb = StringBuilder(512)
        sb.append('[')
        documents.forEachIndexed { di, doc ->
            if (di > 0) sb.append(',')
            sb.append('{')
            appendField(sb, "id", doc.id); sb.append(',')
            appendField(sb, "title", doc.title); sb.append(',')
            appendField(sb, "createdAtMillis", doc.createdAtMillis); sb.append(',')
            appendField(sb, "updatedAtMillis", doc.updatedAtMillis); sb.append(',')
            appendField(sb, "lastExportedPdfName", doc.lastExportedPdfName); sb.append(',')
            sb.append("\"pages\":[")
            doc.pages.forEachIndexed { pi, page ->
                if (pi > 0) sb.append(',')
                appendPageJson(sb, page)
            }
            sb.append("]}")
        }
        sb.append(']')
        return sb.toString()
    }

    private fun appendPageJson(sb: StringBuilder, page: ScannedPage) {
        sb.append('{')
        appendField(sb, "id", page.id); sb.append(',')
        appendField(sb, "sourceFilePath", page.sourceFilePath); sb.append(',')
        appendField(sb, "thumbnailPath", page.thumbnailPath); sb.append(',')
        appendField(sb, "sourceWidth", page.sourceWidth); sb.append(',')
        appendField(sb, "sourceHeight", page.sourceHeight); sb.append(',')
        appendField(sb, "rotation90", page.rotation90); sb.append(',')
        sb.append("\"cropQuad\":"); appendQuad(sb, page.cropQuad); sb.append(',')
        sb.append("\"rectifyQuad\":")
        if (page.rectifyQuad != null) appendQuad(sb, page.rectifyQuad) else sb.append("null")
        sb.append(',')
        appendField(sb, "documentAspect", page.documentAspect.name); sb.append(',')
        appendField(sb, "autoDeskewEnabled", page.autoDeskewEnabled); sb.append(',')
        appendField(sb, "deskewAngle", page.deskewAngle.toDouble()); sb.append(',')
        appendField(sb, "detectedDeskewAngle", page.detectedDeskewAngle.toDouble()); sb.append(',')
        appendField(sb, "detectedDeskewConfidence", page.detectedDeskewConfidence.toDouble()); sb.append(',')
        appendField(sb, "deskewSummary", page.deskewSummary); sb.append(',')
        sb.append("\"enhanceParams\":{")
        val ep = page.enhanceParams
        appendField(sb, "preset", ep.preset.name); sb.append(',')
        appendField(sb, "paperWhiten", ep.paperWhiten.toDouble()); sb.append(',')
        appendField(sb, "brightness", ep.brightness.toDouble()); sb.append(',')
        appendField(sb, "contrast", ep.contrast.toDouble()); sb.append(',')
        appendField(sb, "inkDetail", ep.inkDetail.toDouble()); sb.append(',')
        appendField(sb, "colorVibrance", ep.colorVibrance.toDouble())
        sb.append("},")
        val cp = page.cleanParams
        sb.append("\"cleanParams\":{")
        appendField(sb, "autoRemoveBlackMarks", cp.autoRemoveBlackMarks); sb.append(',')
        appendField(sb, "autoStrength", cp.autoStrength.toDouble()); sb.append(',')
        sb.append("\"eraseStrokes\":[")
        cp.eraseStrokes.forEachIndexed { si, stroke ->
            if (si > 0) sb.append(',')
            sb.append('{')
            appendField(sb, "r", stroke.radiusNorm.toDouble()); sb.append(',')
            sb.append("\"pts\":[")
            stroke.points.forEachIndexed { pi, pt ->
                if (pi > 0) sb.append(',')
                sb.append(pt.x.toDouble()).append(',').append(pt.y.toDouble())
            }
            sb.append("]}")
        }
        sb.append("]},")
        appendField(sb, "extractedText", page.extractedText); sb.append(',')
        appendField(sb, "ocrWordCount", page.ocrWordCount); sb.append(',')
        sb.append("\"ocrLines\":[")
        val cappedLines = page.ocrLines.take(150)
        cappedLines.forEachIndexed { li, line ->
            if (li > 0) sb.append(',')
            sb.append('[')
                .append('"').append(escapeJson(line.text)).append("\",")
                .append(line.topLeft.x.toDouble()).append(',')
                .append(line.topLeft.y.toDouble()).append(',')
                .append(line.topRight.x.toDouble()).append(',')
                .append(line.topRight.y.toDouble()).append(',')
                .append(line.bottomRight.x.toDouble()).append(',')
                .append(line.bottomRight.y.toDouble()).append(',')
                .append(line.bottomLeft.x.toDouble()).append(',')
                .append(line.bottomLeft.y.toDouble()).append(',')
                .append(line.angleDeg.toDouble())
                .append(']')
        }
        sb.append("],")
        appendField(sb, "revision", page.revision)
        sb.append('}')
    }

    private fun appendQuad(sb: StringBuilder, q: CropQuad) {
        sb.append('[')
            .append(q.topLeft.x.toDouble()).append(',')
            .append(q.topLeft.y.toDouble()).append(',')
            .append(q.topRight.x.toDouble()).append(',')
            .append(q.topRight.y.toDouble()).append(',')
            .append(q.bottomRight.x.toDouble()).append(',')
            .append(q.bottomRight.y.toDouble()).append(',')
            .append(q.bottomLeft.x.toDouble()).append(',')
            .append(q.bottomLeft.y.toDouble())
            .append(']')
    }

    private fun appendField(sb: StringBuilder, key: String, value: String?) {
        sb.append('"').append(escapeJson(key)).append("\":")
        if (value == null) sb.append("null")
        else sb.append('"').append(escapeJson(value)).append('"')
    }

    private fun appendField(sb: StringBuilder, key: String, value: Number) {
        sb.append('"').append(escapeJson(key)).append("\":").append(value)
    }

    private fun appendField(sb: StringBuilder, key: String, value: Boolean) {
        sb.append('"').append(escapeJson(key)).append("\":").append(value)
    }

    private fun escapeJson(s: String): String {
        val out = StringBuilder(s.length + 4)
        for (ch in s) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) {
                    out.append(String.format("\\u%04x", ch.code))
                } else {
                    out.append(ch)
                }
            }
        }
        return out.toString()
    }

    @Suppress("UNCHECKED_CAST")
    fun deserializeDocuments(json: String): List<ScanDocument> {
        if (json.isBlank()) return emptyList()
        val root = JsonParser(json).parseValue() as? List<*> ?: return emptyList()
        return root.mapNotNull { entry ->
            val obj = entry as? Map<String, Any?> ?: return@mapNotNull null
            val id = obj["id"] as? String ?: return@mapNotNull null
            val title = obj["title"] as? String ?: "Dokumen"
            val created = (obj["createdAtMillis"] as? Number)?.toLong() ?: System.currentTimeMillis()
            val updated = (obj["updatedAtMillis"] as? Number)?.toLong() ?: created
            val lastExported = obj["lastExportedPdfName"] as? String
            val pagesRaw = obj["pages"] as? List<*> ?: emptyList<Any?>()
            val pages = pagesRaw.mapNotNull { pItem ->
                parsePage(pItem as? Map<String, Any?> ?: return@mapNotNull null)
            }
            ScanDocument(
                id = id,
                title = title,
                createdAtMillis = created,
                updatedAtMillis = updated,
                pages = pages,
                lastExportedPdfName = lastExported
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parsePage(obj: Map<String, Any?>): ScannedPage? {
        val id = obj["id"] as? String ?: return null
        val srcPath = obj["sourceFilePath"] as? String ?: return null
        val thumbPath = obj["thumbnailPath"] as? String ?: ""
        val crop = parseQuad(obj["cropQuad"]) ?: CropQuad.FULL
        val rectify = parseQuad(obj["rectifyQuad"])
        val aspectName = obj["documentAspect"] as? String
        val documentAspect = runCatching {
            if (aspectName != null) DocumentAspect.valueOf(aspectName) else DocumentAspect.AUTO_DOCUMENT
        }.getOrDefault(DocumentAspect.AUTO_DOCUMENT)
        val epMap = obj["enhanceParams"] as? Map<String, Any?>
        val presetName = epMap?.get("preset") as? String
        val preset = runCatching {
            if (presetName != null) FilterPreset.valueOf(presetName) else FilterPreset.AI_CLARITY
        }.getOrDefault(FilterPreset.AI_CLARITY)
        val enhance = EnhanceParams(
            preset = preset,
            paperWhiten = (epMap?.get("paperWhiten") as? Number)?.toFloat() ?: 0.96f,
            brightness = (epMap?.get("brightness") as? Number)?.toFloat() ?: 0f,
            contrast = (epMap?.get("contrast") as? Number)?.toFloat() ?: 0.34f,
            inkDetail = (epMap?.get("inkDetail") as? Number)?.toFloat() ?: 0.68f,
            colorVibrance = (epMap?.get("colorVibrance") as? Number)?.toFloat() ?: 0.58f
        )
        return ScannedPage(
            id = id,
            sourceFilePath = srcPath,
            thumbnailPath = thumbPath,
            sourceWidth = (obj["sourceWidth"] as? Number)?.toInt() ?: 0,
            sourceHeight = (obj["sourceHeight"] as? Number)?.toInt() ?: 0,
            rotation90 = (obj["rotation90"] as? Number)?.toInt() ?: 0,
            cropQuad = crop,
            rectifyQuad = rectify,
            documentAspect = documentAspect,
            autoDeskewEnabled = obj["autoDeskewEnabled"] as? Boolean ?: true,
            deskewAngle = (obj["deskewAngle"] as? Number)?.toFloat() ?: 0f,
            detectedDeskewAngle = (obj["detectedDeskewAngle"] as? Number)?.toFloat() ?: 0f,
            detectedDeskewConfidence = (obj["detectedDeskewConfidence"] as? Number)?.toFloat() ?: 0f,
            deskewSummary = obj["deskewSummary"] as? String ?: "",
            enhanceParams = enhance,
            cleanParams = parseCleanParams(obj["cleanParams"]),
            extractedText = obj["extractedText"] as? String ?: "",
            ocrWordCount = (obj["ocrWordCount"] as? Number)?.toInt() ?: 0,
            ocrLines = parseOcrLines(obj["ocrLines"]),
            revision = (obj["revision"] as? Number)?.toInt() ?: 0
        )
    }

    private fun parseOcrLines(raw: Any?): List<DetectedTextLine> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { entry ->
            val arr = entry as? List<*> ?: return@mapNotNull null
            if (arr.size < 10) return@mapNotNull null
            val text = arr[0] as? String ?: return@mapNotNull null
            val tlX = (arr[1] as? Number)?.toFloat() ?: return@mapNotNull null
            val tlY = (arr[2] as? Number)?.toFloat() ?: return@mapNotNull null
            val trX = (arr[3] as? Number)?.toFloat() ?: return@mapNotNull null
            val trY = (arr[4] as? Number)?.toFloat() ?: return@mapNotNull null
            val brX = (arr[5] as? Number)?.toFloat() ?: return@mapNotNull null
            val brY = (arr[6] as? Number)?.toFloat() ?: return@mapNotNull null
            val blX = (arr[7] as? Number)?.toFloat() ?: return@mapNotNull null
            val blY = (arr[8] as? Number)?.toFloat() ?: return@mapNotNull null
            val angle = (arr[9] as? Number)?.toFloat() ?: 0f
            DetectedTextLine(
                text = text,
                topLeft = PointF2D(tlX, tlY),
                topRight = PointF2D(trX, trY),
                bottomRight = PointF2D(brX, brY),
                bottomLeft = PointF2D(blX, blY),
                angleDeg = angle
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseCleanParams(raw: Any?): CleanParams {
        val map = raw as? Map<String, Any?> ?: return CleanParams()
        val autoEnabled = map["autoRemoveBlackMarks"] as? Boolean ?: false
        val strength = (map["autoStrength"] as? Number)?.toFloat()?.coerceIn(0.2f, 1.0f) ?: 0.65f
        val strokesRaw = map["eraseStrokes"] as? List<*> ?: emptyList<Any?>()
        val strokes = strokesRaw.mapNotNull { entry ->
            val sObj = entry as? Map<String, Any?> ?: return@mapNotNull null
            val r = (sObj["r"] as? Number)?.toFloat()?.coerceIn(0.005f, 0.2f) ?: 0.032f
            val ptsRaw = sObj["pts"] as? List<*> ?: return@mapNotNull null
            if (ptsRaw.size < 2 || ptsRaw.size % 2 != 0) return@mapNotNull null
            val pts = ArrayList<PointF2D>(ptsRaw.size / 2)
            var i = 0
            while (i + 1 < ptsRaw.size) {
                val x = (ptsRaw[i] as? Number)?.toFloat() ?: return@mapNotNull null
                val y = (ptsRaw[i + 1] as? Number)?.toFloat() ?: return@mapNotNull null
                pts.add(PointF2D(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f)))
                i += 2
            }
            if (pts.isEmpty()) null else EraseStroke(pts, r)
        }
        return CleanParams(
            autoRemoveBlackMarks = autoEnabled,
            autoStrength = strength,
            eraseStrokes = strokes
        )
    }

    private fun parseQuad(raw: Any?): CropQuad? {
        val list = raw as? List<*> ?: return null
        if (list.size != 8) return null
        val nums = list.map { (it as? Number)?.toFloat() ?: return null }
        return CropQuad(
            topLeft = PointF2D(nums[0], nums[1]),
            topRight = PointF2D(nums[2], nums[3]),
            bottomRight = PointF2D(nums[4], nums[5]),
            bottomLeft = PointF2D(nums[6], nums[7])
        )
    }

    private class JsonParser(private val s: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= s.length) return null
            return when (val ch = s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { pos += 4; true }
                'f' -> { pos += 5; false }
                'n' -> { pos += 4; null }
                else -> if (ch == '-' || ch.isDigit()) parseNumber() else error("Unexpected char '$ch' at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            pos++ // '{'
            skipWhitespace()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (pos < s.length) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                require(pos < s.length && s[pos] == ':') { "Expected ':' at $pos" }
                pos++
                map[key] = parseValue()
                skipWhitespace()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < s.length && s[pos] == '}') {
                    pos++
                    return map
                }
                error("Expected ',' or '}' at $pos")
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            val list = ArrayList<Any?>()
            pos++ // '['
            skipWhitespace()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (pos < s.length) {
                list.add(parseValue())
                skipWhitespace()
                if (pos < s.length && s[pos] == ',') {
                    pos++
                    continue
                }
                if (pos < s.length && s[pos] == ']') {
                    pos++
                    return list
                }
                error("Expected ',' or ']' at $pos")
            }
            return list
        }

        private fun parseString(): String {
            pos++ // opening '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\' && pos < s.length) {
                    when (val esc = s[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val hex = s.substring(pos, (pos + 4).coerceAtMost(s.length))
                            sb.append(hex.toInt(16).toChar())
                            pos += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun parseNumber(): Number {
            val start = pos
            if (pos < s.length && s[pos] == '-') pos++
            while (pos < s.length && s[pos].isDigit()) pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }
    }
}
