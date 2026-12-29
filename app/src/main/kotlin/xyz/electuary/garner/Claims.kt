package xyz.electuary.garner

import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import money.scruple.ecash.ScrupleToken
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Finding out whether cash that was sent has been claimed. The mint keeps a mark for every piece of
// cash that's been spent, and anyone who has the code can work out its mark and ask. It needs no
// keys, so Garner can look while the wallet is locked.

/** What the mint will keep once a piece of cash is spent, and which of its trees that's in. */
data class Mark(val tree: Int, val hex: String)

/** The marks the cash in [token] leaves when it's claimed, if it came from the mint with this ID. */
fun marksOf(token: String, mintId: String): List<Mark> {
    val info = ScrupleToken.inspectOrNull(token)?.takeIf { it.federationId == mintId } ?: return emptyList()
    val marks = info.notes.map { Mark(it.treeId, it.nullifierHex.lowercase()) }
    return if (marks.any { it.hex.isEmpty() }) emptyList() else marks
}

/** How many marks to ask about for each real one, counting it. */
private const val CROWD = 32

/**
 * [mark] in a crowd of made-up ones, sorted, so a guardian can't tell which cash is being watched
 * until it's claimed. The crowd is made from the code, which guardians never see, and is the same
 * every time: if it changed, the mark that kept coming back would be the real one.
 */
fun crowd(mark: Mark, token: String): List<Mark> {
    val digest = MessageDigest.getInstance("SHA-256")
    val others = (1 until CROWD).map { n ->
        Mark(mark.tree, digest.digest("garner-claim-v1 $n ${mark.hex} $token".toByteArray()).joinToString("") { "%02x".format(it) })
    }
    return (others + mark).sortedBy { it.hex }
}

/**
 * Which of [wanted] the mint says are spent. It takes as many guardians as the mint needs for
 * anything else, so one that's wrong can't make cash look claimed. [asked] is what they're sent.
 */
suspend fun spentAt(
    mint: Mint,
    wanted: Set<Mark>,
    asked: List<Mark>,
    ask: suspend (url: String, asked: List<Mark>) -> Set<Mark> = ::askGuardian,
): Set<Mark> = coroutineScope {
    val guardians = mint.urls.distinct().filter(::isSafeMint)
    if (mint.threshold < 1 || guardians.size < mint.threshold) return@coroutineScope emptySet()
    val answers = Channel<Set<Mark>>(Channel.UNLIMITED)
    val asking = guardians.map { url -> launch { answers.send(ask(url, asked)) } }
    val votes = mutableMapOf<Mark, Int>()
    fun spent() = wanted.filterTo(mutableSetOf()) { (votes[it] ?: 0) >= mint.threshold }
    // Stops once it's sure, rather than waiting for a guardian that's slow or down.
    for (guardian in guardians) {
        for (mark in answers.receive()) votes[mark] = (votes[mark] ?: 0) + 1
        if (spent().size == wanted.size) break
    }
    asking.forEach { it.cancel() }
    spent()
}

/** The marks one guardian says are spent. None if it doesn't answer properly. */
private suspend fun askGuardian(url: String, asked: List<Mark>): Set<Mark> {
    val spent = mutableSetOf<Mark>()
    for ((tree, marks) in asked.groupBy { it.tree }) {
        val question = JSONObject().put("tree_id", tree).put("nullifiers", JSONArray(marks.map { it.hex }))
        spent += readSpent(post("${url.trimEnd('/')}/v1/checkstate", question.toString()) ?: return emptySet(), marks) ?: return emptySet()
    }
    return spent
}

/** Read a guardian's answer about [marks], or null if it doesn't fit the question. */
internal fun readSpent(answer: String, marks: List<Mark>): Set<Mark>? = try {
    val states = JSONObject(answer).getJSONArray("states")
    // PRUNED is spent so long ago that the mint has tidied it away.
    if (states.length() != marks.size) null else marks.filterIndexedTo(mutableSetOf()) { i, _ -> states.getString(i) in setOf("SPENT", "PRUNED") }
} catch (e: JSONException) {
    null
}

private val client by lazy { http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build() }

/** The largest answer an honest guardian sends is far smaller. */
private const val MOST_ANSWER = 1L shl 16

private suspend fun post(url: String, json: String): String? = suspendCancellableCoroutine { waiting ->
    val body = json.toByteArray().toRequestBody("application/json".toMediaType())
    val call = client.newCall(Request.Builder().url(url).header("User-Agent", "electuary").post(body).build())
    waiting.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = waiting.resume(null)

        override fun onResponse(call: Call, response: Response) = waiting.resume(
            try {
                response.use { if (it.isSuccessful) it.peekBody(MOST_ANSWER).string() else null }
            } catch (e: IOException) {
                null
            },
        )
    })
}
