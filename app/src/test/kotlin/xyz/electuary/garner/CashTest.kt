package xyz.electuary.garner

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.electuary.HistoryEntry
import xyz.electuary.PaidTo

class CashTest {
    private val sent = CashPayment("a", CashPayment.Kind.SENT, 5_000uL, 2_000, note = "coffee", token = "scashAxyz", state = CashPayment.State.UNCLAIMED)
    private val moved = CashPayment("b", CashPayment.Kind.MOVED_IN, 8_000_000uL, 1_000, quote = "q1", state = CashPayment.State.WAITING)

    @Test
    fun `keeps the pocket across restarts`() {
        val view = CashView(
            grains = 8_005_000uL,
            cap = 50_000_000uL,
            mint = Mint("https://mint.example", "fed", 3, 4, listOf("Ann", "Bo"), listOf("https://ann.example", "https://bo.example")),
            payments = listOf(sent, moved),
        )
        val back = CashView.fromJson(JSONObject(view.toJson().toString()))
        assertEquals(view, back)
        assertEquals(listOf(sent), back.unclaimed)
        assertEquals(listOf(moved), back.waiting)
    }

    @Test
    fun `tells mints apart by ID and not by address`() {
        // Codes name the mint's first guardian, whichever one the sender's wallet uses.
        val code = CashCode("scashAxyz", 5_000uL, null, "https://scruple.satoshirouter.com", "fed", locked = false)
        val mint = Mint(Cash.DEFAULT_MINT, "fed", 4, 5, emptyList())
        assertEquals(null, whyNotClaim(code, null))
        assertEquals(null, whyNotClaim(code, mint))
        assertTrue("doesn’t use" in whyNotClaim(code.copy(mintUrl = Cash.DEFAULT_MINT, mintId = "other"), mint)!!)
        assertTrue("locked" in whyNotClaim(code.copy(locked = true), mint)!!)
        assertTrue("https" in whyNotClaim(code.copy(mintUrl = "http://mint.example"), mint)!!)
    }

    @Test
    fun `hides the cash it asks about in the same crowd each time`() {
        val mark = Mark(0, "ab".repeat(32))
        val asked = crowd(mark, "scashAxyz")
        assertEquals(32, asked.toSet().size)
        assertTrue(mark in asked)
        assertTrue(asked.all { it.tree == 0 && it.hex.length == 64 })
        assertEquals(asked, asked.sortedBy { it.hex })
        assertEquals(asked, crowd(mark, "scashAxyz"))
        assertEquals(setOf(mark), asked.toSet() intersect crowd(mark, "scashAother").toSet())
    }

    @Test
    fun `reads which cash is spent`() {
        val marks = listOf("a", "b", "c", "d").map { Mark(0, it) }
        assertEquals(setOf(marks[1], marks[3]), readSpent("""{"tree_id":0,"states":["UNSPENT","SPENT","PENDING","PRUNED"]}""", marks))
        assertEquals(null, readSpent("""{"tree_id":0,"states":["SPENT"]}""", marks))
        assertEquals(null, readSpent("<html>", marks))
    }

    @Test
    fun `believes cash is spent only when enough guardians say so`() = runBlocking {
        val mint = Mint("https://a", "fed", 4, 5, emptyList(), listOf("https://a", "https://b", "https://c", "https://d", "https://e"))
        val mark = Mark(0, "ab")
        suspend fun saidBy(mint: Mint, vararg liars: String) = spentAt(mint, setOf(mark), listOf(mark)) { url, _ -> if (url in liars) setOf(mark) else emptySet() }
        assertEquals(emptySet<Mark>(), saidBy(mint, "https://a", "https://b", "https://c"))
        assertEquals(setOf(mark), saidBy(mint, "https://a", "https://b", "https://c", "https://e"))
        // One guardian listed twice, or a mint whose guardians aren't known yet, can't make it up.
        assertEquals(emptySet<Mark>(), saidBy(mint.copy(urls = List(5) { "https://a" }), "https://a"))
        assertEquals(emptySet<Mark>(), saidBy(mint.copy(urls = emptyList()), "https://a"))
        // It doesn't wait for the last guardian once it's sure.
        assertEquals(setOf(mark), withTimeout(2_000) { spentAt(mint, setOf(mark), listOf(mark)) { url, _ -> if (url == "https://b") awaitCancellation() else setOf(mark) } })
    }

    @Test
    fun `starts empty with a low limit`() {
        val view = CashView.fromJson(JSONObject(CashView().toJson().toString()))
        assertEquals(0uL, view.grains)
        assertEquals(null, view.mint)
        assertEquals(50_000_000uL, view.cap)
    }

    @Test
    fun `lists cash newest first`() {
        assertEquals(listOf("cash:a", "cash:b"), listRows(emptyList(), listOf(moved, sent)).map { it.key })
    }

    @Test
    fun `makes the file key from the words`() {
        val words = "abandon ".repeat(23) + "art"
        val key = Cash.fileKey(words.toByteArray())
        assertEquals(64, key.length)
        assertEquals(key, Cash.fileKey(words.toByteArray()))
        assertNotEquals(key, Cash.fileKey((words + " ").toByteArray()))
    }

    @Test
    fun `knows when too few guardians answered`() {
        // Word for word from scruple-mint 0.2.0. If it changes, the owner sees the library's own words.
        assertTrue(Cash.tooFewGuardians("Protocol error: insufficient distinct guardians agreeing on /v1/info policy, guardian IDs, and fee schedule (< threshold M)"))
        assertTrue(Cash.tooFewGuardians("insufficient guardians responded to /v1/checkstate (2 < threshold 4)"))
        assertFalse(Cash.tooFewGuardians("insufficient balance"))
    }
}

class MoveRowsTest {
    private fun sent(txid: String, grains: ULong, seconds: ULong?) =
        HistoryEntry(txid, if (seconds == null) null else 100uL, seconds, -(grains.toLong() + 342), 342uL, listOf(PaidTo("xsl1mint", grains)), false)

    @Test
    fun `shows a move and its payment as one row`() {
        val old = CashPayment("q1", CashPayment.Kind.MOVED_IN, 75_000uL, 1_766_288_820_000) // 22:47
        val new = CashPayment("q2", CashPayment.Kind.MOVED_IN, 75_000uL, 1_766_290_000_000, txid = "t2")
        val history = listOf(sent("t2", 75_000uL, null), sent("t1", 75_000uL, 1_766_289_300uL)) // 22:55
        assertEquals(setOf("t1", "t2"), moveTxids(history, listOf(new, old)))
        assertEquals(listOf("cash:q2", "cash:q1"), listRows(history, listOf(new, old)).map { it.key })
    }

    @Test
    fun `matches older moves to the closest payment, once each`() {
        val first = CashPayment("q1", CashPayment.Kind.MOVED_IN, 75_000uL, 1_766_288_820_000) // 22:47
        val second = CashPayment("q2", CashPayment.Kind.MOVED_IN, 75_000uL, 1_766_289_420_000) // 22:57
        val history = listOf(sent("t2", 75_000uL, 1_766_290_500uL), sent("t1", 75_000uL, 1_766_289_300uL)) // 23:15, 22:55
        assertEquals(setOf("t1", "t2"), moveTxids(history, listOf(second, first)))
    }

    @Test
    fun `never takes a payment still waiting for a block as an older move`() {
        val old = CashPayment("q1", CashPayment.Kind.MOVED_IN, 75_000uL, 1_766_288_820_000)
        assertEquals(emptySet<String>(), moveTxids(listOf(sent("t9", 75_000uL, null)), listOf(old)))
    }

    @Test
    fun `counts money between the pockets once`() {
        val view = CashView(
            payments = listOf(
                CashPayment("a", CashPayment.Kind.MOVED_IN, 75_000uL, 1, state = CashPayment.State.WAITING),
                CashPayment("b", CashPayment.Kind.MOVED_IN, 20_000uL, 2, state = CashPayment.State.READY),
                CashPayment("c", CashPayment.Kind.MOVED_OUT, 30_000uL, 3, state = CashPayment.State.WAITING),
                CashPayment("d", CashPayment.Kind.MOVED_IN, 50_000uL, 4),
                CashPayment("e", CashPayment.Kind.SENT, 9_000uL, 5, state = CashPayment.State.UNCLAIMED),
            ),
        )
        assertEquals(125_000uL, view.moving)
    }

    @Test
    fun `talks only to mints over https`() {
        assertTrue(isSafeMint("https://scruple.grownostr.org"))
        assertTrue(isSafeMint("http://127.0.0.1:8080"))
        assertFalse(isSafeMint("http://scruple.grownostr.org"))
        assertFalse(isSafeMint("http://127.0.0.1.example.com"))
        assertFalse(isSafeMint("ftp://mint"))
    }
}
