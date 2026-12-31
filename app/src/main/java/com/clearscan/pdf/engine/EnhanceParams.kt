package com.clearscan.pdf.engine

enum class FilterPreset(val label: String) {
    ORIGINAL("Asli"),
    MAGIC_COLOR("Magic Color"),
    WHITE_PAPER("Putih Kertas"),
    LIGHTEN("Cerahkan"),
    BW_DOCUMENT("Hitam Putih"),
    GRAYSCALE("Abu-abu")
}

data class EnhanceParams(
    val preset: FilterPreset = FilterPreset.MAGIC_COLOR,
    val paperWhiten: Float = 0.92f,
    val brightness: Float = 0.00f,
    val contrast: Float = 0.28f,
    val inkDetail: Float = 0.50f,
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
    FilterPreset.MAGIC_COLOR -> EnhanceParams(
        preset = this,
        paperWhiten = 0.92f,
        brightness = 0.00f,
        contrast = 0.28f,
        inkDetail = 0.50f,
        colorVibrance = 0.60f
    )
    FilterPreset.WHITE_PAPER -> EnhanceParams(
        preset = this,
        paperWhiten = 0.95f,
        brightness = 0.04f,
        contrast = 0.30f,
        inkDetail = 0.58f,
        colorVibrance = 0.45f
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
    FilterPreset.GRAYSCALE -> EnhanceParams(
        preset = this,
        paperWhiten = 0.82f,
        brightness = 0.00f,
        contrast = 0.22f,
        inkDetail = 0.45f,
        colorVibrance = 0.00f
    )
}
