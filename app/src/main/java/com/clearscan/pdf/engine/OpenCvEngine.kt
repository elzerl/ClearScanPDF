package com.clearscan.pdf.engine

import android.content.Context
import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.dnn.Dnn
import org.opencv.dnn.Net
import org.opencv.imgproc.Imgproc
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Native C++ OpenCV 4.10.0 document processing engine.
 *
 * All native [Mat] allocations are deterministically released in `finally` blocks.
 * If OpenCV native libraries cannot load (e.g., during JVM unit tests),
 * [ensureInitialized] safely returns `false` so [ProcessingEngine] falls back
 * transparently to the pure-Kotlin engine.
 */
object OpenCvEngine {

    // 0 = uninitialized, 1 = ready, -1 = failed
    private val initState = AtomicInteger(0)

    private const val DOC_ALIGNER_ASSET = "models/docaligner_lcnet100_fp16.onnx"
    private const val DOC_ALIGNER_FILENAME = "docaligner_lcnet100_fp16_v1.onnx"
    private val neuralLock = Any()

    @Volatile
    private var docAlignerNet: Net? = null

    fun ensureInitialized(): Boolean {
        val cur = initState.get()
        if (cur != 0) return cur == 1
        return synchronized(this) {
            val again = initState.get()
            if (again != 0) return@synchronized again == 1
            val ok = try {
                OpenCVLoader.initLocal()
            } catch (_: Throwable) {
                false
            }
            initState.set(if (ok) 1 else -1)
            ok
        }
    }

    fun isNeuralDetectorReady(): Boolean = docAlignerNet != null

    /**
     * Copies the bundled DocAligner PP-LCNet100 FP16 ONNX model from APK assets
     * into app-private storage (atomically via `.tmp`) and loads it into OpenCV 4.10.0 DNN.
     * Fully offline and thread-safe.
     */
    fun initNeuralDetector(context: Context): Boolean {
        if (docAlignerNet != null) return true
        if (!ensureInitialized()) return false
        return synchronized(neuralLock) {
            if (docAlignerNet != null) return@synchronized true
            try {
                val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
                val modelFile = File(modelsDir, DOC_ALIGNER_FILENAME)
                if (!modelFile.exists() || modelFile.length() < 1_000_000L) {
                    val tmpFile = File(modelsDir, "$DOC_ALIGNER_FILENAME.tmp")
                    context.assets.open(DOC_ALIGNER_ASSET).use { input ->
                        tmpFile.outputStream().use { output ->
                            input.copyTo(output, bufferSize = 32 * 1024)
                        }
                    }
                    if (modelFile.exists()) modelFile.delete()
                    if (!tmpFile.renameTo(modelFile)) {
                        tmpFile.copyTo(modelFile, overwrite = true)
                        tmpFile.delete()
                    }
                }
                val net = Dnn.readNetFromONNX(modelFile.absolutePath)
                if (net.empty()) {
                    false
                } else {
                    net.setPreferableBackend(Dnn.DNN_BACKEND_OPENCV)
                    net.setPreferableTarget(Dnn.DNN_TARGET_CPU)
                    docAlignerNet = net
                    true
                }
            } catch (_: Throwable) {
                false
            }
        }
    }

    /**
     * Runs the on-device neural 4-corner heatmap detector (BGR order, 256x256 input).
     * When the primary pass misses an edge-hugging sheet, retries once with 12%
     * dark-gray border padding so corners touching the frame border stay visible.
     */
    fun detectDocumentQuadNeural(
        bitmap: Bitmap,
        allowPaddedRetry: Boolean = true
    ): NeuralQuadResult? {
        val net = docAlignerNet ?: return null
        if (!ensureInitialized()) return null

        val srcRgba = Mat()
        val srcBgr = Mat()
        return try {
            Utils.bitmapToMat(bitmap, srcRgba)
            Imgproc.cvtColor(srcRgba, srcBgr, Imgproc.COLOR_RGBA2BGR)
            if (srcBgr.cols() < 32 || srcBgr.rows() < 32) return null

            val pass1 = runNeuralPass(net, srcBgr, padFrac = 0f)
            if (pass1 != null) return pass1

            if (allowPaddedRetry) {
                runNeuralPass(net, srcBgr, padFrac = 0.12f)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            srcBgr.release()
            srcRgba.release()
        }
    }

    private fun runNeuralPass(net: Net, srcBgr: Mat, padFrac: Float): NeuralQuadResult? {
        val padded = if (padFrac > 0f) Mat() else null
        var blob: Mat? = null
        var out: Mat? = null
        var flat: Mat? = null
        return try {
            val px = if (padFrac > 0f) (srcBgr.cols() * padFrac).roundToInt().coerceAtLeast(1) else 0
            val py = if (padFrac > 0f) (srcBgr.rows() * padFrac).roundToInt().coerceAtLeast(1) else 0
            val inputMat = if (padded != null) {
                Core.copyMakeBorder(
                    srcBgr, padded, py, py, px, px,
                    Core.BORDER_CONSTANT, Scalar(48.0, 48.0, 48.0)
                )
                padded
            } else {
                srcBgr
            }

            // CRITICAL: swapRB MUST be false — DocAligner LCNet100 expects BGR order in [0..1]
            blob = Dnn.blobFromImage(
                inputMat,
                1.0 / 255.0,
                Size(256.0, 256.0),
                Scalar(0.0, 0.0, 0.0),
                false,
                false,
                CvType.CV_32F
            )

            out = synchronized(neuralLock) {
                net.setInput(blob, "img")
                net.forward("heatmap")
            }

            if (out.dims() != 4 || out.size(1) < 4) return null
            val channels = out.size(1)
            val hmH = out.size(2)
            val hmW = out.size(3)
            if (hmW < 8 || hmH < 8) return null

            flat = out.reshape(1, channels)
            val data = FloatArray(channels * hmH * hmW)
            flat.get(0, 0, data)

            NeuralHeatmapDecoder.decode(
                heatmaps = data,
                hmW = hmW,
                hmH = hmH,
                padFracX = px.toFloat() / srcBgr.cols().toFloat(),
                padFracY = py.toFloat() / srcBgr.rows().toFloat(),
                minPeakThreshold = 0.25f
            )
        } finally {
            flat?.release()
            out?.release()
            blob?.release()
            padded?.release()
        }
    }

    /**
     * Detects the document quadrilateral using CIE-LAB center-seeded paper segmentation
     * with morphological closing + Huber [Imgproc.fitLine] corner refinement, plus a
     * bilateral+Canny fallback for white-paper-on-white-desk scenes.
     */
    fun detectDocumentQuad(bitmap: Bitmap): CropQuad? {
        if (!ensureInitialized()) return null
        val srcRgba = Mat()
        val srcBgr = Mat()
        val smallBgr = Mat()
        val closedBgr = Mat()
        val closedLab = Mat()
        val gray = Mat()
        val gradX = Mat()
        val gradY = Mat()
        val gradMag = Mat()
        var kernel: Mat? = null

        return try {
            Utils.bitmapToMat(bitmap, srcRgba)
            Imgproc.cvtColor(srcRgba, srcBgr, Imgproc.COLOR_RGBA2BGR)

            val maxDim = 320.0
            val longest = max(srcBgr.cols(), srcBgr.rows()).toDouble()
            val scale = if (longest > maxDim) maxDim / longest else 1.0
            val w = max(1, (srcBgr.cols() * scale).roundToInt())
            val h = max(1, (srcBgr.rows() * scale).roundToInt())
            if (w < 40 || h < 40) return CropQuad.FULL

            Imgproc.resize(srcBgr, smallBgr, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)

            val kSize = max(5, (min(w, h) / 28) or 1)
            kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kSize.toDouble(), kSize.toDouble()))
            Imgproc.morphologyEx(smallBgr, closedBgr, Imgproc.MORPH_CLOSE, kernel)

            Imgproc.cvtColor(closedBgr, closedLab, Imgproc.COLOR_BGR2Lab)
            Imgproc.cvtColor(closedBgr, gray, Imgproc.COLOR_BGR2GRAY)
            Imgproc.Sobel(gray, gradX, CvType.CV_32F, 1, 0, 3)
            Imgproc.Sobel(gray, gradY, CvType.CV_32F, 0, 1, 3)
            Core.magnitude(gradX, gradY, gradMag)

            val magData = FloatArray(w * h)
            gradMag.get(0, 0, magData)

            val labBytes = ByteArray(w * h * 3)
            closedLab.get(0, 0, labBytes)

            // Center-seeded paper LAB estimation (brightest 65% in central [0.30..0.70])
            val cx0 = (w * 0.30f).toInt()
            val cx1 = (w * 0.70f).toInt().coerceAtLeast(cx0 + 1)
            val cy0 = (h * 0.30f).toInt()
            val cy1 = (h * 0.70f).toInt().coerceAtLeast(cy0 + 1)

            val centerIdx = ArrayList<Int>((cx1 - cx0) * (cy1 - cy0))
            for (y in cy0 until cy1) {
                val row = y * w
                for (x in cx0 until cx1) {
                    centerIdx.add(row + x)
                }
            }
            if (centerIdx.size < 20) return CropQuad.FULL

            val sortedByL = centerIdx.sortedBy { labBytes[it * 3].toInt() and 0xFF }
            val startBright = (sortedByL.size * 0.35f).toInt().coerceIn(0, sortedByL.size - 1)
            val bright = sortedByL.subList(startBright, sortedByL.size)

            val pL = bright.map { labBytes[it * 3].toInt() and 0xFF }.sorted()[bright.size / 2].toFloat()
            val pA = bright.map { labBytes[it * 3 + 1].toInt() and 0xFF }.sorted()[bright.size / 2].toFloat()
            val pB = bright.map { labBytes[it * 3 + 2].toInt() and 0xFF }.sorted()[bright.size / 2].toFloat()

            val n = w * h
            val distBytes = ByteArray(n)
            val centerDists = ArrayList<Int>(centerIdx.size)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val idx = row + x
                    val o = idx * 3
                    val l = (labBytes[o].toInt() and 0xFF).toFloat()
                    val a = (labBytes[o + 1].toInt() and 0xFF).toFloat()
                    val b = (labBytes[o + 2].toInt() and 0xFF).toFloat()
                    val chromaDist = hypot(a - pA, b - pB)
                    val lDiff = if (l < pL) (pL - l) * 0.65f else (l - pL) * 0.35f
                    val d = (chromaDist * 2.4f + lDiff).roundToInt().coerceIn(0, 255)
                    distBytes[idx] = d.toByte()
                    if (x in cx0 until cx1 && y in cy0 until cy1) {
                        centerDists.add(d)
                    }
                }
            }

            centerDists.sort()
            val p80Center = centerDists[(centerDists.size * 0.80f).toInt().coerceIn(0, centerDists.size - 1)]

            val distMat = Mat(h, w, CvType.CV_8UC1)
            val otsuMask = Mat()
            val otsuT = try {
                distMat.put(0, 0, distBytes)
                Imgproc.threshold(distMat, otsuMask, 0.0, 255.0, Imgproc.THRESH_BINARY_INV or Imgproc.THRESH_OTSU)
            } finally {
                otsuMask.release()
            }

            val thresholds = listOf(
                max(16.0, p80Center * 1.35 + 6.0),
                max(20.0, p80Center * 1.9 + 10.0),
                otsuT.coerceIn(18.0, 130.0),
                max(32.0, p80Center * 2.6 + 20.0)
            )

            var bestQuad: CropQuad? = null
            var bestScore = -1f
            var sawFull = false

            try {
                for (t in thresholds) {
                    val res = evaluateLabThreshold(distMat, magData, w, h, t) ?: continue
                    if (res.first.isFull()) {
                        sawFull = true
                    } else if (res.second > bestScore) {
                        bestScore = res.second
                        bestQuad = res.first
                    }
                }
            } finally {
                distMat.release()
            }

            if (bestQuad != null) return bestQuad

            if (sawFull) {
                val cannyQuad = detectCannyFallback(smallBgr, w, h)
                if (cannyQuad != null) return cannyQuad
            }

            CropQuad.FULL
        } catch (_: Throwable) {
            null
        } finally {
            kernel?.release()
            srcRgba.release()
            srcBgr.release()
            smallBgr.release()
            closedBgr.release()
            closedLab.release()
            gray.release()
            gradX.release()
            gradY.release()
            gradMag.release()
        }
    }

    private fun evaluateLabThreshold(
        distMat: Mat,
        gradMag: FloatArray,
        w: Int,
        h: Int,
        threshold: Double
    ): Pair<CropQuad, Float>? {
        val bin = Mat()
        val opened = Mat()
        val filled = Mat.zeros(h, w, CvType.CV_8UC1)
        val hierarchy = Mat()
        val openKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        val contours = ArrayList<MatOfPoint>()
        val hullIdx = MatOfInt()

        return try {
            Imgproc.threshold(distMat, bin, threshold, 255.0, Imgproc.THRESH_BINARY_INV)
            Imgproc.morphologyEx(bin, opened, Imgproc.MORPH_OPEN, openKernel)
            Imgproc.findContours(opened, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            if (contours.isEmpty()) return null

            val cx0 = w * 0.25
            val cx1 = w * 0.75
            val cy0 = h * 0.25
            val cy1 = h * 0.75

            var bestContour: MatOfPoint? = null
            var bestOverlap = -1.0
            for (c in contours) {
                val rect = Imgproc.boundingRect(c)
                val ix0 = max(cx0, rect.x.toDouble())
                val iy0 = max(cy0, rect.y.toDouble())
                val ix1 = min(cx1, (rect.x + rect.width).toDouble())
                val iy1 = min(cy1, (rect.y + rect.height).toDouble())
                val interBox = max(0.0, ix1 - ix0) * max(0.0, iy1 - iy0)
                if (interBox <= 0.0) continue
                val area = Imgproc.contourArea(c)
                val score = area * (interBox / ((cx1 - cx0) * (cy1 - cy0)))
                if (score > bestOverlap) {
                    bestOverlap = score
                    bestContour = c
                }
            }
            val target = bestContour ?: return null
            val compArea = Imgproc.contourArea(target)
            val totalArea = (w * h).toDouble()
            val areaRatio = compArea / totalArea
            if (areaRatio < 0.16) return null
            if (areaRatio >= 0.97) return CropQuad.FULL to 0.50f

            // Rasterize filled contour for IoU scoring
            Imgproc.drawContours(filled, listOf(target), 0, Scalar(255.0), -1)

            // Convex hull -> collapse to 4 corners
            Imgproc.convexHull(target, hullIdx)
            val targetArr = target.toArray()
            val idxArr = hullIdx.toArray()
            if (idxArr.size < 4) return null

            val hullPts = ensureCcw(idxArr.map { PointF2D(targetArr[it].x.toFloat(), targetArr[it].y.toFloat()) })
            val collapsed = collapseToFourCorners(hullPts, w.toFloat(), h.toFloat()) ?: return null
            val ordered = orderCorners(collapsed)

            // Refine each of the 4 sides via Huber fitLine on contour points near the side
            val refined = refineWithHuberFitLine(ordered, targetArr, w.toFloat(), h.toFloat())
            val clamped = refined.map {
                PointF2D(it.x.coerceIn(0f, w - 1f), it.y.coerceIn(0f, h - 1f))
            }
            val quadPx = orderCorners(applyInwardTrim(clamped, w.toFloat(), h.toFloat()))
            if (!isValidConvexQuad(quadPx)) return null

            val quadAreaRatio = polygonArea(quadPx) / (w * h).toFloat()
            if (quadAreaRatio < 0.16f || quadAreaRatio > 0.985f) return null

            val filledBytes = ByteArray(w * h)
            filled.get(0, 0, filledBytes)
            val iou = computeQuadIoU(quadPx, filledBytes, w, h)
            if (iou < 0.78f) return null

            val edgeSupport = computeEdgeSupport(quadPx, gradMag, w, h)
            var score = iou * 0.72f + edgeSupport * 0.28f
            if (iou >= 0.86f && quadAreaRatio <= 0.94f) score += 0.05f

            val normQuad = CropQuad(
                topLeft = PointF2D(quadPx[0].x / (w - 1f), quadPx[0].y / (h - 1f)),
                topRight = PointF2D(quadPx[1].x / (w - 1f), quadPx[1].y / (h - 1f)),
                bottomRight = PointF2D(quadPx[2].x / (w - 1f), quadPx[2].y / (h - 1f)),
                bottomLeft = PointF2D(quadPx[3].x / (w - 1f), quadPx[3].y / (h - 1f))
            ).clamped().ordered()

            normQuad to score
        } finally {
            contours.forEach { it.release() }
            hullIdx.release()
            openKernel.release()
            hierarchy.release()
            filled.release()
            opened.release()
            bin.release()
        }
    }

    private fun detectCannyFallback(smallBgr: Mat, w: Int, h: Int): CropQuad? {
        val filtered = Mat()
        val edges = Mat()
        val dilated = Mat()
        val hierarchy = Mat()
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        val contours = ArrayList<MatOfPoint>()
        val c2f = MatOfPoint2f()
        val approx = MatOfPoint2f()

        return try {
            Imgproc.bilateralFilter(smallBgr, filtered, 7, 50.0, 50.0)
            Imgproc.Canny(filtered, edges, 50.0, 150.0)
            Imgproc.dilate(edges, dilated, k)
            Imgproc.findContours(dilated, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            val totalArea = (w * h).toDouble()
            var bestArea = 0.0
            var bestQuad: CropQuad? = null

            for (c in contours) {
                val area = Imgproc.contourArea(c)
                if (area < totalArea * 0.20 || area > totalArea * 0.94 || area <= bestArea) continue
                c2f.fromArray(*c.toArray())
                val peri = Imgproc.arcLength(c2f, true)
                Imgproc.approxPolyDP(c2f, approx, peri * 0.02, true)
                val pts = approx.toArray()
                if (pts.size == 4) {
                    val ordered = orderCorners(pts.map { PointF2D(it.x.toFloat(), it.y.toFloat()) })
                    if (isValidConvexQuad(ordered, 52.0, 128.0)) {
                        bestArea = area
                        bestQuad = CropQuad(
                            topLeft = PointF2D(ordered[0].x / (w - 1f), ordered[0].y / (h - 1f)),
                            topRight = PointF2D(ordered[1].x / (w - 1f), ordered[1].y / (h - 1f)),
                            bottomRight = PointF2D(ordered[2].x / (w - 1f), ordered[2].y / (h - 1f)),
                            bottomLeft = PointF2D(ordered[3].x / (w - 1f), ordered[3].y / (h - 1f))
                        ).clamped().ordered()
                    }
                }
            }
            bestQuad
        } finally {
            contours.forEach { it.release() }
            c2f.release()
            approx.release()
            k.release()
            hierarchy.release()
            dilated.release()
            edges.release()
            filtered.release()
        }
    }

    private fun refineWithHuberFitLine(
        corners: List<PointF2D>,
        contourPts: Array<Point>,
        w: Float,
        h: Float
    ): List<PointF2D> {
        val lines = Array<DoubleArray?>(4) { null } // [a, b, c] with ax+by+c=0
        val lineMat = Mat()
        val sideMat = MatOfPoint2f()

        try {
            for (i in 0 until 4) {
                val a = corners[i]
                val b = corners[(i + 1) % 4]
                val abx = b.x - a.x
                val aby = b.y - a.y
                val len = hypot(abx, aby)
                if (len < 12f) continue
                val ux = abx / len
                val uy = aby / len

                val sidePts = ArrayList<Point>()
                for (p in contourPts) {
                    val vx = p.x.toFloat() - a.x
                    val vy = p.y.toFloat() - a.y
                    val proj = (vx * ux + vy * uy) / len
                    if (proj < 0.12f || proj > 0.88f) continue
                    val perp = abs(vx * (-uy) + vy * ux)
                    if (perp <= 5.5f) {
                        sidePts.add(p)
                    }
                }
                if (sidePts.size >= 6) {
                    sideMat.fromList(sidePts)
                    Imgproc.fitLine(sideMat, lineMat, Imgproc.DIST_HUBER, 0.0, 0.01, 0.01)
                    val l = FloatArray(4)
                    lineMat.get(0, 0, l)
                    val vx = l[0].toDouble()
                    val vy = l[1].toDouble()
                    val x0 = l[2].toDouble()
                    val y0 = l[3].toDouble()
                    val la = -vy
                    val lb = vx
                    val lc = -(la * x0 + lb * y0)
                    lines[i] = doubleArrayOf(la, lb, lc)
                }
            }
        } finally {
            lineMat.release()
            sideMat.release()
        }

        val maxShift = max(w, h) * 0.12f
        val refined = ArrayList<PointF2D>(4)
        for (i in 0 until 4) {
            val lPrev = lines[(i + 3) % 4]
            val lCur = lines[i]
            val fallback = corners[i]
            if (lPrev == null || lCur == null) {
                refined.add(fallback)
                continue
            }
            val det = lPrev[0] * lCur[1] - lCur[0] * lPrev[1]
            if (abs(det) < 1e-7) {
                refined.add(fallback)
                continue
            }
            val ix = ((lPrev[1] * lCur[2] - lCur[1] * lPrev[2]) / det).toFloat()
            val iy = ((lCur[0] * lPrev[2] - lPrev[0] * lCur[2]) / det).toFloat()
            if (hypot(ix - fallback.x, iy - fallback.y) > maxShift) {
                refined.add(fallback)
            } else {
                refined.add(PointF2D(ix, iy))
            }
        }
        return refined
    }

    /**
     * Exact single-pass perspective dewarp using OpenCV [Imgproc.INTER_CUBIC] directly
     * from full raw source resolution to avoid double-resampling softness.
     */
    fun warpPerspectiveCubic(source: Bitmap, quad: CropQuad, maxOutDim: Int = 0): Bitmap? {
        if (!ensureInitialized()) return null
        val norm = quad.clamped().ordered()
        if (norm.isFull() && (maxOutDim <= 0 || max(source.width, source.height) <= maxOutDim)) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val srcRgba = Mat()
        val dstRgba = Mat()
        val srcPts = MatOfPoint2f()
        val dstPts = MatOfPoint2f()
        var transform: Mat? = null

        return try {
            Utils.bitmapToMat(source, srcRgba)
            val sw = srcRgba.cols().toDouble()
            val sh = srcRgba.rows().toDouble()
            val maxSX = sw - 1.0
            val maxSY = sh - 1.0

            val tl = Point(norm.topLeft.x * maxSX, norm.topLeft.y * maxSY)
            val tr = Point(norm.topRight.x * maxSX, norm.topRight.y * maxSY)
            val br = Point(norm.bottomRight.x * maxSX, norm.bottomRight.y * maxSY)
            val bl = Point(norm.bottomLeft.x * maxSX, norm.bottomLeft.y * maxSY)

            val widthTop = hypot(tr.x - tl.x, tr.y - tl.y)
            val widthBot = hypot(br.x - bl.x, br.y - bl.y)
            val heightLeft = hypot(bl.x - tl.x, bl.y - tl.y)
            val heightRight = hypot(br.x - tr.x, br.y - tr.y)

            var outW = max(widthTop, widthBot).coerceAtLeast(64.0)
            var outH = max(heightLeft, heightRight).coerceAtLeast(64.0)
            val limit = if (maxOutDim > 0) maxOutDim.toDouble() else max(sw, sh)
            val longest = max(outW, outH)
            if (longest > limit) {
                val r = limit / longest
                outW *= r
                outH *= r
            }
            val iW = outW.roundToInt().coerceAtLeast(64)
            val iH = outH.roundToInt().coerceAtLeast(64)

            if (norm.isFull()) {
                val interp = if (iW < source.width || iH < source.height) Imgproc.INTER_AREA else Imgproc.INTER_CUBIC
                Imgproc.resize(srcRgba, dstRgba, Size(iW.toDouble(), iH.toDouble()), 0.0, 0.0, interp)
            } else {
                srcPts.fromArray(tl, tr, br, bl)
                dstPts.fromArray(
                    Point(0.0, 0.0),
                    Point((iW - 1).toDouble(), 0.0),
                    Point((iW - 1).toDouble(), (iH - 1).toDouble()),
                    Point(0.0, (iH - 1).toDouble())
                )
                transform = Imgproc.getPerspectiveTransform(srcPts, dstPts)
                Imgproc.warpPerspective(
                    srcRgba,
                    dstRgba,
                    transform,
                    Size(iW.toDouble(), iH.toDouble()),
                    Imgproc.INTER_CUBIC,
                    Core.BORDER_REPLICATE
                )
            }

            val outBmp = Bitmap.createBitmap(iW, iH, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(dstRgba, outBmp)
            outBmp
        } catch (_: Throwable) {
            null
        } finally {
            transform?.release()
            srcPts.release()
            dstPts.release()
            srcRgba.release()
            dstRgba.release()
        }
    }

    /**
     * Rotates [source] CLOCKWISE by [angleDeg] using OpenCV [Imgproc.INTER_CUBIC]
     * and [Core.BORDER_REPLICATE].
     *
     * Note: OpenCV's [Imgproc.getRotationMatrix2D] treats positive angles as
     * counter-clockwise, so we pass `-angleDeg.toDouble()`.
     */
    fun rotateDeskewCubic(source: Bitmap, angleDeg: Float): Bitmap? {
        if (!ensureInitialized()) return null
        if (abs(angleDeg) < 0.05f) return source

        val srcRgba = Mat()
        val dstRgba = Mat()
        var rotMat: Mat? = null

        return try {
            Utils.bitmapToMat(source, srcRgba)
            val w = srcRgba.cols()
            val h = srcRgba.rows()
            val center = Point((w - 1) * 0.5, (h - 1) * 0.5)
            // Negate angle: OpenCV is CCW-positive, our AutoDeskewer convention is CW-positive
            rotMat = Imgproc.getRotationMatrix2D(center, -angleDeg.toDouble(), 1.0)
            Imgproc.warpAffine(
                srcRgba,
                dstRgba,
                rotMat,
                Size(w.toDouble(), h.toDouble()),
                Imgproc.INTER_CUBIC,
                Core.BORDER_REPLICATE
            )
            val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(dstRgba, outBmp)
            outBmp
        } catch (_: Throwable) {
            null
        } finally {
            rotMat?.release()
            srcRgba.release()
            dstRgba.release()
        }
    }

    /**
     * Single-pass composite warp combining 4-point perspective [cropQuad], optional unclamped
     * 2D [rectifyQuad] ("Rata Cetak"), and CW-positive [deskewAngle] into ONE OpenCV
     * [Imgproc.INTER_CUBIC] [Imgproc.warpPerspective] call so text never softens from
     * double resampling.
     */
    fun warpCompositeCubic(
        source: Bitmap,
        cropQuad: CropQuad,
        rectifyQuad: CropQuad?,
        deskewAngle: Float,
        maxOutDim: Int = 0,
        documentAspect: DocumentAspect = DocumentAspect.ORIGINAL
    ): Bitmap? {
        if (!ensureInitialized()) return null
        val norm = cropQuad.clamped().ordered()
        val (targetW, targetH) = PerspectiveWarper.computeOutputDimensions(
            source.width, source.height, norm, documentAspect, maxOutDim
        )
        val isIdentityGeom = norm.isFull() && rectifyQuad == null && abs(deskewAngle) < 0.1f
        if (isIdentityGeom && targetW == source.width && targetH == source.height) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val srcRgba = Mat()
        val dstRgba = Mat()
        val cropSrcPts = MatOfPoint2f()
        val rectPts = MatOfPoint2f()
        val rectSrcPts = MatOfPoint2f()
        val mCrop = Mat.eye(3, 3, CvType.CV_64F)
        val mRect = Mat.eye(3, 3, CvType.CV_64F)
        val mRot = Mat.eye(3, 3, CvType.CV_64F)
        val mTmp = Mat()
        val mTotal = Mat()
        val emptyMat = Mat()
        var cropH: Mat? = null
        var rectH: Mat? = null
        var rot2x3: Mat? = null
        var mPost: Mat? = null
        var mask: Mat? = null
        var invMask: Mat? = null
        var polyMat: MatOfPoint? = null

        return try {
            Utils.bitmapToMat(source, srcRgba)
            val sw = srcRgba.cols().toDouble()
            val sh = srcRgba.rows().toDouble()
            val (iW, iH) = PerspectiveWarper.computeOutputDimensions(
                sw.toInt(), sh.toInt(), norm, documentAspect, maxOutDim
            )

            if (isIdentityGeom) {
                Imgproc.resize(
                    srcRgba,
                    dstRgba,
                    Size(iW.toDouble(), iH.toDouble()),
                    0.0,
                    0.0,
                    Imgproc.INTER_LANCZOS4
                )
                val outBmp = Bitmap.createBitmap(iW, iH, Bitmap.Config.ARGB_8888)
                Utils.matToBitmap(dstRgba, outBmp)
                return outBmp
            }

            val maxSX = max(1.0, sw - 1.0)
            val maxSY = max(1.0, sh - 1.0)

            val tl = Point(norm.topLeft.x * maxSX, norm.topLeft.y * maxSY)
            val tr = Point(norm.topRight.x * maxSX, norm.topRight.y * maxSY)
            val br = Point(norm.bottomRight.x * maxSX, norm.bottomRight.y * maxSY)
            val bl = Point(norm.bottomLeft.x * maxSX, norm.bottomLeft.y * maxSY)

            val maxDX = max(1.0, (iW - 1).toDouble())
            val maxDY = max(1.0, (iH - 1).toDouble())

            rectPts.fromArray(
                Point(0.0, 0.0),
                Point(maxDX, 0.0),
                Point(maxDX, maxDY),
                Point(0.0, maxDY)
            )

            if (norm.isFull()) {
                mCrop.put(0, 0, maxDX / maxSX)
                mCrop.put(1, 1, maxDY / maxSY)
            } else {
                cropSrcPts.fromArray(tl, tr, br, bl)
                cropH = Imgproc.getPerspectiveTransform(cropSrcPts, rectPts)
                cropH.copyTo(mCrop)
            }

            if (rectifyQuad != null) {
                // Intentionally UNCLAMPED so edge characters remain unclipped
                rectSrcPts.fromArray(
                    Point(rectifyQuad.topLeft.x * maxDX, rectifyQuad.topLeft.y * maxDY),
                    Point(rectifyQuad.topRight.x * maxDX, rectifyQuad.topRight.y * maxDY),
                    Point(rectifyQuad.bottomRight.x * maxDX, rectifyQuad.bottomRight.y * maxDY),
                    Point(rectifyQuad.bottomLeft.x * maxDX, rectifyQuad.bottomLeft.y * maxDY)
                )
                rectH = Imgproc.getPerspectiveTransform(rectSrcPts, rectPts)
                rectH.copyTo(mRect)
            }

            if (abs(deskewAngle) >= 0.1f) {
                val center = Point(maxDX * 0.5, maxDY * 0.5)
                // Negate angle: OpenCV is CCW-positive, AutoDeskewer/TextGridRectifier are CW-positive
                rot2x3 = Imgproc.getRotationMatrix2D(center, -deskewAngle.toDouble(), 1.0)
                val rData = DoubleArray(6)
                rot2x3.get(0, 0, rData)
                mRot.put(0, 0, rData[0], rData[1], rData[2], rData[3], rData[4], rData[5])
            }

            Core.gemm(mRect, mCrop, 1.0, emptyMat, 0.0, mTmp)
            Core.gemm(mRot, mTmp, 1.0, emptyMat, 0.0, mTotal)

            Imgproc.warpPerspective(
                srcRgba,
                dstRgba,
                mTotal,
                Size(iW.toDouble(), iH.toDouble()),
                Imgproc.INTER_CUBIC,
                Core.BORDER_REPLICATE
            )

            // Mask pixels outside the projected cropped-paper polygon so expanded 2D margins
            // show clean paper color instead of desk background or stretched border lines.
            if (rectifyQuad != null) {
                mPost = Mat()
                Core.gemm(mRot, mRect, 1.0, emptyMat, 0.0, mPost)
                val postData = DoubleArray(9)
                mPost.get(0, 0, postData)

                val cornersIn = arrayOf(
                    0.0 to 0.0,
                    maxDX to 0.0,
                    maxDX to maxDY,
                    0.0 to maxDY
                )
                val validPoly = Array(4) { i ->
                    val (cx, cy) = cornersIn[i]
                    val denom = postData[6] * cx + postData[7] * cy + postData[8]
                    val safeD = if (abs(denom) < 1e-8) 1.0 else denom
                    val px = (postData[0] * cx + postData[1] * cy + postData[2]) / safeD
                    val py = (postData[3] * cx + postData[4] * cy + postData[5]) / safeD
                    Point(px.roundToInt().toDouble(), py.roundToInt().toDouble())
                }

                // Estimate paper fill RGB from central 60% of dstRgba (40x40 grid, 85th percentile)
                val histR = IntArray(256)
                val histG = IntArray(256)
                val histB = IntArray(256)
                val yStart = (iH * 0.20).toInt()
                val yEnd = (iH * 0.80).toInt().coerceAtLeast(yStart + 1)
                val xStart = (iW * 0.20).toInt()
                val xEnd = (iW * 0.80).toInt().coerceAtLeast(xStart + 1)
                var sampleCount = 0
                for (gy in 0 until 40) {
                    val sy = (yStart + gy * (yEnd - yStart) / 40).coerceIn(0, iH - 1)
                    for (gx in 0 until 40) {
                        val sx = (xStart + gx * (xEnd - xStart) / 40).coerceIn(0, iW - 1)
                        val v = dstRgba.get(sy, sx) ?: continue
                        if (v.size >= 3) {
                            histR[v[0].toInt().coerceIn(0, 255)]++
                            histG[v[1].toInt().coerceIn(0, 255)]++
                            histB[v[2].toInt().coerceIn(0, 255)]++
                            sampleCount++
                        }
                    }
                }
                val pR = if (sampleCount > 0) ImageOps.histogramPercentile(histR, sampleCount, 0.85f).toDouble() else 255.0
                val pG = if (sampleCount > 0) ImageOps.histogramPercentile(histG, sampleCount, 0.85f).toDouble() else 255.0
                val pB = if (sampleCount > 0) ImageOps.histogramPercentile(histB, sampleCount, 0.85f).toDouble() else 255.0

                mask = Mat.zeros(iH, iW, CvType.CV_8UC1)
                invMask = Mat()
                polyMat = MatOfPoint(*validPoly)
                Imgproc.fillConvexPoly(mask, polyMat, Scalar(255.0))
                Core.bitwise_not(mask, invMask)
                dstRgba.setTo(Scalar(pR, pG, pB, 255.0), invMask)
            }

            val outBmp = Bitmap.createBitmap(iW, iH, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(dstRgba, outBmp)
            outBmp
        } catch (_: Throwable) {
            null
        } finally {
            polyMat?.release()
            invMask?.release()
            mask?.release()
            mPost?.release()
            rot2x3?.release()
            rectH?.release()
            cropH?.release()
            emptyMat.release()
            mTotal.release()
            mTmp.release()
            mRot.release()
            mRect.release()
            mCrop.release()
            rectSrcPts.release()
            rectPts.release()
            cropSrcPts.release()
            srcRgba.release()
            dstRgba.release()
        }
    }

    /**
     * Native C++ OpenCV enhancement pipeline combining:
     * 1. Edge-preserving bilateral denoise (removes phone ISO grain while keeping text edges sharp)
     * 2. CIE-LAB local adaptive CLAHE clarity (applied ONLY to ink/midtones so white paper stays pure)
     * 3. Whiteness-coupled flat-field background division (removes yellow cast & shadows without halos)
     * 4. Chroma-aware high-pivot document tone curve + selective vibrance
     * 5. Background-safe unsharp masking
     */
    fun enhance(source: Bitmap, params: EnhanceParams): Bitmap? {
        if (!ensureInitialized()) return null
        if (params.preset == FilterPreset.ORIGINAL &&
            params.paperWhiten <= 0.001f &&
            abs(params.brightness) <= 0.001f &&
            abs(params.contrast) <= 0.001f &&
            params.inkDetail <= 0.001f &&
            abs(params.colorVibrance - 0.5f) <= 0.001f
        ) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val srcRgba = Mat()
        val srcBgr = Mat()
        val denoisedBgr = Mat()
        val outBgr = Mat()
        val blurBgr = Mat()
        val blurMedBgr = Mat()
        val sharpBgr = Mat()
        val outRgba = Mat()

        return try {
            Utils.bitmapToMat(source, srcRgba)
            Imgproc.cvtColor(srcRgba, srcBgr, Imgproc.COLOR_RGBA2BGR)

            val w = srcBgr.cols()
            val h = srcBgr.rows()
            val n = w * h

            // 1. Edge-preserving bilateral denoise preserves razor-sharp text strokes while cleaning ISO noise
            val isCamScanPro = params.preset == FilterPreset.CAMSCAN_PRO
            val working = if (isCamScanPro) {
                Imgproc.bilateralFilter(srcBgr, denoisedBgr, 7, 16.0, 16.0)
                denoisedBgr
            } else if (params.preset == FilterPreset.AI_CLARITY ||
                params.preset == FilterPreset.SHARPEN ||
                params.inkDetail > 0.35f
            ) {
                Imgproc.bilateralFilter(srcBgr, denoisedBgr, 5, 18.0, 18.0)
                denoisedBgr
            } else {
                srcBgr
            }

            // 2. Estimate illumination field (gentle global-anchored field for CamScan Pro)
            val whiten = params.paperWhiten.coerceIn(0f, 1f)
            val flatBgr = when {
                isCamScanPro && whiten > 0.001f -> applyGentleFlatFieldOpenCv(working, (whiten * 0.90f).coerceIn(0f, 0.90f))
                whiten > 0.001f -> applyFlatFieldWhiteningOpenCv(working, whiten)
                else -> working.clone()
            }

            // 3. CIE-LAB local adaptive CLAHE micro-clarity
            val claheBgr = if (isCamScanPro ||
                params.preset == FilterPreset.AI_CLARITY ||
                params.preset == FilterPreset.SHARPEN ||
                params.preset == FilterPreset.MAGIC_COLOR
            ) {
                try {
                    val clip = when (params.preset) {
                        FilterPreset.CAMSCAN_PRO -> 1.8
                        FilterPreset.SHARPEN -> 2.4
                        FilterPreset.AI_CLARITY -> 2.2
                        else -> 1.4
                    }
                    val blendWeight = when (params.preset) {
                        FilterPreset.CAMSCAN_PRO -> 0.28f
                        FilterPreset.SHARPEN -> 0.48f
                        FilterPreset.AI_CLARITY -> 0.45f
                        else -> 0.25f
                    }
                    val maxL = if (isCamScanPro) 236 else 228
                    val maxUpDelta = if (isCamScanPro) 10 else 8
                    applyInkOnlyClahe(flatBgr, clip, blendWeight, maxL, maxUpDelta)
                } finally {
                    flatBgr.release()
                }
            } else {
                flatBgr
            }

            // 4. Chroma-aware tone curve / CamScan Pro highlight-shoulder curve
            val bgrBytes = ByteArray(n * 3)
            try {
                claheBgr.get(0, 0, bgrBytes)
            } finally {
                claheBgr.release()
            }

            if (isCamScanPro) {
                applyCamScanProToneCurveInPlace(bgrBytes, params)
            } else {
                applyChromaAwareToneCurveInPlace(bgrBytes, params)
            }

            outBgr.create(h, w, CvType.CV_8UC3)
            outBgr.put(0, 0, bgrBytes)

            // 5. Background-safe OpenCV unsharp mask (dual-scale micro-contrast for CAMSCAN_PRO)
            val finalMat = if (params.inkDetail > 0.15f && w >= 3 && h >= 3) {
                val mult = when (params.preset) {
                    FilterPreset.CAMSCAN_PRO -> 1.02
                    FilterPreset.SHARPEN -> 1.02
                    FilterPreset.AI_CLARITY -> 0.95
                    FilterPreset.NO_SHADOW -> 0.65
                    else -> 0.78
                }
                val skipLum = if (isCamScanPro) 248f else 245f
                val amount = (params.inkDetail - 0.15f) * mult
                if (isCamScanPro) {
                    val medAmount = 0.18
                    Imgproc.GaussianBlur(outBgr, blurBgr, Size(0.0, 0.0), 0.9)
                    Imgproc.GaussianBlur(outBgr, blurMedBgr, Size(0.0, 0.0), 2.0)
                    Core.addWeighted(outBgr, 1.0 + amount, blurBgr, -amount, 0.0, sharpBgr)
                    Core.addWeighted(sharpBgr, 1.0 + medAmount, blurMedBgr, -medAmount, 0.0, sharpBgr)
                } else {
                    Imgproc.GaussianBlur(outBgr, blurBgr, Size(0.0, 0.0), 1.1)
                    Core.addWeighted(outBgr, 1.0 + amount, blurBgr, -amount, 0.0, sharpBgr)
                }
                // Restore spotless white paper pixels so backgrounds stay clean
                val origBgr = ByteArray(n * 3)
                val sharpArr = ByteArray(n * 3)
                outBgr.get(0, 0, origBgr)
                sharpBgr.get(0, 0, sharpArr)
                var i = 0
                while (i < origBgr.size) {
                    val b = origBgr[i].toInt() and 0xFF
                    val g = origBgr[i + 1].toInt() and 0xFF
                    val r = origBgr[i + 2].toInt() and 0xFF
                    val lum = 0.299f * r + 0.587f * g + 0.114f * b
                    if (lum >= skipLum) {
                        sharpArr[i] = origBgr[i]
                        sharpArr[i + 1] = origBgr[i + 1]
                        sharpArr[i + 2] = origBgr[i + 2]
                    }
                    i += 3
                }
                sharpBgr.put(0, 0, sharpArr)
                sharpBgr
            } else {
                outBgr
            }

            Imgproc.cvtColor(finalMat, outRgba, Imgproc.COLOR_BGR2RGBA)
            val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(outRgba, outBmp)
            outBmp
        } catch (_: Throwable) {
            null
        } finally {
            srcRgba.release()
            srcBgr.release()
            denoisedBgr.release()
            outBgr.release()
            blurBgr.release()
            blurMedBgr.release()
            sharpBgr.release()
            outRgba.release()
        }
    }

    private fun applyGentleFlatFieldOpenCv(srcBgr: Mat, effWhiten: Float): Mat {
        val w = srcBgr.cols()
        val h = srcBgr.rows()
        val small = Mat()
        val bgSmall = Mat()
        val bgBlur = Mat()
        val bgFull = Mat()
        val outMat = Mat()

        return try {
            val longest = max(w, h).toDouble()
            val scale = if (longest > 240.0) 240.0 / longest else 1.0
            val bw = max(8, (w * scale).roundToInt())
            val bh = max(8, (h * scale).roundToInt())

            Imgproc.resize(srcBgr, small, Size(bw.toDouble(), bh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            val smallBytes = ByteArray(bw * bh * 3)
            small.get(0, 0, smallBytes)

            val n = bw * bh
            val lumArr = FloatArray(n)
            val histRAll = IntArray(256)
            val histGAll = IntArray(256)
            val histBAll = IntArray(256)
            val histRLow = IntArray(256)
            val histGLow = IntArray(256)
            val histBLow = IntArray(256)
            var lowCount = 0
            for (i in 0 until n) {
                val b = smallBytes[i * 3].toInt() and 0xFF
                val g = smallBytes[i * 3 + 1].toInt() and 0xFF
                val r = smallBytes[i * 3 + 2].toInt() and 0xFF
                val lum = 0.299f * r + 0.587f * g + 0.114f * b
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                lumArr[i] = lum
                histRAll[r]++
                histGAll[g]++
                histBAll[b]++
                if (chroma < 30 && lum >= 120f) {
                    histRLow[r]++
                    histGLow[g]++
                    histBLow[b]++
                    lowCount++
                }
            }

            val useLow = lowCount >= (n * 0.12f).toInt()
            val wbR = max(80f, ImageOps.histogramPercentile(if (useLow) histRLow else histRAll, if (useLow) lowCount else n, if (useLow) 0.92f else 0.94f).toFloat())
            val wbG = max(80f, ImageOps.histogramPercentile(if (useLow) histGLow else histGAll, if (useLow) lowCount else n, if (useLow) 0.92f else 0.94f).toFloat())
            val wbB = max(80f, ImageOps.histogramPercentile(if (useLow) histBLow else histBAll, if (useLow) lowCount else n, if (useLow) 0.92f else 0.94f).toFloat())
            val wbLum = max(60f, 0.299f * wbR + 0.587f * wbG + 0.114f * wbB)

            val rLarge = max(16, (min(bw, bh) * 0.18f).toInt())
            val tmpLum = FloatArray(n)
            val dilLum = FloatArray(n)
            val deque = IntArray(max(bw, bh))
            for (y in 0 until bh) {
                val row = y * bw
                var head = 0
                var tail = 0
                val primeEnd = min(bw - 1, rLarge)
                for (i in 0..primeEnd) {
                    val v = lumArr[row + i]
                    while (tail > head && lumArr[row + deque[tail - 1]] <= v) tail--
                    deque[tail++] = i
                }
                for (x in 0 until bw) {
                    if (deque[head] < x - rLarge) head++
                    if (x > 0) {
                        val addIdx = x + rLarge
                        if (addIdx < bw) {
                            val v = lumArr[row + addIdx]
                            while (tail > head && lumArr[row + deque[tail - 1]] <= v) tail--
                            deque[tail++] = addIdx
                        }
                    }
                    tmpLum[row + x] = lumArr[row + deque[head]]
                }
            }
            for (x in 0 until bw) {
                var head = 0
                var tail = 0
                val primeEnd = min(bh - 1, rLarge)
                for (i in 0..primeEnd) {
                    val v = tmpLum[i * bw + x]
                    while (tail > head && tmpLum[deque[tail - 1] * bw + x] <= v) tail--
                    deque[tail++] = i
                }
                for (y in 0 until bh) {
                    if (deque[head] < y - rLarge) head++
                    if (y > 0) {
                        val addIdx = y + rLarge
                        if (addIdx < bh) {
                            val v = tmpLum[addIdx * bw + x]
                            while (tail > head && tmpLum[deque[tail - 1] * bw + x] <= v) tail--
                            deque[tail++] = addIdx
                        }
                    }
                    dilLum[y * bw + x] = tmpLum[deque[head] * bw + x]
                }
            }

            val bgBytes = ByteArray(n * 3)
            for (i in 0 until n) {
                val effLum = dilLum[i] * 0.55f + wbLum * 0.45f
                val shade = (effLum / wbLum).coerceIn(0.62f, 1.05f)
                val o = i * 3
                bgBytes[o] = (wbB * shade).roundToInt().coerceIn(40, 255).toByte()
                bgBytes[o + 1] = (wbG * shade).roundToInt().coerceIn(40, 255).toByte()
                bgBytes[o + 2] = (wbR * shade).roundToInt().coerceIn(40, 255).toByte()
            }

            bgSmall.create(bh, bw, CvType.CV_8UC3)
            bgSmall.put(0, 0, bgBytes)
            val blurK = max(5, rLarge or 1)
            Imgproc.GaussianBlur(bgSmall, bgBlur, Size(blurK.toDouble(), blurK.toDouble()), 0.0)
            Imgproc.resize(bgBlur, bgFull, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)

            // Hue-preserving flat-field division avoids R clipping before G/B on bright pastels
            val fullN = w * h * 3
            val srcArr = ByteArray(fullN)
            val bgArr = ByteArray(fullN)
            srcBgr.get(0, 0, srcArr)
            bgFull.get(0, 0, bgArr)
            var idx = 0
            while (idx < fullN) {
                val sb = (srcArr[idx].toInt() and 0xFF).toFloat()
                val sg = (srcArr[idx + 1].toInt() and 0xFF).toFloat()
                val sr = (srcArr[idx + 2].toInt() and 0xFF).toFloat()
                val bb = max(40f, (bgArr[idx].toInt() and 0xFF).toFloat())
                val bgg = max(40f, (bgArr[idx + 1].toInt() and 0xFF).toFloat())
                val br = max(40f, (bgArr[idx + 2].toInt() and 0xFF).toFloat())
                var nr = sr * 255f / br
                var ng = sg * 255f / bgg
                var nb = sb * 255f / bb
                val maxN = max(nr, max(ng, nb))
                if (maxN > 255f) {
                    val s = 255f / maxN
                    nr *= s
                    ng *= s
                    nb *= s
                }
                srcArr[idx] = (sb + (nb - sb) * effWhiten).roundToInt().coerceIn(0, 255).toByte()
                srcArr[idx + 1] = (sg + (ng - sg) * effWhiten).roundToInt().coerceIn(0, 255).toByte()
                srcArr[idx + 2] = (sr + (nr - sr) * effWhiten).roundToInt().coerceIn(0, 255).toByte()
                idx += 3
            }
            outMat.create(h, w, CvType.CV_8UC3)
            outMat.put(0, 0, srcArr)
            outMat.clone()
        } finally {
            small.release()
            bgSmall.release()
            bgBlur.release()
            bgFull.release()
            outMat.release()
        }
    }

    private fun applyFlatFieldWhiteningOpenCv(srcBgr: Mat, whiten: Float): Mat {
        val w = srcBgr.cols()
        val h = srcBgr.rows()
        val small = Mat()
        val bgSmall = Mat()
        val bgBlur = Mat()
        val bgFull = Mat()
        val divided = Mat()
        val blended = Mat()

        return try {
            val longest = max(w, h).toDouble()
            val scale = if (longest > 240.0) 240.0 / longest else 1.0
            val bw = max(8, (w * scale).roundToInt())
            val bh = max(8, (h * scale).roundToInt())

            Imgproc.resize(srcBgr, small, Size(bw.toDouble(), bh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)

            val smallBytes = ByteArray(bw * bh * 3)
            small.get(0, 0, smallBytes)

            val n = bw * bh
            val argb = IntArray(n)
            for (i in 0 until n) {
                val b = smallBytes[i * 3].toInt() and 0xFF
                val g = smallBytes[i * 3 + 1].toInt() and 0xFF
                val r = smallBytes[i * 3 + 2].toInt() and 0xFF
                argb[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }

            // Coupled morphological closing (dilate -> erode) removes text/ink without bleeding bright paper into shadows
            val rClose = max(4, (min(bw, bh) * 0.032f).toInt())
            val bgBytes = computeCoupledBackgroundBgr(argb, bw, bh, rClose)

            bgSmall.create(bh, bw, CvType.CV_8UC3)
            bgSmall.put(0, 0, bgBytes)

            val blurK = max(3, rClose or 1)
            Imgproc.GaussianBlur(bgSmall, bgBlur, Size(blurK.toDouble(), blurK.toDouble()), 0.0)
            Imgproc.resize(bgBlur, bgFull, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)

            Core.divide(srcBgr, bgFull, divided, 255.0)
            Core.addWeighted(srcBgr, (1f - whiten).toDouble(), divided, whiten.toDouble(), 0.0, blended)
            blended.clone()
        } finally {
            small.release()
            bgSmall.release()
            bgBlur.release()
            bgFull.release()
            divided.release()
            blended.release()
        }
    }

    private fun computeCoupledBackgroundBgr(argb: IntArray, w: Int, h: Int, radius: Int): ByteArray {
        val n = w * h
        val score = FloatArray(n)
        val histR = IntArray(256)
        val histG = IntArray(256)
        val histB = IntArray(256)

        for (i in 0 until n) {
            val c = argb[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val chroma = max(r, max(g, b)) - min(r, min(g, b))
            score[i] = lum - 0.35f * chroma
            histR[r]++
            histG[g]++
            histB[b]++
        }

        val floorR = max(40f, ImageOps.histogramPercentile(histR, n, 0.88f) * 0.52f).toInt()
        val floorG = max(40f, ImageOps.histogramPercentile(histG, n, 0.88f) * 0.52f).toInt()
        val floorB = max(40f, ImageOps.histogramPercentile(histB, n, 0.88f) * 0.52f).toInt()

        val tmpScore = FloatArray(n)
        val tmpArgb = IntArray(n)
        val dilArgb = IntArray(n)
        val erodeScore = FloatArray(n)
        val deque = IntArray(max(w, h))

        // Pass 1 (Coupled Dilation): pick whitest paper pixel to erase text, lines, and colored ink
        rankCoupledHorizontalArgb(score, argb, tmpScore, tmpArgb, w, h, radius, pickMax = true, deque = deque)
        rankCoupledVerticalArgb(tmpScore, tmpArgb, null, dilArgb, w, h, radius, pickMax = true, deque = deque)

        // Pass 2 (Coupled Erosion): restore localized shadow boundaries while preventing colored blocks from bleeding outward
        for (i in 0 until n) {
            val c = dilArgb[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val chroma = max(r, max(g, b)) - min(r, min(g, b))
            erodeScore[i] = lum + 1.2f * chroma
        }
        rankCoupledHorizontalArgb(erodeScore, dilArgb, tmpScore, tmpArgb, w, h, radius, pickMax = false, deque = deque)
        val closedArgb = IntArray(n)
        rankCoupledVerticalArgb(tmpScore, tmpArgb, null, closedArgb, w, h, radius, pickMax = false, deque = deque)

        val out = ByteArray(n * 3)
        for (i in 0 until n) {
            val c = closedArgb[i]
            val r = max(floorR, (c ushr 16) and 0xFF)
            val g = max(floorG, (c ushr 8) and 0xFF)
            val b = max(floorB, c and 0xFF)
            val o = i * 3
            out[o] = b.toByte()
            out[o + 1] = g.toByte()
            out[o + 2] = r.toByte()
        }
        return out
    }

    private fun rankCoupledHorizontalArgb(
        srcScore: FloatArray,
        srcArgb: IntArray,
        dstScore: FloatArray,
        dstArgb: IntArray,
        w: Int,
        h: Int,
        radius: Int,
        pickMax: Boolean,
        deque: IntArray
    ) {
        for (y in 0 until h) {
            val row = y * w
            var head = 0
            var tail = 0
            val primeEnd = min(w - 1, radius)
            for (i in 0..primeEnd) {
                val v = srcScore[row + i]
                while (tail > head && if (pickMax) srcScore[row + deque[tail - 1]] <= v else srcScore[row + deque[tail - 1]] >= v) tail--
                deque[tail++] = i
            }
            for (x in 0 until w) {
                if (deque[head] < x - radius) head++
                if (x > 0 && x + radius < w) {
                    val add = x + radius
                    val v = srcScore[row + add]
                    while (tail > head && if (pickMax) srcScore[row + deque[tail - 1]] <= v else srcScore[row + deque[tail - 1]] >= v) tail--
                    deque[tail++] = add
                }
                val best = row + deque[head]
                dstScore[row + x] = srcScore[best]
                dstArgb[row + x] = srcArgb[best]
            }
        }
    }

    private fun rankCoupledVerticalArgb(
        srcScore: FloatArray,
        srcArgb: IntArray,
        dstScore: FloatArray?,
        dstArgb: IntArray,
        w: Int,
        h: Int,
        radius: Int,
        pickMax: Boolean,
        deque: IntArray
    ) {
        for (x in 0 until w) {
            var head = 0
            var tail = 0
            val primeEnd = min(h - 1, radius)
            for (i in 0..primeEnd) {
                val v = srcScore[i * w + x]
                while (tail > head && if (pickMax) srcScore[deque[tail - 1] * w + x] <= v else srcScore[deque[tail - 1] * w + x] >= v) tail--
                deque[tail++] = i
            }
            for (y in 0 until h) {
                if (deque[head] < y - radius) head++
                if (y > 0 && y + radius < h) {
                    val add = y + radius
                    val v = srcScore[add * w + x]
                    while (tail > head && if (pickMax) srcScore[deque[tail - 1] * w + x] <= v else srcScore[deque[tail - 1] * w + x] >= v) tail--
                    deque[tail++] = add
                }
                val best = deque[head] * w + x
                val dst = y * w + x
                if (dstScore != null) dstScore[dst] = srcScore[best]
                dstArgb[dst] = srcArgb[best]
            }
        }
    }

    private fun applyInkOnlyClahe(
        srcBgr: Mat,
        clipLimit: Double,
        weight: Float,
        maxL: Int = 228,
        maxUpDelta: Int = 8
    ): Mat {
        val lab = Mat()
        val channels = ArrayList<Mat>(3)
        val lClahe = Mat()
        val outBgr = Mat()

        return try {
            Imgproc.cvtColor(srcBgr, lab, Imgproc.COLOR_BGR2Lab)
            Core.split(lab, channels)
            val lOrig = channels[0]

            val clahe = Imgproc.createCLAHE(clipLimit, Size(8.0, 8.0))
            clahe.apply(lOrig, lClahe)

            val n = lOrig.rows() * lOrig.cols()
            val origArr = ByteArray(n)
            val claheArr = ByteArray(n)
            lOrig.get(0, 0, origArr)
            lClahe.get(0, 0, claheArr)

            // Apply CLAHE into ink/midtones only (L < maxL) and cap upward shift so highlights never wash out
            for (i in 0 until n) {
                val lo = origArr[i].toInt() and 0xFF
                if (lo >= maxL) continue
                val lc = claheArr[i].toInt() and 0xFF
                val ramp = ((maxL - lo) / 48f).coerceIn(0f, 1f)
                val wEff = weight * ramp
                val delta = (lc - lo).coerceAtMost(maxUpDelta)
                val merged = (lo + delta * wEff).roundToInt().coerceIn(0, 255)
                origArr[i] = merged.toByte()
            }
            lOrig.put(0, 0, origArr)
            Core.merge(channels, lab)
            Imgproc.cvtColor(lab, outBgr, Imgproc.COLOR_Lab2BGR)
            outBgr.clone()
        } finally {
            channels.forEach { it.release() }
            lClahe.release()
            lab.release()
            outBgr.release()
        }
    }

    private fun applyCamScanProToneCurveInPlace(bgr: ByteArray, params: EnhanceParams) {
        val whiten = params.paperWhiten.coerceIn(0f, 1f)
        val brightnessShift = params.brightness.coerceIn(-0.5f, 0.5f) * 48f
        val contrastFactor = (1f + params.contrast.coerceIn(-0.5f, 0.5f) * 1.10f).coerceIn(0.55f, 1.75f)
        val inkDetail = params.inkDetail.coerceIn(0f, 1f)
        val satScale = params.colorVibrance.coerceIn(0f, 1f) * 2.0f
        val pivot = 132f

        var i = 0
        while (i < bgr.size) {
            var b = (bgr[i].toInt() and 0xFF).toFloat()
            var g = (bgr[i + 1].toInt() and 0xFF).toFloat()
            var r = (bgr[i + 2].toInt() and 0xFF).toFloat()

            r = (((r + brightnessShift) - pivot) * contrastFactor + pivot).coerceAtLeast(0f)
            g = (((g + brightnessShift) - pivot) * contrastFactor + pivot).coerceAtLeast(0f)
            b = (((b + brightnessShift) - pivot) * contrastFactor + pivot).coerceAtLeast(0f)
            val maxC = max(r, max(g, b))
            if (maxC > 255f) {
                val s = 255f / maxC
                r *= s
                g *= s
                b *= s
            }

            if (inkDetail > 0.01f) {
                val lumN = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                if (lumN < 0.58f) {
                    val effGamma = 1f + inkDetail * 0.42f
                    val darkened = lumN.pow(effGamma)
                    val ratio = if (lumN > 0.001f) darkened / lumN else 0f
                    val blend = ((0.58f - lumN) / 0.18f).coerceIn(0f, 1f)
                    val adj = 1f + (ratio - 1f) * blend
                    r = (r * adj).coerceIn(0f, 255f)
                    g = (g * adj).coerceIn(0f, 255f)
                    b = (b * adj).coerceIn(0f, 255f)
                }
            }

            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            val chroma = max(r, max(g, b)) - min(r, min(g, b))
            if (chroma > 8f && abs(satScale - 1f) > 0.01f) {
                val ramp = ((chroma - 8f) / 14f).coerceIn(0f, 1f)
                val effScale = 1f + (satScale - 1f) * ramp
                r = (lum + (r - lum) * effScale).coerceAtLeast(0f)
                g = (lum + (g - lum) * effScale).coerceAtLeast(0f)
                b = (lum + (b - lum) * effScale).coerceAtLeast(0f)
                val maxV = max(r, max(g, b))
                if (maxV > 255f) {
                    val s = 255f / maxV
                    r *= s
                    g *= s
                    b *= s
                }
            }

            // Gentle neutral-only paper-floor polish cleans white coloring margins without touching pastels
            val finalLum = 0.299f * r + 0.587f * g + 0.114f * b
            val finalChroma = max(r, max(g, b)) - min(r, min(g, b))
            if (whiten > 0.40f && finalLum > 244f && finalChroma < 8f) {
                val t = ((finalLum - 244f) / 6f).coerceIn(0f, 1f)
                r += (255f - r) * t
                g += (255f - g) * t
                b += (255f - b) * t
            }

            bgr[i] = b.roundToInt().coerceIn(0, 255).toByte()
            bgr[i + 1] = g.roundToInt().coerceIn(0, 255).toByte()
            bgr[i + 2] = r.roundToInt().coerceIn(0, 255).toByte()
            i += 3
        }
    }

    private fun applyChromaAwareToneCurveInPlace(bgr: ByteArray, params: EnhanceParams) {
        val whiten = params.paperWhiten.coerceIn(0f, 1f)
        val brightness = params.brightness.coerceIn(-0.5f, 0.5f)
        val contrast = params.contrast.coerceIn(-0.5f, 0.5f)
        val inkDetail = params.inkDetail.coerceIn(0f, 1f)
        val vibrance = params.colorVibrance.coerceIn(0f, 1f)

        val whiteClip = (255f - whiten * 11f - brightness.coerceAtLeast(0f) * 16f).coerceIn(228f, 255f)
        val blackClip = (inkDetail * 16f + contrast.coerceAtLeast(0f) * 18f).coerceIn(0f, 46f)
        val levelsScale = 255f / max(1f, whiteClip - blackClip)

        val brightnessShift = brightness * 52f
        val isDocMode = params.preset == FilterPreset.AI_CLARITY ||
            params.preset == FilterPreset.MAGIC_COLOR ||
            params.preset == FilterPreset.SHARPEN ||
            params.preset == FilterPreset.WHITE_PAPER ||
            params.preset == FilterPreset.NO_SHADOW ||
            params.preset == FilterPreset.BW_DOCUMENT ||
            params.preset == FilterPreset.BW_CRISP ||
            params.preset == FilterPreset.GRAYSCALE ||
            params.preset == FilterPreset.ECO_PRINT
        val satScale = vibrance * 2.0f
        val bwCenter = 202f - brightness * 65f
        val bwHalfWidth = 24f

        var i = 0
        while (i < bgr.size) {
            var b = (bgr[i].toInt() and 0xFF).toFloat()
            var g = (bgr[i + 1].toInt() and 0xFF).toFloat()
            var r = (bgr[i + 2].toInt() and 0xFF).toFloat()

            if (whiten > 0.001f || blackClip > 0.5f) {
                r = ((r - blackClip) * levelsScale).coerceIn(0f, 255f)
                g = ((g - blackClip) * levelsScale).coerceIn(0f, 255f)
                b = ((b - blackClip) * levelsScale).coerceIn(0f, 255f)
            }

            val chroma0 = max(r, max(g, b)) - min(r, min(g, b))
            val neutralW = if (isDocMode) {
                1f - ((chroma0 - 42f) / 52f).coerceIn(0f, 1f)
            } else 0f
            val pivot = when {
                isDocMode -> 148f + (236f - 148f) * neutralW
                params.preset == FilterPreset.LIGHTEN -> 185f
                else -> 128f
            }
            val contrastFactor = if (isDocMode) {
                (1f + contrast * (1.2f + 1.0f * neutralW)).coerceIn(0.45f, 2.35f)
            } else {
                (1f + contrast * 1.35f).coerceIn(0.45f, 2.0f)
            }

            r = (((r + brightnessShift) - pivot) * contrastFactor + pivot).coerceIn(0f, 255f)
            g = (((g + brightnessShift) - pivot) * contrastFactor + pivot).coerceIn(0f, 255f)
            b = (((b + brightnessShift) - pivot) * contrastFactor + pivot).coerceIn(0f, 255f)

            if (inkDetail > 0.01f) {
                val lumN = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                if (lumN < 0.945f) {
                    val effGamma = 1f + inkDetail * (0.15f + 1.65f * neutralW)
                    val darkened = lumN.pow(effGamma)
                    val ratio = if (lumN > 0.001f) darkened / lumN else 0f
                    val blend = ((0.945f - lumN) / 0.13f).coerceIn(0f, 1f)
                    val adj = 1f + (ratio - 1f) * blend
                    r = (r * adj).coerceIn(0f, 255f)
                    g = (g * adj).coerceIn(0f, 255f)
                    b = (b * adj).coerceIn(0f, 255f)
                }
            }

            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            when (params.preset) {
                FilterPreset.BW_DOCUMENT -> {
                    val t = ((lum - (bwCenter - bwHalfWidth)) / (2f * bwHalfWidth)).coerceIn(0f, 1f)
                    val smooth = t * t * (3f - 2f * t)
                    val v = (smooth * 255f).roundToInt().coerceIn(0, 255).toByte()
                    bgr[i] = v
                    bgr[i + 1] = v
                    bgr[i + 2] = v
                }
                FilterPreset.BW_CRISP -> {
                    val crispCenter = 208f - brightness * 65f
                    val crispHalf = 14f
                    val t = ((lum - (crispCenter - crispHalf)) / (2f * crispHalf)).coerceIn(0f, 1f)
                    val smooth = t * t * (3f - 2f * t)
                    val v = (smooth * 255f).roundToInt().coerceIn(0, 255).toByte()
                    bgr[i] = v
                    bgr[i + 1] = v
                    bgr[i + 2] = v
                }
                FilterPreset.GRAYSCALE -> {
                    val v = (if (lum > 243f) 255 else lum.roundToInt().coerceIn(0, 255)).toByte()
                    bgr[i] = v
                    bgr[i + 1] = v
                    bgr[i + 2] = v
                }
                FilterPreset.ECO_PRINT -> {
                    val v = (if (lum > 240f) 255 else (lum * 0.78f + 52f).roundToInt().coerceIn(48, 255)).toByte()
                    bgr[i] = v
                    bgr[i + 1] = v
                    bgr[i + 2] = v
                }
                else -> {
                    val chroma = max(r, max(g, b)) - min(r, min(g, b))
                    if (chroma > 10f && abs(satScale - 1f) > 0.01f) {
                        val ramp = ((chroma - 10f) / 16f).coerceIn(0f, 1f)
                        val effScale = 1f + (satScale - 1f) * ramp
                        r = (lum + (r - lum) * effScale).coerceIn(0f, 255f)
                        g = (lum + (g - lum) * effScale).coerceIn(0f, 255f)
                        b = (lum + (b - lum) * effScale).coerceIn(0f, 255f)
                    }
                    val finalLum = 0.299f * r + 0.587f * g + 0.114f * b
                    val finalChroma = max(r, max(g, b)) - min(r, min(g, b))
                    if (whiten > 0.30f && finalLum > 238f && finalChroma < 18f) {
                        if (finalLum >= 244f) {
                            bgr[i] = 255.toByte()
                            bgr[i + 1] = 255.toByte()
                            bgr[i + 2] = 255.toByte()
                        } else {
                            val t = (finalLum - 238f) / 6f
                            bgr[i] = (b + (255f - b) * t).roundToInt().coerceIn(0, 255).toByte()
                            bgr[i + 1] = (g + (255f - g) * t).roundToInt().coerceIn(0, 255).toByte()
                            bgr[i + 2] = (r + (255f - r) * t).roundToInt().coerceIn(0, 255).toByte()
                        }
                    } else {
                        bgr[i] = b.roundToInt().coerceIn(0, 255).toByte()
                        bgr[i + 1] = g.roundToInt().coerceIn(0, 255).toByte()
                        bgr[i + 2] = r.roundToInt().coerceIn(0, 255).toByte()
                    }
                }
            }
            i += 3
        }
    }

    private fun collapseToFourCorners(hull: List<PointF2D>, w: Float, h: Float): List<PointF2D>? {
        val poly = hull.toMutableList()
        val minX = -0.18f * w
        val maxX = 1.18f * w
        val minY = -0.18f * h
        val maxY = 1.18f * h

        while (poly.size > 4) {
            val m = poly.size
            var bestIdx = -1
            var bestAddedArea = Double.MAX_VALUE
            var bestIntersection: PointF2D? = null

            for (i in 0 until m) {
                val pPrev = poly[(i - 1 + m) % m]
                val v0 = poly[i]
                val v1 = poly[(i + 1) % m]
                val pNext = poly[(i + 2) % m]

                val d1x = (v0.x - pPrev.x).toDouble()
                val d1y = (v0.y - pPrev.y).toDouble()
                val d2x = (v1.x - pNext.x).toDouble()
                val d2y = (v1.y - pNext.y).toDouble()
                val denom = d1x * d2y - d1y * d2x
                if (abs(denom) < 1e-6) continue

                val dx = (pNext.x - pPrev.x).toDouble()
                val dy = (pNext.y - pPrev.y).toDouble()
                val t1 = (dx * d2y - dy * d2x) / denom
                val t2 = (dx * d1y - dy * d1x) / denom
                if (t1 < 1.0 || t2 < 1.0) continue

                val px = (pPrev.x + t1 * d1x).toFloat()
                val py = (pPrev.y + t1 * d1y).toFloat()
                if (px < minX || px > maxX || py < minY || py > maxY) continue

                val added = abs(crossF(v0, PointF2D(px, py), v1).toDouble()) * 0.5
                if (added < bestAddedArea) {
                    bestAddedArea = added
                    bestIdx = i
                    bestIntersection = PointF2D(px, py)
                }
            }

            if (bestIdx != -1 && bestIntersection != null) {
                val iNext = (bestIdx + 1) % poly.size
                if (iNext == 0) {
                    poly[bestIdx] = bestIntersection
                    poly.removeAt(0)
                } else {
                    poly[bestIdx] = bestIntersection
                    poly.removeAt(iNext)
                }
            } else {
                var dropIdx = 0
                var minTri = Double.MAX_VALUE
                for (i in 0 until m) {
                    val area = abs(crossF(poly[(i - 1 + m) % m], poly[i], poly[(i + 1) % m]).toDouble()) * 0.5
                    if (area < minTri) {
                        minTri = area
                        dropIdx = i
                    }
                }
                poly.removeAt(dropIdx)
            }
        }
        return if (poly.size == 4) poly else null
    }

    private fun applyInwardTrim(pts: List<PointF2D>, w: Float, h: Float): List<PointF2D> {
        val cx = pts.map { it.x }.average().toFloat()
        val cy = pts.map { it.y }.average().toFloat()
        val trimX = w * 0.005f
        val trimY = h * 0.005f
        return pts.map { p ->
            val nx = p.x / (w - 1f)
            val ny = p.y / (h - 1f)
            val tx = if (nx > 0.02f && nx < 0.98f) if (p.x < cx) p.x + trimX else p.x - trimX else p.x
            val ty = if (ny > 0.02f && ny < 0.98f) if (p.y < cy) p.y + trimY else p.y - trimY else p.y
            PointF2D(tx.coerceIn(0f, w - 1f), ty.coerceIn(0f, h - 1f))
        }
    }

    private fun computeQuadIoU(quad: List<PointF2D>, compBytes: ByteArray, w: Int, h: Int): Float {
        val q = ensureCcw(quad)
        var inter = 0
        var union = 0
        for (y in 0 until h) {
            val yf = y.toFloat()
            val row = y * w
            for (x in 0 until w) {
                val xf = x.toFloat()
                val inside = crossCoords(q[0], q[1], xf, yf) >= 0f &&
                    crossCoords(q[1], q[2], xf, yf) >= 0f &&
                    crossCoords(q[2], q[3], xf, yf) >= 0f &&
                    crossCoords(q[3], q[0], xf, yf) >= 0f
                val c = compBytes[row + x] != 0.toByte()
                if (inside && c) inter++
                if (inside || c) union++
            }
        }
        return if (union > 0) inter.toFloat() / union.toFloat() else 0f
    }

    private fun computeEdgeSupport(quad: List<PointF2D>, gradMag: FloatArray, w: Int, h: Int): Float {
        var sum = 0f
        var count = 0
        for (i in 0 until 4) {
            val a = quad[i]
            val b = quad[(i + 1) % 4]
            val naX = a.x / (w - 1f)
            val naY = a.y / (h - 1f)
            val nbX = b.x / (w - 1f)
            val nbY = b.y / (h - 1f)
            if ((naX < 0.025f && nbX < 0.025f) || (naX > 0.975f && nbX > 0.975f) ||
                (naY < 0.025f && nbY < 0.025f) || (naY > 0.975f && nbY > 0.975f)
            ) continue
            val steps = max(12, hypot(b.x - a.x, b.y - a.y).roundToInt() / 3)
            for (s in 1 until steps) {
                val t = s.toFloat() / steps.toFloat()
                val sx = (a.x + (b.x - a.x) * t).roundToInt().coerceIn(1, w - 2)
                val sy = (a.y + (b.y - a.y) * t).roundToInt().coerceIn(1, h - 2)
                var localMax = 0f
                for (dy in -2..2) {
                    val row = (sy + dy).coerceIn(0, h - 1) * w
                    for (dx in -2..2) {
                        val g = gradMag[row + (sx + dx).coerceIn(0, w - 1)]
                        if (g > localMax) localMax = g
                    }
                }
                sum += (localMax / 80f).coerceIn(0f, 1f)
                count++
            }
        }
        return if (count > 0) sum / count else 0.5f
    }

    private fun orderCorners(pts: List<PointF2D>): List<PointF2D> {
        val sortedBySum = pts.sortedBy { it.x + it.y }
        val tl = sortedBySum.first()
        val br = sortedBySum.last()
        val rem = sortedBySum.subList(1, 3)
        val tr = if (rem[0].x - rem[0].y >= rem[1].x - rem[1].y) rem[0] else rem[1]
        val bl = if (tr === rem[0]) rem[1] else rem[0]
        return listOf(tl, tr, br, bl)
    }

    private fun ensureCcw(pts: List<PointF2D>): List<PointF2D> {
        var signedArea = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            signedArea += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return if (signedArea < 0.0) pts.reversed() else pts
    }

    private fun crossF(o: PointF2D, a: PointF2D, b: PointF2D): Float {
        return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
    }

    private fun crossCoords(a: PointF2D, b: PointF2D, px: Float, py: Float): Float {
        return (b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x)
    }

    private fun polygonArea(pts: List<PointF2D>): Float {
        var sum = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return abs(sum * 0.5).toFloat()
    }

    private fun isValidConvexQuad(
        pts: List<PointF2D>,
        minAngle: Double = 48.0,
        maxAngle: Double = 135.0
    ): Boolean {
        if (pts.size != 4) return false
        var sign = 0
        for (i in 0 until 4) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            val p2 = pts[(i + 2) % 4]
            val c = crossF(p0, p1, p2)
            if (abs(c) < 1f) return false
            val curSign = if (c > 0f) 1 else -1
            if (sign == 0) sign = curSign
            else if (sign != curSign) return false

            val v1x = (p0.x - p1.x).toDouble()
            val v1y = (p0.y - p1.y).toDouble()
            val v2x = (p2.x - p1.x).toDouble()
            val v2y = (p2.y - p1.y).toDouble()
            val len1 = sqrt(v1x * v1x + v1y * v1y)
            val len2 = sqrt(v2x * v2x + v2y * v2y)
            if (len1 < 10.0 || len2 < 10.0) return false
            val cosA = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1.0, 1.0)
            val deg = Math.toDegrees(acos(cosA))
            if (deg < minAngle || deg > maxAngle) return false
        }
        return true
    }
}
