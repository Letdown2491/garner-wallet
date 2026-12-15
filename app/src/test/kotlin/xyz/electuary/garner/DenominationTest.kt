package xyz.electuary.garner

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Before
import org.junit.Test

class DenominationTest {
    private val before = Locale.getDefault()

    @Before
    fun english() = Locale.setDefault(Locale.US)

    @After
    fun restore() = Locale.setDefault(before)

    @Test
    fun `shows amounts in either unit`() {
        assertEquals("1.5", Denomination.XSL.format(150_000_000uL))
        assertEquals("150,000,000", Denomination.GRAINS.format(150_000_000uL))
        assertEquals("341", Denomination.GRAINS.format(341uL))
        assertEquals("0", Denomination.GRAINS.format(0uL))
        assertEquals("18,446,744,073,709,551,615", Denomination.GRAINS.format(ULong.MAX_VALUE))
    }

    @Test
    fun `fills amount fields without separators`() {
        assertEquals("0.00005", Denomination.XSL.forInput(5_000uL))
        assertEquals("5000", Denomination.GRAINS.forInput(5_000uL))
    }

    @Test
    fun `reads typed amounts`() {
        assertEquals(150_000_000uL, Denomination.XSL.parse("1.5"))
        assertEquals(100_000_000uL, Denomination.XSL.parse("1."))
        assertEquals(50_000_000uL, Denomination.XSL.parse(".5"))
        // In English a comma groups thousands, so "1,000" XSL would be read as 1 XSL. It's refused.
        assertNull(Denomination.XSL.parse("1,000"))
        assertNull(Denomination.XSL.parse("1,5"))
        assertNull(Denomination.XSL.parse("1e2"))
        assertNull(Denomination.XSL.parse("+1"))
        assertNull(Denomination.XSL.parse("-1"))
        assertNull(Denomination.XSL.parse("92233720368.54775808"))
        assertEquals(5_000uL, Denomination.GRAINS.parse("5000"))
        assertEquals(1_250_000uL, Denomination.GRAINS.parse(" 1,250,000 "))
        assertEquals(1_250_000uL, Denomination.GRAINS.parse("1 250 000"))
        assertNull(Denomination.GRAINS.parse("1.5"))
        assertNull(Denomination.GRAINS.parse("0"))
        assertNull(Denomination.GRAINS.parse("-5"))
        assertNull(Denomination.GRAINS.parse(""))
        assertNull(Denomination.GRAINS.parse("9223372036854775808"))
        assertNull(Denomination.XSL.parse("0.000000001"))
        assertNull(Denomination.GRAINS.parse("1,5"))
        assertNull(Denomination.GRAINS.parse("1,2500"))
        assertNull(Denomination.GRAINS.parse("1,250 000"))
        assertNull(Denomination.GRAINS.parse("1.500"))
    }

    @Test
    fun `reads grains as the phone groups them`() {
        Locale.setDefault(Locale.GERMANY)
        assertEquals("150.000.000", Denomination.GRAINS.format(150_000_000uL))
        assertEquals(150_000_000uL, Denomination.GRAINS.parse(Denomination.GRAINS.format(150_000_000uL)))
        assertEquals(1_500uL, Denomination.GRAINS.parse("1.500"))
        assertNull(Denomination.GRAINS.parse("1.5"))
        assertEquals(150_000_000uL, Denomination.XSL.parse("1,5"))
        assertEquals(150_000_000uL, Denomination.XSL.parse("1.5"))
        Locale.setDefault(Locale.FRANCE)
        assertEquals(150_000_000uL, Denomination.GRAINS.parse(Denomination.GRAINS.format(150_000_000uL)))
    }

    @Test
    fun `reads every language's way of writing grains back`() {
        for (tag in listOf("en-US", "de-DE", "fr-FR", "de-CH", "en-IN", "hi-IN", "ar-EG", "fa-IR", "bn-BD", "ja-JP")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            for (grains in listOf(5_000uL, 150_000_000uL, 444_380_053uL, 2_100_000_000_000_000uL)) {
                assertEquals("$tag $grains", grains, Denomination.GRAINS.parse(Denomination.GRAINS.format(grains)))
                assertEquals("$tag $grains", grains, Denomination.GRAINS.parse(Denomination.GRAINS.forInput(grains)))
                assertEquals("$tag $grains", grains, Denomination.XSL.parse(Denomination.XSL.forInput(grains)))
            }
        }
    }

    @Test
    fun `reads digits from other scripts`() {
        assertEquals(1_500uL, Denomination.GRAINS.parse("١٥٠٠"))
        assertEquals(150_000_000uL, Denomination.XSL.parse("١.٥"))
    }

    @Test
    fun `knows the smallest payment`() {
        assertEquals("0.00005", Denomination.XSL.format(SMALLEST_PAYMENT))
        assertEquals("5,000", Denomination.GRAINS.format(SMALLEST_PAYMENT))
    }

    @Test
    fun `switches back and forth`() {
        assertEquals(Denomination.GRAINS, Denomination.XSL.other)
        assertEquals(Denomination.XSL, Denomination.GRAINS.other)
    }
}
