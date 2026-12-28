package xyz.electuary.garner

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
    fun `refuses words where a device code belongs`() {
        assertEquals(TypedCode.Empty, readDeviceCode(" \n"))
        val words = readDeviceCode("abandon ".repeat(23) + "art") as TypedCode.Bad
        assertTrue("recovery words" in words.problem)
        assertFalse("abandon" in words.problem)
        assertTrue(readDeviceCode("xsl1pabc") is TypedCode.Bad)
    }

    @Test
    fun `keeps the devices across restarts`() {
        val view = CashView(
            devices = listOf(Device(1, "Tablet", Device.State.IN_USE), Device(2, "", Device.State.LOST)),
            numbered = true,
        )
        val back = CashView.fromJson(JSONObject(view.toJson().toString()))
        assertEquals(view, back)
        assertEquals(listOf("Tablet", "Device 2"), back.devices.map { it.title })
    }

    @Test
    fun `reads a pocket saved before there were devices`() {
        val old = CashView(grains = 5uL).toJson().apply { remove("devices"); remove("numbered") }
        val back = CashView.fromJson(JSONObject(old.toString()))
        assertEquals(5uL, back.grains)
        assertEquals(emptyList<Device>(), back.devices)
        assertFalse(back.numbered)
    }

    @Test
    fun `reads a block number the way Garner shows it`() {
        assertEquals(6000uL, readBlock(" 6000 "))
        for (shown in listOf("6,000", "6.000", "6 000", "6\u202f000", "6’000")) assertEquals(6000uL, readBlock(shown))
        for (bad in listOf("", " ", "-5", "6k", "block 6000", "9".repeat(30))) assertNull(bad, readBlock(bad))
    }
}
