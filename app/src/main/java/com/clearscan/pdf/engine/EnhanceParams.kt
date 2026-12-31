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
    val paperWhiten: Float = 0.85f,
    val brightness: Float = 0.08f,
    val contrast: Float = 0.28f,
    val inkDetail: Float = 0.45f,
    val colorVibrance: Float = 0.65f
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
        paperWhiten = 0.85f,
        brightness = 0.08f,
        contrast = 0.28f,
        inkDetail = 0.45f,
        colorVibrance = 0.65f
    )
    FilterPreset.WHITE_PAPER -> EnhanceParams(
        preset = this,
        paperWhiten = 1.00f,
        brightness = 0.14f,
        contrast = 0.35f,
        inkDetail = 0.55f,
        colorVibrance = 0.45f
    )
    FilterPreset.LIGHTEN -> EnhanceParams(
        preset = this,
        paperWhiten = 0.60f,
        brightness = 0.16f,
        contrast = 0.12f,
        inkDetail = 0.20f,
        colorVibrance = 0.50f
    )
    FilterPreset.BW_DOCUMENT -> EnhanceParams(
        preset = this,
        paperWhiten = 0.95f,
        brightness = 0.10f,
        contrast = 0.50f,
        inkDetail = 0.70f,
        colorVibrance = 0.00f
    )
    FilterPreset.GRAYSCALE -> EnhanceParams(
        preset = this,
        paperWhiten = 0.85f,
        brightness = 0.08f,
        contrast = 0.25f,
        inkDetail = 0.40f,
        colorVibrance = 0.00f
    )
}
