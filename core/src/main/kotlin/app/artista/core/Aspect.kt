package app.artista.core

import kotlinx.serialization.Serializable

@Serializable
enum class Aspect(val label: String, val ratioW: Int, val ratioH: Int) {
    SQUARE("Cuadrado 1:1", 1, 1),
    PORTRAIT("Vertical 3:4", 3, 4),
    LANDSCAPE("Horizontal 4:3", 4, 3),
    TALL("Vertical 9:16", 9, 16),
    WIDE("Panorámico 16:9", 16, 9);

    /** Width/height for a model whose native long side is [base], rounded to multiples of 64. */
    fun size(base: Int): Pair<Int, Int> {
        fun r64(v: Double) = (Math.round(v / 64.0) * 64).toInt().coerceAtLeast(256)
        // Keep the pixel count close to base*base so quality and memory stay predictable.
        val area = base.toDouble() * base
        val w = Math.sqrt(area * ratioW / ratioH)
        val h = area / w
        return r64(w) to r64(h)
    }

    companion object {
        fun fromString(s: String?): Aspect? = when (s?.trim()?.lowercase()) {
            null, "" -> null
            "square", "1:1", "cuadrado" -> SQUARE
            "portrait", "vertical", "3:4", "2:3" -> PORTRAIT
            "landscape", "horizontal", "4:3", "3:2" -> LANDSCAPE
            "tall", "9:16" -> TALL
            "wide", "panoramic", "16:9" -> WIDE
            else -> entries.firstOrNull { it.name.equals(s.trim(), ignoreCase = true) }
        }
    }
}
