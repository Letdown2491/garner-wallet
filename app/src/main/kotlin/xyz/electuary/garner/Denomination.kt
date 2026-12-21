package xyz.electuary.garner

import java.math.BigDecimal
import java.math.BigInteger
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import xyz.electuary.smallestPayment

/** Scruple's nodes won't relay a payment smaller than this. Electuary keeps it in step with Scruple. */
val SMALLEST_PAYMENT: ULong by lazy { smallestPayment() }

/**
 * The most grains Garner can pay. Typed amounts are read as signed 64-bit numbers, so this is far
 * beyond any real balance, but below the most a payment link may ask for.
 */
val MOST_GRAINS = Long.MAX_VALUE.toULong()

/** What amounts are shown and typed in. One XSL is 100,000,000 grains, and the wallet counts in grains. */
enum class Denomination(val label: String, val mask: String) {
    XSL("XSL", "**.****"),
    GRAINS("grains", "***,***");

    val other: Denomination
        get() = if (this == XSL) GRAINS else XSL

    /** For showing, such as "1.5" XSL or "150,000,000" grains, grouped as the phone's language does. */
    fun format(grains: ULong): String = when (this) {
        XSL -> if (grains == 0uL) "0" else BigDecimal(grains.toString()).movePointLeft(8).stripTrailingZeros().toPlainString()
        GRAINS -> NumberFormat.getIntegerInstance().format(BigInteger(grains.toString()))
    }

    /** For an amount field, which takes no separators. */
    fun forInput(grains: ULong): String = if (this == XSL) format(grains) else grains.toString()

    /** Typed text as grains, or null if it isn't an amount Garner can pay. */
    fun parse(text: String): ULong? {
        val typed = asciiDigits(text.trim())
        val grains = when (this) {
            XSL -> xslAsGrains(typed)
            GRAINS -> wholeGrains(typed)
        }
        return grains?.takeIf { it > 0uL && it <= MOST_GRAINS }
    }

    private companion object {
        /** Ways people group thousands. A full stop only counts where the phone's language groups with one. */
        const val SEPARATORS = ", _'  "

        /** [text] with digits from any script, such as Arabic-Indic, written as 0 to 9. */
        fun asciiDigits(text: String): String = buildString {
            for (c in text) {
                val digit = Character.digit(c, 10)
                append(if (digit >= 0) '0' + digit else c)
            }
        }

        /**
         * XSL as grains, worked out exactly. Garner always shows XSL with a full stop, so that's
         * always the decimal point. A comma is one only where the phone's language uses it so;
         * elsewhere "1,000" means a thousand to whoever typed it, so it's refused, not read as 1 XSL.
         */
        fun xslAsGrains(text: String): ULong? {
            val point = DecimalFormatSymbols.getInstance().decimalSeparator
            val plain = if (point != '.') text.replace(point, '.') else text
            if (!Regex("""\d+(\.\d*)?|\.\d+""").matches(plain)) return null
            return runCatching { BigDecimal(plain).movePointRight(8).toBigIntegerExact() }
                .getOrNull()?.takeIf { it.bitLength() <= 64 }?.toString()?.toULong()
        }

        /**
         * Whole grains: plain digits, exactly what this phone shows (Indian English groups in
         * lakhs, for one), or groups of three. Groups must be whole, so "1,5" and "1.5" are never
         * read as fifteen grains.
         */
        fun wholeGrains(text: String): ULong? {
            if (text.isNotEmpty() && text.all { it in '0'..'9' }) return text.toULongOrNull()
            val value = text.filter { it in '0'..'9' }.toULongOrNull() ?: return null
            if (asciiDigits(GRAINS.format(value)) == text) return value
            val separator = text.first { it !in '0'..'9' }
            if (separator !in SEPARATORS && separator != DecimalFormatSymbols.getInstance().groupingSeparator) return null
            val groups = Regex("""\d{1,3}(${Regex.escape(separator.toString())}\d{3})+""")
            return if (groups.matches(text)) value else null
        }
    }
}
