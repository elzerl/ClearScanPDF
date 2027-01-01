package com.clearscan.pdf.engine

enum class FilterPreset(val label: String) {
    ORIGINAL("Asli"),
    CAMSCAN_PRO("CamScan Pro"),
    AI_CLARITY("AI HD"),
    MAGIC_COLOR("Magic Color"),
    SHARPEN("Mempertajam"),
    WHITE_PAPER("Putih Kertas"),
    NO_SHADOW("Hapus Bayangan"),
    LIGHTEN("Cerahkan"),
    BW_DOCUMENT("Hitam Putih"),
    BW_CRISP("B&W Tajam"),
    GRAYSCALE("Abu-abu"),
    ECO_PRINT("Hemat Tinta")
}

enum class EngineMode(val label: String) {
    OPENCV_AI_HD("OpenCV HD + AI"),
    CLEARSCAN_CLASSIC("ClearScan Klasik")
}

enum class DocumentAspect(val label: String, val portraitRatio: Float) {
    AUTO_DOCUMENT("Dokumen A4", 1.414f),
    A4("A4 (1:1,41)", 1.414f),
    FOLIO("Folio (1:1,53)", 1.533f),
    ORIGINAL("Asli", 0f)
}

data class EnhanceParams(
    val preset: FilterPreset = FilterPreset.MAGIC_COLOR,
    val paperWhiten: Float = 0.96f,
    val brightness: Float = 0.00f,
    val contrast: Float = 0.34f,
    val inkDetail: Float = 0.65f,
    val colorVibrance: Float = 0.60f
)

fun FilterPreset.defaultParams(): EnhanceParams = when (this) {
    FilterPreset.ORIGINAL -> EnhanceParams(
        preset = this,
        paperWhiten = 0f,
        brightness = 0f,
        contrast = 0f,
        inkDetail = 0f,
        colorVibrance = 0.50f
    )
    FilterPreset.CAMSCAN_PRO -> EnhanceParams(
        preset = this,
        paperWhiten = 0.82f,
        brightness = 0.04f,
        contrast = 0.20f,
        inkDetail = 0.56f,
        colorVibrance = 0.68f
    )
    FilterPreset.AI_CLARITY -> EnhanceParams(
        preset = this,
        paperWhiten = 0.96f,
        brightness = 0.00f,
        contrast = 0.34f,
        inkDetail = 0.68f,
        colorVibrance = 0.58f
    )
    FilterPreset.MAGIC_COLOR -> EnhanceParams(
        preset = this,
        paperWhiten = 0.96f,
        brightness = 0.00f,
        contrast = 0.34f,
        inkDetail = 0.65f,
        colorVibrance = 0.60f
    )
    FilterPreset.SHARPEN -> EnhanceParams(
        preset = this,
        paperWhiten = 0.97f,
        brightness = 0.00f,
        contrast = 0.38f,
        inkDetail = 0.78f,
        colorVibrance = 0.55f
    )
    FilterPreset.WHITE_PAPER -> EnhanceParams(
        preset = this,
        paperWhiten = 0.98f,
        brightness = 0.02f,
        contrast = 0.36f,
        inkDetail = 0.68f,
        colorVibrance = 0.45f
    )
    FilterPreset.NO_SHADOW -> EnhanceParams(
        preset = this,
        paperWhiten = 0.99f,
        brightness = 0.03f,
        contrast = 0.22f,
        inkDetail = 0.45f,
        colorVibrance = 0.58f
    )
    FilterPreset.LIGHTEN -> EnhanceParams(
        preset = this,
        paperWhiten = 0.55f,
        brightness = 0.08f,
        contrast = 0.10f,
        inkDetail = 0.25f,
        colorVibrance = 0.50f
    )
    FilterPreset.BW_DOCUMENT -> EnhanceParams(
        preset = this,
        paperWhiten = 0.92f,
        brightness = 0.00f,
        contrast = 0.42f,
        inkDetail = 0.65f,
        colorVibrance = 0.00f
    )
    FilterPreset.BW_CRISP -> EnhanceParams(
        preset = this,
        paperWhiten = 0.98f,
        brightness = 0.00f,
        contrast = 0.48f,
        inkDetail = 0.80f,
        colorVibrance = 0.00f
    )
    FilterPreset.GRAYSCALE -> EnhanceParams(
        preset = this,
        paperWhiten = 0.82f,
        brightness = 0.00f,
        contrast = 0.22f,
        inkDetail = 0.45f,
        colorVibrance = 0.00f
    )
    FilterPreset.ECO_PRINT -> EnhanceParams(
        preset = this,
        paperWhiten = 0.96f,
        brightness = 0.08f,
        contrast = 0.16f,
        inkDetail = 0.35f,
        colorVibrance = 0.00f
    )
}
