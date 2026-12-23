package com.syes.mgalery.feature.details

import com.syes.mgalery.domain.model.GeoPoint
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.roundToInt

private const val BITS_PER_KILOBIT = 1_000L
private const val BITS_PER_MEGABIT = 1_000_000L

/** Pure EXIF and video formatting (Android formats size and date in the sheet itself). */
class DetailsFormatter(private val locale: Locale) {

    private val decimalFormat = DecimalFormat("0.#", DecimalFormatSymbols.getInstance(locale))
    private val twoDecimals = DecimalFormat("0.##", DecimalFormatSymbols.getInstance(locale))

    fun aperture(fNumber: Double): String = "f/${decimal(fNumber)}"

    // Cameras show fractions for fast shutter speeds and decimals from 0.3 s up.
    fun exposure(seconds: Double): String =
        if (seconds >= 0.3) "${decimal(seconds)} s" else "1/${(1.0 / seconds).roundToInt()} s"

    fun focalLength(millimeters: Double): String = "${decimal(millimeters)} mm"

    fun frameRate(fps: Double): String = "${twoDecimals.format(fps)} fps"

    fun bitrate(bitsPerSecond: Long): String = when {
        bitsPerSecond >= BITS_PER_MEGABIT -> "${scaled(bitsPerSecond, BITS_PER_MEGABIT)} Mbps"
        bitsPerSecond >= BITS_PER_KILOBIT -> "${scaled(bitsPerSecond, BITS_PER_KILOBIT)} kbps"
        else -> "$bitsPerSecond bps"
    }

    fun resolution(width: Int, height: Int): String =
        "$width × $height (${decimal(width * height / 1_000_000.0)} MP)"

    fun camera(make: String?, model: String?): String? = when {
        make == null -> model
        model == null -> make
        model.startsWith(make, ignoreCase = true) -> model
        else -> "$make $model"
    }

    fun coordinates(point: GeoPoint): String =
        String.format(Locale.ROOT, "%.5f, %.5f", point.latitude, point.longitude)

    private fun scaled(value: Long, unit: Long): String = decimal(value / unit.toDouble())

    private fun decimal(value: Double): String = decimalFormat.format(value)
}
