package de.laufklar.app

import java.util.Locale
import kotlin.math.roundToInt

internal object BeltSpeed {
    fun target(pace: Double?): Int? = pace?.takeIf { it.isFinite() && it > 0 }
        ?.let { 36000 / it }?.takeIf { it in 0.5..250.0 }?.roundToInt()

    fun roundedPace(pace: Double?): Double? = target(pace)?.let { 36000.0 / it }
    fun display(tenths: Int) = "%.1f".format(Locale.GERMANY, tenths / 10.0)
    fun speak(tenths: Int) = "${display(tenths)} Kilometer pro Stunde"
    fun text(pace: Double?) = target(pace)?.let { "${display(it)} km/h" }
}
