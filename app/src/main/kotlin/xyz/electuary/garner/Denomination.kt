package xyz.electuary.garner

import java.math.BigDecimal
import java.math.BigInteger
import java.text.NumberFormat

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
enum class Denomination(val label: String) {
    XSL("XSL"),
    GRAINS("grains");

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
        GRAINS -> text.trim().filterNot { it in SEPARATORS }
            .takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
            ?.toULongOrNull()?.takeIf { it > 0uL && it <= Long.MAX_VALUE.toULong() }
    }

    private companion object {
        /** Ways people group thousands. A full stop isn't one, since it means a fraction to most. */
        const val SEPARATORS = ", _'  "
    }
}
