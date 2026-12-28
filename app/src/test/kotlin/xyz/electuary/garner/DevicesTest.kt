package xyz.electuary.garner

import java.security.SecureRandom
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicesTest {
    // From SIP-0003.
    private val code = "xslsubAAQEAAADdpX_NsIenK_CIWQ_HLRGyCgtodNE-VFvfCY84YGHNXLWcRfBX9mbMQwZggJTZOcRZyI6kpfeihbg7KWuUha0QA87XVQ"

    @Test
    fun `tidies words, but only trims a device code`() {
        assertEquals("abandon ability able", tidySecret("  Abandon ABILITY\n\table "))
        assertEquals(code, tidySecret(" $code\n"))
        assertEquals("XSLSUBAxyz", tidySecret("XSLSUBAxyz"))
    }

    @Test
    fun `tells a stored device code from words`() {
        assertTrue(isDeviceCode(code.toByteArray()))
        assertFalse(isDeviceCode("abandon ability able".toByteArray()))
        assertFalse(isDeviceCode(ByteArray(0)))
        assertFalse(isDeviceCode("xslsubA".toByteArray()))
    }

    @Test
    fun `works out whether words or a code were typed`() {
        assertEquals(TypedCode.NotACode, readDeviceCode(" \n"))
        assertEquals(TypedCode.NotACode, readDeviceCode("abandon ".repeat(23) + "art"))
        // Not a code, so the wallet library says what's wrong with it.
        assertEquals(TypedCode.NotACode, readDeviceCode("xsl1pabc"))
    }

    @Test
    fun `keeps the devices across restarts`() {
        val view = CashView(devices = listOf(Device(1, 1_766_290_000), Device(2_481_903_747, 1_766_290_500, inUse = false, found = true)))
        assertEquals(view, CashView.fromJson(JSONObject(view.toJson().toString())))
    }

    @Test
    fun `reads a pocket saved before there were devices`() {
        val old = CashView(grains = 5uL).toJson().apply { remove("devices") }
        val back = CashView.fromJson(JSONObject(old.toString()))
        assertEquals(5uL, back.grains)
        assertEquals(emptyList<Device>(), back.devices)
    }

    @Test
    fun `picks numbers of ten digits that differ`() {
        val picked = List(10_000) { randomNumber() }
        assertTrue(picked.all { it in 1_000_000_000L..0xFFFF_FFFFL })
        // Two the same in 10,000 happens about once in 66 runs, and five never.
        assertTrue(picked.toSet().size > 9_995)
        val highest = object : SecureRandom() { override fun nextDouble() = 1.0 - Math.ulp(0.5) }
        val lowest = object : SecureRandom() { override fun nextDouble() = 0.0 }
        assertEquals(0xFFFF_FFFFL, randomNumber(highest))
        assertEquals(1_000_000_000L, randomNumber(lowest))
    }

    @Test
    fun `reads a number back the way it's shown`() {
        for (number in listOf(1L, 12L, 482_113L, 1_000_000_000L, 0xFFFF_FFFFL)) assertEquals(number, readNumber(showNumber(number)))
        assertEquals("2 481 903 746", showNumber(2_481_903_746))
        assertEquals("1", showNumber(1))
        assertEquals(2_481_903_746, readNumber(" 2,481,903,746 "))
        for (bad in listOf("", "0", "-1", "4 294 967 296", "9".repeat(30), "24 words")) assertNull(bad, readNumber(bad))
    }

    @Test
    fun `knows when Cash is finished with`() {
        val done = CashPayment("a", CashPayment.Kind.SENT, 5uL, 1)
        assertTrue(CashView().finished)
        assertTrue(CashView(payments = listOf(done, done.copy(state = CashPayment.State.FAILED))).finished)
        assertTrue("too little to move out", CashView(grains = CashView.LEFTOVER - 1uL).finished)
        assertFalse(CashView(grains = CashView.LEFTOVER).finished)
        assertFalse(CashView(payments = listOf(done.copy(settled = false))).finished)
        for (open in listOf(CashPayment.State.UNCLAIMED, CashPayment.State.WAITING, CashPayment.State.READY)) {
            assertFalse(CashView(payments = listOf(done, done.copy(state = open))).finished)
        }
    }

    @Test
    fun `reads a block number the way Garner shows it`() {
        assertEquals(6000uL, readBlock(" 6000 "))
        for (shown in listOf("6,000", "6.000", "6 000", "6\u202f000", "6’000")) assertEquals(6000uL, readBlock(shown))
        for (bad in listOf("", " ", "-5", "6k", "block 6000", "9".repeat(30))) assertNull(bad, readBlock(bad))
    }
}
