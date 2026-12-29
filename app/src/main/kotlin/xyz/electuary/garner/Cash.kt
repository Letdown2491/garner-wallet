package xyz.electuary.garner

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import money.scruple.ecash.FederationSummary
import money.scruple.ecash.Grains
import money.scruple.ecash.MeltState
import money.scruple.ecash.MintQuoteState
import money.scruple.ecash.ScrupleError
import money.scruple.ecash.ScrupleNetwork
import money.scruple.ecash.ScrupleSubSeed
import money.scruple.ecash.ScrupleToken
import money.scruple.ecash.ScrupleWallet
import money.scruple.ecash.SubSeedSlotStatus
import money.scruple.ecash.TokenInfo
import org.json.JSONArray
import org.json.JSONObject
import xyz.electuary.HttpServer
import xyz.electuary.Network
import xyz.electuary.SendAmount
import xyz.electuary.WalletException

/** The mint that holds the cash, as far as Garner last saw it. */
data class Mint(
    val url: String,
    val id: String,
    val threshold: Int,
    val guardians: Int,
    val names: List<String>,
    /** Every guardian's address. Empty until the ecash wallet has been opened by 0.4.0 or later. */
    val urls: List<String> = emptyList(),
)

/** One cash payment, kept by Garner since the mint keeps no history that's ours to read. */
data class CashPayment(
    val id: String,
    val kind: Kind,
    val grains: ULong,
    val at: Long,
    val note: String? = null,
    /** The code that was handed over, for cash sent. Kept so it can be reclaimed. */
    val token: String? = null,
    /** The mint's quote, for a move between pockets that hasn't finished. */
    val quote: String? = null,
    val state: State = State.DONE,
    /** How far a move has got, from the mint's last answer. */
    val confirmations: Int = 0,
    val required: Int = 0,
    /**
     * False for a move to Savings the mint has finished while the ecash wallet was closed. The
     * wallet still holds it as in progress, so it's checked again the next time it opens.
     */
    val settled: Boolean = true,
    /** The Savings payment that paid for a move to Cash, so the list shows the two as one. */
    val txid: String? = null,
) {
    enum class Kind { SENT, RECEIVED, MOVED_IN, MOVED_OUT }

    enum class State {
        DONE,
        /** Sent cash nobody has claimed yet, as far as Garner knows. */
        UNCLAIMED,
        /** Sent cash that came back to this wallet. */
        RECLAIMED,
        /** A move between pockets that's waiting for the chain or the mint. */
        WAITING,
        /** A move to Cash the mint has accepted. Claiming the cash needs the owner. */
        READY,
        /** A move to Savings the mint gave up on. The cash stayed in this pocket. */
        REFUNDED,
        /** A move to Cash the mint gave up on, such as one whose payment never confirmed. */
        FAILED,
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("kind", kind.name).put("grains", grains.toString()).put("at", at)
        .put("note", note).put("token", token).put("quote", quote).put("state", state.name)
        .put("confirmations", confirmations).put("required", required).put("settled", settled).put("txid", txid)

    companion object {
        fun fromJson(o: JSONObject) = CashPayment(
            id = o.getString("id"),
            kind = Kind.valueOf(o.getString("kind")),
            grains = o.getString("grains").toULong(),
            at = o.getLong("at"),
            note = o.optString("note").ifEmpty { null },
            token = o.optString("token").ifEmpty { null },
            quote = o.optString("quote").ifEmpty { null },
            state = State.valueOf(o.getString("state")),
            confirmations = o.optInt("confirmations"),
            required = o.optInt("required"),
            settled = o.optBoolean("settled", true),
            txid = o.optString("txid").ifEmpty { null },
        )
    }
}

/** What the screens show of the Cash pocket. It's kept on the device, so it shows while the wallet is locked. */
data class CashView(
    val grains: ULong = 0uL,
    val cap: ULong = DEFAULT_CAP,
    val mint: Mint? = null,
    val payments: List<CashPayment> = emptyList(),
    /** The devices this wallet has made codes for. */
    val devices: List<Device> = emptyList(),
) {
    val unclaimed get() = payments.filter { it.state == CashPayment.State.UNCLAIMED }
    val waiting get() = payments.filter { it.state == CashPayment.State.WAITING }

    /** Moves to Cash the mint has accepted, which need the owner to claim. */
    val ready get() = payments.filter { it.state == CashPayment.State.READY }

    /** Whether everything here is finished with, so Cash can switch to another wallet. */
    val finished get() = grains < LEFTOVER && payments.all {
        it.settled && it.state !in setOf(CashPayment.State.UNCLAIMED, CashPayment.State.WAITING, CashPayment.State.READY)
    }

    /**
     * Money between the pockets: it has left one and isn't in the other yet. It's still the
     * owner's, so the total counts it.
     */
    val moving: ULong get() = payments.filter {
        (it.kind == CashPayment.Kind.MOVED_IN || it.kind == CashPayment.Kind.MOVED_OUT) &&
            (it.state == CashPayment.State.WAITING || it.state == CashPayment.State.READY)
    }.sumOf { it.grains }

    fun toJson(): JSONObject = JSONObject()
        .put("grains", grains.toString()).put("cap", cap.toString())
        .put("mint", mint?.let { JSONObject().put("url", it.url).put("id", it.id).put("threshold", it.threshold).put("guardians", it.guardians).put("names", JSONArray(it.names)).put("urls", JSONArray(it.urls)) })
        .put("payments", JSONArray(payments.map(CashPayment::toJson)))
        .put("devices", JSONArray(devices.map(Device::toJson)))

    companion object {
        /** Mints are unaudited, so the pocket holds little to start with. 0.5 XSL. */
        const val DEFAULT_CAP = 50_000_000uL

        /**
         * Less than this may stay behind when Cash switches wallets. Mints charge a fee and have a
         * minimum for moving cash to Savings, about 10,000 grains together, so the last of it can't
         * always be moved.
         */
        const val LEFTOVER = 20_000uL

        fun fromJson(o: JSONObject): CashView {
            val mint = o.optJSONObject("mint")?.let { m ->
                val names = m.getJSONArray("names")
                val urls = m.optJSONArray("urls") ?: JSONArray()
                Mint(
                    m.getString("url"), m.getString("id"), m.getInt("threshold"), m.getInt("guardians"),
                    (0 until names.length()).map(names::getString), (0 until urls.length()).map(urls::getString),
                )
            }
            val list = o.getJSONArray("payments")
            val devices = o.optJSONArray("devices") ?: JSONArray()
            return CashView(
                grains = o.getString("grains").toULong(),
                cap = o.getString("cap").toULong(),
                mint = mint,
                payments = (0 until list.length()).map { CashPayment.fromJson(list.getJSONObject(it)) },
                devices = (0 until devices.length()).map { Device.fromJson(devices.getJSONObject(it)) },
            )
        }
    }
}

/** A code someone handed over, read without the wallet. */
data class CashCode(val token: String, val grains: ULong, val note: String?, val mintUrl: String, val mintId: String, val locked: Boolean)

/** Read a cash code from scanned or pasted text, or null if there isn't a valid one. */
fun readCashCode(text: String): CashCode? {
    val token = ScrupleToken.extractFromText(text) ?: return null
    val info: TokenInfo = ScrupleToken.inspectOrNull(token) ?: return null
    return CashCode(
        token = token,
        grains = info.totalAmount.toULong(),
        // Anyone can write anything here, so it's cleaned like a link's label.
        note = PaymentLink.clean(info.memo, NOTE_LIMIT),
        mintUrl = info.gatewayUrl,
        mintId = info.federationId,
        locked = !info.isBearerOnly,
    )
}

/**
 * Why [code] can't be claimed into a pocket at [mint], or null if it can be tried. A code names one of
 * its mint's guardians, rarely the one Garner uses, so only the ID tells mints apart. With no mint
 * yet there's no ID to compare, and [Cash.claim] checks it once the mint has answered.
 */
fun whyNotClaim(code: CashCode, mint: Mint?): String? = when {
    code.locked -> "This cash is locked to someone’s key. Garner can’t claim that yet."
    mint != null && mint.id != code.mintId -> "This cash is from a mint Garner doesn’t use, so it can’t claim it yet."
    !isSafeMint(code.mintUrl) -> "This cash is from a mint without an https address, so Garner won’t use it."
    else -> null
}

/** Notes go inside the code, so they're kept short enough for the QR code to stay easy to scan. */
const val NOTE_LIMIT = 140

/**
 * Whether Garner will talk to a mint at [url]. The ecash library makes its own connections, which
 * Android's rule against unencrypted traffic doesn't reach, so Garner checks: https, or plain http
 * only to the device itself for testing.
 */
fun isSafeMint(url: String): Boolean =
    url.startsWith("https://") || url.startsWith("http://127.0.0.1:") || url == "http://127.0.0.1"

/**
 * The Cash pocket: ecash held by a mint. It runs on the same 24 words or device code as Savings,
 * unless another app uses the words for Cash too. Then it has a wallet of its own, made from the
 * words and the Cash number, in a second file. The files hold those secrets, so they open only for
 * one action at a time, after the owner has unlocked them, and close straight after. The first file
 * also keeps the list of devices this wallet has made codes for, whether or not there's any cash.
 */
class Cash(context: Context, private val savings: WalletRepo) {
    private val mainDir = File(context.filesDir, "cash")
    private val ownDir = File(context.filesDir, "cash-own")
    private val file = AtomicFile(File(context.filesDir, "cash.json"))
    private val busy = Mutex()

    /** The mint address joined since the app started, to name the mint by. */
    private var joinedUrl: String? = null

    val view: StateFlow<CashView> get() = shown
    private val shown = MutableStateFlow(load())

    private fun load(): CashView = try {
        if (file.baseFile.exists()) CashView.fromJson(JSONObject(String(file.readFully()))) else CashView()
    } catch (e: Exception) {
        CashView()
    }

    /** Every change goes through here, one at a time: the mint is followed while actions run. */
    private fun change(next: (CashView) -> CashView) = synchronized(file) { save(next(shown.value)) }

    private fun save(next: CashView) {
        shown.value = next
        val out = file.startWrite()
        try {
            out.write(next.toJson().toString().toByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun record(payment: CashPayment) = change { it.copy(payments = listOf(payment) + it.payments) }

    private fun forget(id: String) = change { v -> v.copy(payments = v.payments.filterNot { it.id == id }) }

    /** Sent cash that's been claimed or reclaimed is spent, so its code needn't be kept. */
    private fun mark(id: String, state: CashPayment.State) =
        update(id) { it.copy(state = state, token = if (state == CashPayment.State.UNCLAIMED) it.token else null) }

    private fun update(id: String, edit: (CashPayment) -> CashPayment) =
        change { v -> v.copy(payments = v.payments.map { if (it.id == id) edit(it) else it }) }

    /**
     * Ask the mint how each move is doing. It needs no keys, so it runs while the wallet is locked:
     * when the app is open, and in the background. Returns the moves to Cash that became ready.
     */
    suspend fun track(): List<CashPayment> = withContext(Dispatchers.IO) {
        val url = shown.value.mint?.url?.takeIf(::isSafeMint) ?: return@withContext emptyList()
        // While the wallet is open it finishes moves itself, and an older answer must not undo that.
        if (!busy.tryLock()) return@withContext emptyList()
        try { follow(url) } finally { busy.unlock() }
    }

    private suspend fun follow(url: String): List<CashPayment> {
        val ready = mutableListOf<CashPayment>()
        for (move in shown.value.waiting) {
            val quote = move.quote ?: continue
            val path = if (move.kind == CashPayment.Kind.MOVED_IN) "mint" else "melt"
            val answer = runCatching { JSONObject(String(HttpServer(url).get("/v1/$path/quote/xsl/$quote"))) }.getOrNull() ?: continue
            val confirmations = answer.optInt("confirmations")
            val required = answer.optInt("required_confirmations")
            val state = when (move.kind to answer.optString("state")) {
                CashPayment.Kind.MOVED_IN to "PAID" -> CashPayment.State.READY
                CashPayment.Kind.MOVED_IN to "ISSUED" -> CashPayment.State.READY
                CashPayment.Kind.MOVED_IN to "EXPIRED", CashPayment.Kind.MOVED_IN to "DOUBLE_SPEND_DETECTED" -> CashPayment.State.FAILED
                CashPayment.Kind.MOVED_OUT to "CONFIRMED" -> CashPayment.State.DONE
                CashPayment.Kind.MOVED_OUT to "REFUNDED", CashPayment.Kind.MOVED_OUT to "EXPIRED" -> CashPayment.State.REFUNDED
                else -> CashPayment.State.WAITING
            }
            val settled = move.kind != CashPayment.Kind.MOVED_OUT || state == CashPayment.State.WAITING
            update(move.id) { it.copy(state = state, confirmations = confirmations, required = required, settled = settled) }
            if (state == CashPayment.State.READY) ready += move
        }
        return ready
    }

    /**
     * Ask the mint whether cash that was sent has been claimed, and mark what has. Like [track], it
     * needs no keys. It doesn't hold up the wallet while it waits for the mint.
     */
    suspend fun checkClaims() = withContext(Dispatchers.IO) {
        val mint = shown.value.mint ?: return@withContext
        val codes = shown.value.unclaimed.mapNotNull { p ->
            p.token?.let { token -> marksOf(token, mint.id).takeIf { it.isNotEmpty() }?.let { Triple(p.id, token, it) } }
        }
        // A few codes at a time, so a question never gets too long for the mint.
        for (some in codes.chunked(16)) {
            val spent = spentAt(mint, some.flatMap { it.third }.toSet(), some.flatMap { (_, token, marks) -> marks.flatMap { crowd(it, token) } })
            // Reclaiming spends the code too, so what the mint said while the wallet was open could be about that.
            if (!busy.tryLock()) return@withContext
            try {
                for ((id, _, marks) in some) {
                    if (spent.containsAll(marks) && shown.value.unclaimed.any { it.id == id }) mark(id, CashPayment.State.DONE)
                }
            } finally {
                busy.unlock()
            }
        }
    }

    private val network: ScrupleNetwork
        get() = when (savings.network) {
            Network.MAINNET -> ScrupleNetwork.MAINNET
            Network.TESTNET -> ScrupleNetwork.TESTNET
            Network.DEVNET -> ScrupleNetwork.DEVNET
        }

    /** The mint Garner suggests, the same one Scruple's own Android wallet starts with. None off mainnet. */
    val suggestedMint: String? get() = if (savings.network == Network.MAINNET) DEFAULT_MINT else null

    /**
     * Open the ecash wallet for as long as [block] runs. Call [askOwner] first: this reads the
     * phrase. Anything left half done, such as a move whose deposit has confirmed since, finishes
     * first. It opens the wallet for Cash [number], or the main one if that's null.
     */
    private suspend fun <T> opened(number: Long? = savings.cashNumber, block: suspend (ScrupleWallet, ByteArray) -> T): T =
        open(number, { if (it.state.value.hasPendingOperations) runCatching { it.recoverPending() }; finishMoves(it) }, block) { rememberCash(it) }

    /** Open the main wallet to look after the list of devices. Cash may be in the other one, so this leaves it be. */
    private suspend fun <T> withDevices(block: suspend (ScrupleWallet) -> T): T =
        open(null, {}, { wallet, _ -> block(wallet) }) { rememberDevices(it) }

    private suspend fun <T> open(
        number: Long?,
        before: suspend (ScrupleWallet) -> Unit,
        block: suspend (ScrupleWallet, ByteArray) -> T,
        after: suspend (ScrupleWallet) -> Unit,
    ): T = withContext(Dispatchers.IO) {
        busy.withLock {
            // Read once: the key only works for a few seconds after the owner unlocks it, and
            // talking to the mint can take longer than that.
            val phrase = savings.phrases.read()
            var secret = phrase
            try {
                val dir = if (number == null) mainDir else ownDir
                if (number != null) secret = explain { ScrupleSubSeed.deriveFromMnemonic(String(phrase), number) }.toByteArray()
                // The file is encrypted with a key made from its secret, so opening it needs the words too.
                val key = fileKey(secret)
                val wallet = explain {
                    if (ScrupleWallet.exists(dir)) {
                        ScrupleWallet.open(dir, network, key)
                    } else {
                        dir.mkdirs()
                        val cap = Grains.of(shown.value.cap)
                        if (isDeviceCode(secret)) {
                            ScrupleWallet.fromSubSeed(dir, network, String(secret), key, cap)
                        } else {
                            ScrupleWallet.fromMnemonic(dir, network, String(secret), key, cap)
                        }
                    }
                }
                try {
                    // The library can't tell that Garner made these words, so it takes them for restored
                    // ones, whose device numbers might be in use already.
                    if (number == null && savings.madeHere && !wallet.isSubSeedAllocationConfirmed()) wallet.confirmNextSubSeedIndex(1)
                    before(wallet)
                    block(wallet, phrase)
                } finally {
                    runCatching { after(wallet) }
                    wallet.close()
                }
            } finally {
                secret.fill(0)
                phrase.fill(0)
            }
        }
    }

    /** Keep what the screens need, so they can show it while the wallet is closed. */
    private suspend fun rememberCash(wallet: ScrupleWallet) {
        val snap = wallet.refresh()
        val fed: FederationSummary? = snap.primaryFederation
        change { shown ->
            shown.copy(
                grains = snap.totalUnspent.toULong(),
                cap = fed?.softBalanceCap?.toULong() ?: shown.cap,
                mint = fed?.let {
                    Mint(
                        // The address the owner chose, rather than whichever guardian the mint lists first.
                        url = joinedUrl
                            ?: it.guardianUrls.firstOrNull { u -> u.trimEnd('/') == DEFAULT_MINT }
                            ?: shown.mint?.url
                            ?: it.guardianUrls.first(),
                        id = it.federationId,
                        threshold = it.info.threshold,
                        guardians = it.info.guardiansTotal,
                        names = it.info.guardians.map { g -> g.name },
                        urls = it.guardianUrls,
                    )
                },
            )
        }
    }

    private suspend fun rememberDevices(wallet: ScrupleWallet) {
        val devices = wallet.provisionedSubSeeds().map {
            Device(it.subseedIndex, it.createdUnix, it.status == SubSeedSlotStatus.ACTIVE, it.label == FOUND)
        }
        change { it.copy(devices = devices) }
    }

    /** Join [url]'s mint if the wallet hasn't joined one, so there's somewhere to keep the cash. */
    private suspend fun ensureMint(wallet: ScrupleWallet, url: String? = null) {
        if (wallet.state.value.hasJoinedFederations) return
        joinAndRestore(wallet, url ?: suggestedMint ?: error("Choose a mint first."))
    }

    /**
     * Join the mint at [url], then look for cash these words or this device code already hold there,
     * such as cash from before a restore.
     */
    private suspend fun joinAndRestore(wallet: ScrupleWallet, url: String) {
        if (!isSafeMint(url)) error("Garner only uses mints with an https address.")
        explain { wallet.joinFederation(url, Grains.of(shown.value.cap)) }
        joinedUrl = url
        explain { wallet.restoreFederation() }
    }

    /** Use the mint at [url]. Call [askOwner] first. */
    suspend fun join(url: String) = opened { wallet, _ ->
        val joined = wallet.state.value.federations.map { it.federationId }.toSet()
        if (joined.isNotEmpty()) error("Garner uses one mint at a time for now.")
        joinAndRestore(wallet, url.trim().trimEnd('/'))
    }

    /**
     * Look at the mint again, and finish anything waiting. With no mint yet, join the suggested one
     * and look for cash these words already hold. Call [askOwner] first.
     */
    suspend fun update() = opened { wallet, _ ->
        if (wallet.state.value.hasJoinedFederations) {
            runCatching { wallet.syncFederation() }
        } else {
            ensureMint(wallet)
        }
        // A move that was ready and still is couldn't be claimed: say why rather than nothing.
        stuck?.let { throw if (it is ScrupleError) problem(it) else it }
    }

    /** Make a code worth [grains] to hand to someone. Call [askOwner] first. */
    suspend fun send(grains: ULong, note: String?): String = opened { wallet, _ ->
        ensureMint(wallet)
        val memo = note?.let { PaymentLink.clean(it, NOTE_LIMIT) }
        val sent = explain { wallet.send(Grains.of(grains), memo = memo.orEmpty()) }
        record(CashPayment(sent.swap.requestId, CashPayment.Kind.SENT, grains, now(), memo, sent.token, state = CashPayment.State.UNCLAIMED))
        sent.token
    }

    /** Claim a code someone handed over. Call [askOwner] first. */
    suspend fun claim(code: CashCode): ULong = opened { wallet, _ ->
        // On mainnet the first cash claimed starts the pocket at the suggested mint, not at whichever
        // mint the code names, so a stranger's code can't choose where Garner keeps cash. Elsewhere,
        // with no mint to suggest, the code's mint is used, which the Claim screen says first.
        if (!wallet.state.value.hasJoinedFederations) joinAndRestore(wallet, suggestedMint ?: code.mintUrl)
        val joined = wallet.state.value.federations.any { it.federationId == code.mintId }
        if (!joined) error("This cash is from a mint Garner doesn't use. Garner holds cash at one mint for now.")
        val got = explain { wallet.receive(code.token) }
        val grains = got.note.amount.toULong()
        record(CashPayment(got.swap.requestId, CashPayment.Kind.RECEIVED, grains, now(), code.note))
        grains
    }

    /**
     * Take back cash that was sent and not claimed. If it was claimed meanwhile, it's marked so.
     * Call [askOwner] first.
     */
    suspend fun reclaim(id: String) = opened { wallet, _ ->
        val sent = shown.value.payments.find { it.id == id }?.token ?: return@opened
        try {
            wallet.receive(sent)
            mark(id, CashPayment.State.RECLAIMED)
        } catch (e: ScrupleError.ApiError) {
            // The mint refuses a code that has been spent already, which here means claimed.
            if (e.httpStatus == 409 || "spent" in e.detail.lowercase()) {
                mark(id, CashPayment.State.DONE)
                error("Too late: they've claimed it already.")
            }
            throw problem(e)
        }
    }

    /**
     * Move [grains] from Savings into this pocket: ask the mint for a deposit address and pay it
     * from Savings. The mint hands over the cash once the payment has enough confirmations, and
     * Garner claims it the next time the wallet is unlocked. Call [askOwner] first.
     */
    suspend fun moveIn(grains: ULong, rate: ULong) = opened { wallet, phrase ->
        ensureMint(wallet)
        val quote = explain { wallet.requestMintQuote(Grains.of(grains)) }
        val payment = savings.prepare(quote.address, SendAmount.Exact(grains), rate, phrase)
        // Kept before paying, so a move whose payment went out is never lost if Garner stops here.
        record(CashPayment(quote.quoteId, CashPayment.Kind.MOVED_IN, grains, now(), quote = quote.quoteId, state = CashPayment.State.WAITING, txid = payment.details().txid))
        try {
            savings.send(payment)
        } catch (e: WalletException.Unsure) {
            // It may have gone through, so the move stays and is checked like any other.
            throw e
        } catch (e: Exception) {
            forget(quote.quoteId)
            throw e
        }
    }

    /** Move [grains] from this pocket to a fresh Savings address. Call [askOwner] first. */
    suspend fun moveOut(grains: ULong) = opened { wallet, _ ->
        val address = savings.view.value?.address ?: error("Savings needs to sync once before it can take cash back.")
        val sub = explain { wallet.melt(address, Grains.of(grains)) }
        record(CashPayment(sub.quote.quoteId, CashPayment.Kind.MOVED_OUT, grains, now(), quote = sub.quote.quoteId, state = CashPayment.State.WAITING))
    }

    /** Why the last move to Cash the mint had accepted couldn't be claimed, if one couldn't. */
    private var stuck: Throwable? = null

    /** Check each move that's waiting, and claim the cash for any whose deposit has confirmed. */
    private suspend fun finishMoves(wallet: ScrupleWallet) {
        stuck = null
        val open = shown.value.payments.filter { it.state == CashPayment.State.WAITING || it.state == CashPayment.State.READY || !it.settled }
            .filter { it.kind == CashPayment.Kind.MOVED_IN || it.kind == CashPayment.Kind.MOVED_OUT }
        for (move in open) {
            val quote = move.quote ?: continue
            try {
                when (move.kind) {
                    CashPayment.Kind.MOVED_IN -> {
                        val state = wallet.pollMintQuote(quote).state
                        if (state == MintQuoteState.PAID) wallet.mint(quote)
                        if (state == MintQuoteState.PAID || state == MintQuoteState.ISSUED) mark(move.id, CashPayment.State.DONE)
                        if (state == MintQuoteState.EXPIRED || state == MintQuoteState.DOUBLE_SPEND_DETECTED) mark(move.id, CashPayment.State.FAILED)
                    }
                    CashPayment.Kind.MOVED_OUT -> when (wallet.pollMelt(quote).state) {
                        MeltState.CONFIRMED -> update(move.id) { it.copy(state = CashPayment.State.DONE, settled = true) }
                        MeltState.REFUNDED, MeltState.EXPIRED -> update(move.id) { it.copy(state = CashPayment.State.REFUNDED, settled = true) }
                        else -> {}
                    }
                    else -> {}
                }
            } catch (e: Exception) {
                // Tried again next time. Only a claim the owner is waiting on is worth reporting.
                if (move.state == CashPayment.State.READY) stuck = e
            }
        }
    }

    /**
     * Give Cash a wallet of its own, so it can't clash with another app's on the same words. The
     * cash in the main wallet has to be dealt with first, as this one can't spend it. Call
     * [askOwner] first.
     */
    suspend fun startOwn(number: Long) {
        finishMain(number)
        switchTo(number)
    }

    /**
     * Look for cash from before a restore, in the wallet for [number]. Garner only switches to it if
     * there's some, since a mistyped number opens an empty wallet. Call [askOwner] first.
     */
    suspend fun findOwn(number: Long, mint: String? = suggestedMint): Boolean {
        finishMain(number)
        if (mint == null) return false
        val before = shown.value
        ownDir.deleteRecursively()
        var found = false
        try {
            opened(number) { wallet, _ ->
                joinAndRestore(wallet, mint)
                found = wallet.refresh().totalUnspent.toULong() > 0uL
                // Inside, so nothing else can open Cash between finding it and switching to it.
                if (found) savings.keepCashOn(number)
            }
        } finally {
            if (!found) {
                ownDir.deleteRecursively()
                joinedUrl = null
                change { it.copy(grains = before.grains, cap = before.cap, mint = before.mint) }
            }
        }
        return found
    }

    /**
     * Put Cash back on the words, and look for any cash they hold. Garner switches only once the
     * mint has answered, since the words' keys may have been used elsewhere in the meantime. Call
     * [askOwner] first.
     */
    suspend fun stopOwn() {
        checkNotNull(savings.cashNumber) { "Cash is on your 24 words already." }
        finish("Take back any cash that nobody claimed and move the rest to Savings. Once it arrives, try this again.")
        val before = shown.value
        val url = joinedUrl
        var switched = false
        try {
            opened(null) { wallet, _ ->
                val mint = before.mint?.url ?: suggestedMint
                if (wallet.state.value.hasJoinedFederations) {
                    explain { wallet.restoreFederation() }
                } else if (mint != null) {
                    joinAndRestore(wallet, mint)
                }
                savings.keepCashOnWords()
                switched = true
            }
        } finally {
            if (!switched) {
                joinedUrl = url
                change { it.copy(grains = before.grains, cap = before.cap, mint = before.mint) }
            }
        }
        // Any leftover can still be reached: the words and the number make the same wallet again.
        ownDir.deleteRecursively()
    }

    /** Check that Cash can switch from the main wallet to the one for [number]. */
    private suspend fun finishMain(number: Long) {
        // Switching clears the way for a new wallet, which must never happen to one that's in use.
        check(savings.cashNumber == null) { "Cash already has its own number." }
        // It would open the same cash in two places.
        check(shown.value.devices.none { it.number == number }) { "That number belongs to a device you’ve added. Your Cash number is a different one." }
        finish("You already have Cash here from before. Take back any that nobody claimed and move the rest to Savings. Once it arrives, try this again.")
    }

    /** Check the wallet in use is finished with, or say [what] to do first. */
    private suspend fun finish(what: String) {
        // Moves that finished while the wallet was closed still need it opened once.
        if (!shown.value.finished) opened { _, _ -> }
        check(shown.value.finished) { what }
    }

    private fun switchTo(number: Long) {
        ownDir.deleteRecursively()
        savings.keepCashOn(number)
        joinedUrl = null
        change { it.copy(grains = 0uL, mint = null) }
    }

    /**
     * Give another device a number and make its code. Its wallet shares no keys with this one, so
     * the two can be used at once. Call [askOwner] first.
     */
    suspend fun addDevice(): DeviceCode = withDevices { wallet ->
        // Nothing else has used words made here, so counting up is safe, and easier to recover.
        if (savings.madeHere) {
            val made = explain { wallet.provisionNextSubSeed() }
            return@withDevices DeviceCode(made.subseedIndex, made.token)
        }
        val taken = wallet.provisionedSubSeeds().map { it.subseedIndex } + savings.cashNumber
        val number = generateSequence { randomNumber() }.first { it !in taken }
        DeviceCode(number, explain { wallet.deriveSubSeedToken(number) })
    }

    /** List a device from before a restore again, by its number. Call [askOwner] first. */
    suspend fun findDevice(number: Long) = withDevices { wallet ->
        // Its code would open the same cash in two places.
        check(number != savings.cashNumber) { "That’s this device’s own Cash number." }
        if (wallet.provisionedSubSeeds().any { it.subseedIndex == number }) return@withDevices
        explain { wallet.setSubSeedStatus(number, SubSeedSlotStatus.ACTIVE, FOUND) }
        Unit
    }

    /** Show a device's code again. Call [askOwner] first. */
    suspend fun deviceCode(device: Device): DeviceCode = withDevices { wallet ->
        DeviceCode(device.number, explain { wallet.deriveSubSeedToken(device.number) })
    }

    /** Stop using a device, for good. Its number is never used again. Call [askOwner] first. */
    suspend fun stopDevice(number: Long) = withDevices { wallet ->
        explain { wallet.setSubSeedStatus(number, SubSeedSlotStatus.RETIRED) }
        Unit
    }

    /** Forget the pocket on this device, along with the Savings wallet. The words or device code bring both back, with the Cash number if there is one. */
    fun remove() {
        mainDir.deleteRecursively()
        ownDir.deleteRecursively()
        file.delete()
        joinedUrl = null
        shown.value = CashView()
    }

    private fun now() = System.currentTimeMillis()

    private inline fun <T> explain(block: () -> T): T = try {
        block()
    } catch (e: ScrupleError) {
        throw problem(e)
    }

    /** What went wrong, in words the owner can act on. */
    private fun problem(e: ScrupleError): Exception = IllegalStateException(
        when (e) {
            is ScrupleError.InsufficientBalance -> "There isn't enough cash for that, counting the mint's fee."
            is ScrupleError.SoftBalanceCapExceeded -> "That would put more in Cash than its limit. Move some to Savings first, or raise the limit."
            is ScrupleError.TransportError, is ScrupleError.Timeout -> "The mint didn't answer. Check your connection and try again."
            is ScrupleError.WalletInUse -> "Cash is busy with something else. Try again in a moment."
            is ScrupleError.NetworkMismatch -> "That mint is on a different network from this wallet."
            is ScrupleError.InvalidFederation, is ScrupleError.InvalidAttestation -> "That mint's guardians didn't check out, so Garner won't use it."
            else -> if (tooFewGuardians(e.message.orEmpty())) {
                "Too few of the mint's guardians answered in time. Try again in a moment."
            } else {
                e.message
            }
        },
        e,
    )

    companion object {
        /** The ecash library has no error of its own for this, and words it as if the guardians disagreed. */
        internal fun tooFewGuardians(problem: String) = "insufficient" in problem && "guardians" in problem

        /** Marks a device in the encrypted file that was looked up after a restore. */
        private const val FOUND = "found"

        const val DEFAULT_MINT = "https://scruple.grownostr.org"

        /** The ecash file's password: made from the words or code it runs on, so only someone who has them can open it. */
        internal fun fileKey(phrase: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("garner-cash-file-v1".toByteArray())
            digest.update(phrase)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
