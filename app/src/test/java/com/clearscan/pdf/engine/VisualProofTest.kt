package com.clearscan.pdf.engine

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs

class VisualProofTest {

    private fun rgb(r: Int, g: Int, b: Int): Int {
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    @Test
    fun endToEndPipelineStraightensAndWhitensTiltedYellowDocument() {
        val w = 720
        val h = 960
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val ty = y.toFloat() / (h - 1)
            for (x in 0 until w) {
                val tx = x.toFloat() / (w - 1)
                val shadow = 1f - 0.23f * (tx * 0.55f + ty * 0.45f)
                pixels[y * w + x] = rgb(
                    (238f * shadow).toInt(),
                    (216f * shadow).toInt(),
                    (152f * shadow).toInt()
                )
            }
        }

        // Title bar + 14 text lines
        for (y in 110 until 132) {
            for (x in 140 until 580) {
                if (((x - 140) % 90) in 76..89) continue
                pixels[y * w + x] = rgb(28, 24, 22)
            }
        }
        for (row in 0 until 14) {
            val y0 = 180 + row * 38
            val endX = if (row % 5 == 4) 470 else 620
            for (x in 100 until endX) {
                if (((x - 100) % 58) in 46..57) continue
                val stroke = if (x % 7 == 0) 9 else 6
                for (y in y0 until y0 + stroke) {
                    pixels[y * w + x] = rgb(36, 32, 28)
                }
            }
        }

        // Blue signature stroke
        for (x in 120 until 320) {
            val dy = (kotlin.math.sin((x - 120) * 0.08) * 14).toInt()
            for (t in -3..3) {
                val yy = 785 + dy + t
                if (yy in 0 until h) pixels[yy * w + x] = rgb(24, 62, 188)
            }
        }

        // Red circular stamp
        val scx = 535
        val scy = 805
        for (y in (scy - 64)..(scy + 64)) {
            for (x in (scx - 64)..(scx + 64)) {
                val d = kotlin.math.hypot((x - scx).toDouble(), (y - scy).toDouble())
                if ((d in 54.0..61.0) || (d in 41.0..44.0) || (abs(y - scy) < 5 && abs(x - scx) < 34)) {
                    pixels[y * w + x] = rgb(198, 38, 38)
                }
            }
        }

        val upright = ImageBuffer(w, h, pixels)
        val fill = ImageOps.estimatePaperFillColor(upright)
        val tilted = ImageOps.rotateWithFill(upright, 5.8f, fill)

        val skew = AutoDeskewer.detectSkewAngle(tilted)
        assertTrue("Expected skew correction near -5.8°, got ${skew.angleDegrees}", abs(skew.angleDegrees + 5.8f) <= 0.7f)

        val processed = DocumentPipeline.processFull(
            source = tilted,
            rotation90 = 0,
            cropQuad = CropQuad.FULL,
            deskewAngle = skew.angleDegrees,
            enhanceParams = FilterPreset.MAGIC_COLOR.defaultParams()
        )

        // Confirm corners and background are white and neutral
        val cTL = processed.pixels[30 * processed.width + 30]
        val cBR = processed.pixels[(processed.height - 30) * processed.width + (processed.width - 30)]
        assertTrue("TL corner should be white", ((cTL ushr 16) and 0xFF) >= 245 && (cTL and 0xFF) >= 245)
        assertTrue("BR corner should be white", ((cBR ushr 16) and 0xFF) >= 245 && (cBR and 0xFF) >= 245)

        val outDir = File("/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/cb3cbcab-e3e0-474a-96aa-80a8d3877a93/scratch")
        outDir.mkdirs()
        writePng(tilted, File(outDir, "pipeline_before.png"))
        writePng(processed, File(outDir, "pipeline_after.png"))
    }

    private fun writePng(buf: ImageBuffer, file: File) {
        val raw = ByteArrayOutputStream()
        for (y in 0 until buf.height) {
            raw.write(0) // filter type 0 (None)
            val row = y * buf.width
            for (x in 0 until buf.width) {
                val c = buf.pixels[row + x]
                raw.write((c ushr 16) and 0xFF)
                raw.write((c ushr 8) and 0xFF)
                raw.write(c and 0xFF)
            }
        }
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed).use { it.write(raw.toByteArray()) }

        FileOutputStream(file).use { fos ->
            val dos = DataOutputStream(fos)
            // PNG signature
            dos.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            // IHDR
            val ihdr = ByteArrayOutputStream()
            val idos = DataOutputStream(ihdr)
            idos.writeInt(buf.width)
            idos.writeInt(buf.height)
            idos.writeByte(8) // bit depth
            idos.writeByte(2) // RGB
            idos.writeByte(0) // compression
            idos.writeByte(0) // filter
            idos.writeByte(0) // interlace
            writeChunk(dos, "IHDR", ihdr.toByteArray())
            writeChunk(dos, "IDAT", compressed.toByteArray())
            writeChunk(dos, "IEND", ByteArray(0))
        }
    }

    private fun writeChunk(dos: DataOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        dos.writeInt(data.size)
        dos.write(typeBytes)
        dos.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        dos.writeInt(crc.value.toInt())
    }
}
