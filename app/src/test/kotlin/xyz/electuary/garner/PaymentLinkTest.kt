package xyz.electuary.garner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The test vectors from the draft payment URI SIP, and the payto links Nostr apps send. */
class PaymentLinkTest {
    private val main = "xsl1pqqqsyqcyq5rqwzqfpg9scrgwpugpzysnzs23v9ccrydpk8qarc0saglnse"

    private fun parse(text: String) = PaymentLink.parse(text)!!

    private fun bad(text: String) {
        assertThrows(BadLink::class.java) { PaymentLink.parse(text) }
    }

    @Test
    fun `bare addresses and other text aren't links`() {
        assertNull(PaymentLink.parse(main))
        assertNull(PaymentLink.parse("bitcoin:bc1qexample"))
    }

    @Test
    fun `reads the SIP's valid links`() {
        assertEquals(PaymentLink(main, null, null, null), parse("scruple:$main"))
        assertEquals(150_000_000uL, parse("scruple:$main?amount=1.5").grains)
        assertEquals(5_000uL, parse("scruple:$main?amount=0.00005").grains)
        assertEquals(1uL, parse("scruple:$main?amount=0.00000001").grains)
        assertEquals(
            PaymentLink(main, 200_000_000uL, "Corner Café", "Order 42"),
            parse("scruple:$main?amount=2&label=Corner%20Caf%C3%A9&message=Order%2042"),
        )
        val upper = parse("SCRUPLE:${main.uppercase()}?amount=1")
        assertEquals(main.uppercase() to 100_000_000uL, upper.address to upper.grains)
        assertEquals("Coinbase Support", parse("scruple:$main?label=Coin%E2%80%8Bbase%E2%80%8E%20Support").label)
        assertEquals(100_000_000uL, parse("scruple:$main?amount=1&future-field=x").grains)
        assertEquals(PaymentLink(main, 100_000_000uL, null, null), parse("scruple://$main?amount=1"))
        assertEquals(50_000_000uL, parse("scruple:$main?amount=.5").grains)
    }

    @Test
    fun `refuses the SIP's invalid links`() {
        bad("scruple:")
        bad("scruple:xsl1:000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        bad("scruple:$main?amount=0")
        bad("scruple:$main?amount=-1")
        bad("scruple:$main?amount=1e3")
        bad("scruple:$main?amount=1,5")
        bad("scruple:$main?amount=0.000000001")
        bad("scruple:$main?amount=184467440737.09551616")
        bad("scruple:$main?amount=1&amount=1")
        bad("scruple:$main?req-expires=1800000000")
    }

    @Test
    fun `follows the SIP's other rules`() {
        assertEquals(PaymentLink(main, 100_000_000uL, null, null), parse("scruple:$main?AMOUNT=1&&#ignored"))
        assertEquals("Corner Café", parse("scruple:$main?label=Corner+Caf%C3%A9").label)
        assertNull(parse("scruple:$main?label=%E2%80%8B%20").label)
        assertEquals(ULong.MAX_VALUE, parse("scruple:$main?amount=184467440737.09551615").grains)
        bad("scruple:$main?amount")
        bad("scruple:$main?label=%ZZ")
        bad("scruple:$main?amount=1&Amount=2")
        bad("scruple:$main?label=" + "a".repeat(2048))
    }

    @Test
    fun `reads payto links`() {
        assertEquals(PaymentLink(main, null, null, null), parse("payto://scruple/$main"))
        assertEquals(
            PaymentLink(main, 150_000_000uL, "Corner Café", "Order 42"),
            parse("payto://scruple/$main?amount=XSL:1.5&receiver-name=Corner%20Caf%C3%A9&message=Order%2042"),
        )
        assertEquals(150_000_000uL, parse("PAYTO://SCRUPLE/$main?amount=xsl:1.5").grains)
        val hex = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
        assertEquals(PaymentLink("xsl1:$hex", null, null, null, legacy = true), parse("payto://scruple/xsl1%3A$hex"))
        assertEquals(PaymentLink("xsl2:$hex", null, null, null, legacy = true), parse("payto://scruple/xsl2:$hex"))
        bad("payto://scruple/xsl3:$hex")
        bad("payto://scruple/xsl1:${hex.dropLast(2)}")
        bad("payto://scruple/xsl1:${hex.dropLast(2)}zz")
        bad("scruple:xsl1:$hex")
        bad("payto://bitcoin/bc1qexample")
        bad("payto://scruple/$main?amount=EUR:1")
    }

    @Test
    fun `cleans text for showing`() {
        assertEquals("one two three", PaymentLink.clean(" one\n\ttwo   three ", 80))
        assertEquals("abcd…", PaymentLink.clean("abcdefgh", 5))
        assertNull(PaymentLink.clean("​‮\u0007", 80))
    }

    @Test
    fun `tells links from other text`() {
        assert(PaymentLink.isLink("scruple:xsl1pexample"))
        assert(PaymentLink.isLink("  PAYTO://SCRUPLE/xsl1pexample"))
        assert(PaymentLink.isLink("scruple:"))
        assert(!PaymentLink.isLink("xsl1pexample"))
        assert(!PaymentLink.isLink("https://example.com/scruple:xsl1p"))
    }
}
