package com.clearscan.pdf.io

import com.clearscan.pdf.engine.CleanParams
import com.clearscan.pdf.engine.CropQuad
import com.clearscan.pdf.engine.EnhanceParams
import com.clearscan.pdf.engine.EraseStroke
import com.clearscan.pdf.engine.FilterPreset
import com.clearscan.pdf.engine.PointF2D
import com.clearscan.pdf.state.ScanDocument
import com.clearscan.pdf.state.ScannedPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentRepositoryTest {

    @Test
    fun roundTripsMultipleDocumentsAndRectifyQuadJson() {
        val doc1 = ScanDocument(
            id = "doc-1",
            title = "Surat \"Serah Terima\"\\PN Pagar Alam",
            createdAtMillis = 1700000000000L,
            updatedAtMillis = 1700000123456L,
            lastExportedPdfName = "Surat_Serah_Terima.pdf",
            pages = listOf(
                ScannedPage(
                    id = "p-1",
                    sourceFilePath = "/data/pages/p1.jpg",
                    thumbnailPath = "/data/thumbs/t1.jpg",
                    sourceWidth = 4000,
                    sourceHeight = 3000,
                    rotation90 = 90,
                    cropQuad = CropQuad(
                        PointF2D(0.05f, 0.08f),
                        PointF2D(0.95f, 0.09f),
                        PointF2D(0.97f, 0.94f),
                        PointF2D(0.02f, 0.92f)
                    ),
                    rectifyQuad = CropQuad(
                        PointF2D(-0.04f, -0.01f),
                        PointF2D(1.03f, 0.02f),
                        PointF2D(0.99f, 1.01f),
                        PointF2D(0.06f, 0.98f)
                    ),
                    autoDeskewEnabled = true,
                    deskewAngle = 0f,
                    detectedDeskewAngle = 0f,
                    detectedDeskewConfidence = 2.2f,
                    deskewSummary = "Rata 2D • 14 baris & 4 garis",
                    enhanceParams = EnhanceParams(
                        preset = FilterPreset.AI_CLARITY,
                        paperWhiten = 0.96f,
                        brightness = 0.01f,
                        contrast = 0.34f,
                        inkDetail = 0.68f,
                        colorVibrance = 0.58f
                    ),
                    cleanParams = CleanParams(
                        autoRemoveBlackMarks = true,
                        autoStrength = 0.72f,
                        eraseStrokes = listOf(
                            EraseStroke(
                                points = listOf(PointF2D(0.05f, 0.10f), PointF2D(0.09f, 0.25f)),
                                radiusNorm = 0.04f
                            )
                        )
                    ),
                    revision = 3
                ),
                ScannedPage(
                    id = "p-2",
                    sourceFilePath = "/data/pages/p2.jpg",
                    thumbnailPath = "/data/thumbs/t2.jpg",
                    rectifyQuad = null,
                    deskewAngle = -1.2f,
                    deskewSummary = "10 baris • -1,2°"
                )
            )
        )

        val doc2 = ScanDocument(
            id = "doc-2",
            title = "KTP & NPWP\nArsip",
            createdAtMillis = 1700000200000L,
            updatedAtMillis = 1700000200000L,
            lastExportedPdfName = null,
            pages = emptyList()
        )

        val json = DocumentRepository.serializeDocuments(listOf(doc1, doc2))
        val parsed = DocumentRepository.deserializeDocuments(json)

        assertEquals(2, parsed.size)
        val r1 = parsed[0]
        assertEquals(doc1.id, r1.id)
        assertEquals(doc1.title, r1.title)
        assertEquals(doc1.lastExportedPdfName, r1.lastExportedPdfName)
        assertEquals(2, r1.pages.size)

        val rp1 = r1.pages[0]
        assertEquals(4000, rp1.sourceWidth)
        assertEquals(90, rp1.rotation90)
        assertNotNull(rp1.rectifyQuad)
        assertEquals(-0.04f, rp1.rectifyQuad!!.topLeft.x, 1e-4f)
        assertEquals(1.03f, rp1.rectifyQuad!!.topRight.x, 1e-4f)
        assertEquals("Rata 2D • 14 baris & 4 garis", rp1.deskewSummary)
        assertEquals(FilterPreset.AI_CLARITY, rp1.enhanceParams.preset)
        assertEquals(0.96f, rp1.enhanceParams.paperWhiten, 1e-4f)
        assertTrue(rp1.cleanParams.autoRemoveBlackMarks)
        assertEquals(0.72f, rp1.cleanParams.autoStrength, 1e-4f)
        assertEquals(1, rp1.cleanParams.eraseStrokes.size)
        assertEquals(0.04f, rp1.cleanParams.eraseStrokes[0].radiusNorm, 1e-4f)
        assertEquals(2, rp1.cleanParams.eraseStrokes[0].points.size)
        assertEquals(0.09f, rp1.cleanParams.eraseStrokes[0].points[1].x, 1e-4f)
        assertEquals(3, rp1.revision)

        val rp2 = r1.pages[1]
        assertNull(rp2.rectifyQuad)
        assertEquals(-1.2f, rp2.deskewAngle, 1e-4f)
        assertFalse(rp2.cleanParams.autoRemoveBlackMarks)
        assertTrue(rp2.cleanParams.eraseStrokes.isEmpty())

        val r2 = parsed[1]
        assertEquals(doc2.title, r2.title)
        assertNull(r2.lastExportedPdfName)
        assertEquals(0, r2.pages.size)
    }

    @Test
    fun legacyJsonWithoutCleanParamsDefaultsSafelyToOff() {
        val legacy = """[{"id":"d1","title":"Legacy","createdAtMillis":1,"updatedAtMillis":1,"lastExportedPdfName":null,"pages":[{"id":"p1","sourceFilePath":"/tmp/a.jpg","thumbnailPath":"","sourceWidth":100,"sourceHeight":200,"rotation90":0,"cropQuad":[0,0,1,0,1,1,0,1],"rectifyQuad":null,"autoDeskewEnabled":true,"deskewAngle":0,"detectedDeskewAngle":0,"detectedDeskewConfidence":0,"deskewSummary":"","enhanceParams":{"preset":"MAGIC_COLOR","paperWhiten":0.96,"brightness":0,"contrast":0.34,"inkDetail":0.65,"colorVibrance":0.6},"revision":1}]}]"""
        val parsed = DocumentRepository.deserializeDocuments(legacy)
        assertEquals(1, parsed.size)
        val cp = parsed[0].pages[0].cleanParams
        assertFalse(cp.autoRemoveBlackMarks)
        assertEquals(0.65f, cp.autoStrength, 1e-4f)
        assertTrue(cp.eraseStrokes.isEmpty())
    }
}
