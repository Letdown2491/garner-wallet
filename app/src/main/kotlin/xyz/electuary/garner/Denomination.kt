package xyz.electuary.garner

import java.math.BigDecimal
import java.math.BigInteger
import java.text.DecimalFormatSymbols
import java.text.NumberFormat

/** Scruple's nodes won't relay a payment smaller than this (DUST_FLOOR in Scruple's params.rs). */
const val SMALLEST_PAYMENT = 5_000uL

/** Grains as XSL, such as "1.5". */
fun xsl(grains: ULong): String {
    val plain = BigDecimal(grains.toString()).movePointLeft(8).stripTrailingZeros().toPlainString()
    return if (plain == "0E-8") "0" else plain
}

/** XSL as grains, or null if it isn't an amount. */
fun grains(xsl: String): ULong? =
    runCatching { BigDecimal(xsl.trim().replace(',', '.')).movePointRight(8).longValueExact() }
        .getOrNull()?.takeIf { it > 0 }?.toULong()

/** What amounts are shown and typed in. One XSL is 100,000,000 grains, and the wallet counts in grains. */
enum class Denomination(val label: String, val mask: String) {
    XSL("XSL", "**.****"),
    GRAINS("grains", "***,***");

    val other: Denomination
        get() = if (this == XSL) GRAINS else XSL

    /** For showing, such as "1.5" XSL or "150,000,000" grains. */
    fun format(grains: ULong): String = when (this) {
        XSL -> xsl(grains)
        GRAINS -> NumberFormat.getIntegerInstance().format(BigInteger(grains.toString()))
    }

    /** For an amount field, which takes no separators. */
    fun forInput(grains: ULong): String = if (this == XSL) xsl(grains) else grains.toString()

    /** Typed text as grains, or null if it isn't an amount. Grains are whole, so "1.5" isn't one. */
    fun parse(text: String): ULong? = when (this) {
        XSL -> grains(text)
        GRAINS -> wholeGrains(text.trim())?.toULongOrNull()?.takeIf { it > 0uL && it <= Long.MAX_VALUE.toULong() }
    }

    private companion object {
        /** Ways people group thousands. A full stop only counts where the phone's language groups with one. */
        const val SEPARATORS = ", _'\u00A0\u202F"

        /**
         * The digits of [text], which may group thousands as this phone shows them. Groups must be
         * whole, so "1,5" and "1.5" aren't misread as fifteen grains.
         */
        fun wholeGrains(text: String): String? {
            if (text.isNotEmpty() && text.all { it in '0'..'9' }) return text
            val sep = text.firstOrNull { it !in '0'..'9' } ?: return null
            if (sep !in SEPARATORS && sep != DecimalFormatSymbols.getInstance().groupingSeparator) return null
            val groups = Regex("""\d{1,3}(${Regex.escape(sep.toString())}\d{3})+""")
            return if (groups.matches(text)) text.filter { it in '0'..'9' } else null
        }
    }
}
