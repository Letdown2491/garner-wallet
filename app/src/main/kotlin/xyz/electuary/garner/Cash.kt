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
data class Mint(val url: String, val id: String, val threshold: Int, val guardians: Int, val names: List<String>)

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

/** What the screens show of the Cash pocket. It's kept on the phone, so it shows while the wallet is locked. */
data class CashView(
    val grains: ULong = 0uL,
    val cap: ULong = DEFAULT_CAP,
    val mint: Mint? = null,
    val payments: List<CashPayment> = emptyList(),
    /** The devices this wallet has made codes for. */
    val devices: List<Device> = emptyList(),
    /** Whether the number to give the next device is known. It isn't after a restore, until the owner says. */
    val numbered: Boolean = false,
) {
    val unclaimed get() = payments.filter { it.state == CashPayment.State.UNCLAIMED }
    val waiting get() = payments.filter { it.state == CashPayment.State.WAITING }

    /** Moves to Cash the mint has accepted, which need the owner to claim. */
    val ready get() = payments.filter { it.state == CashPayment.State.READY }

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
        .put("mint", mint?.let { JSONObject().put("url", it.url).put("id", it.id).put("threshold", it.threshold).put("guardians", it.guardians).put("names", JSONArray(it.names)) })
        .put("payments", JSONArray(payments.map(CashPayment::toJson)))
        .put("devices", JSONArray(devices.map(Device::toJson))).put("numbered", numbered)

    companion object {
        /** Mints are unaudited, so the pocket holds little to start with. 0.5 XSL. */
        const val DEFAULT_CAP = 50_000_000uL

        fun fromJson(o: JSONObject): CashView {
            val mint = o.optJSONObject("mint")?.let { m ->
                val names = m.getJSONArray("names")
                Mint(m.getString("url"), m.getString("id"), m.getInt("threshold"), m.getInt("guardians"), (0 until names.length()).map(names::getString))
            }
            val list = o.getJSONArray("payments")
            val devices = o.optJSONArray("devices") ?: JSONArray()
            return CashView(
                grains = o.getString("grains").toULong(),
                cap = o.getString("cap").toULong(),
                mint = mint,
                payments = (0 until list.length()).map { CashPayment.fromJson(list.getJSONObject(it)) },
                devices = (0 until devices.length()).map { Device.fromJson(devices.getJSONObject(it)) },
                numbered = o.optBoolean("numbered"),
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

/** Notes go inside the code, so they're kept short enough for the QR code to stay easy to scan. */
const val NOTE_LIMIT = 140

/**
 * Whether Garner will talk to a mint at [url]. The ecash library makes its own connections, which
 * Android's rule against unencrypted traffic doesn't reach, so Garner checks: https, or plain http
 * only to the phone itself for testing.
 */
fun isSafeMint(url: String): Boolean =
    url.startsWith("https://") || url.startsWith("http://127.0.0.1:") || url == "http://127.0.0.1"

/**
 * The Cash pocket: ecash held by a mint, on the same 24 words or device code as Savings. The ecash
 * wallet's file holds that secret, so it opens only for one action at a time, after the owner has
 * unlocked it, and closes straight after. The file also keeps the list of devices this wallet has
 * made codes for, whether or not there's any cash.
 */
class Cash(context: Context, private val savings: WalletRepo) {
    private val dir = File(context.filesDir, "cash")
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
     * first, unless [finish] is false because the block has nothing to do with cash.
     */
    private suspend fun <T> opened(finish: Boolean = true, block: suspend (ScrupleWallet, ByteArray) -> T): T = withContext(Dispatchers.IO) {
        busy.withLock {
            // Read once: the key only works for a few seconds after the owner unlocks it, and
            // talking to the mint can take longer than that.
            val phrase = savings.phrases.read()
            try {
                // The file is encrypted with a key made from the words, so opening it needs them too.
                val key = fileKey(phrase)
                val wallet = explain {
                    if (ScrupleWallet.exists(dir)) {
                        ScrupleWallet.open(dir, network, key)
                    } else {
                        dir.mkdirs()
                        val cap = Grains.of(shown.value.cap)
                        if (isDeviceCode(phrase)) {
                            ScrupleWallet.fromSubSeed(dir, network, String(phrase), key, cap)
                        } else {
                            ScrupleWallet.fromMnemonic(dir, network, String(phrase), key, cap)
                        }
                    }
                }
                try {
                    // The library can't tell that Garner made these words, so it takes them for restored
                    // ones, whose device numbers might be in use already.
                    if (savings.madeHere && !wallet.isSubSeedAllocationConfirmed()) wallet.confirmNextSubSeedIndex(1)
                    if (finish) {
                        if (wallet.state.value.hasPendingOperations) runCatching { wallet.recoverPending() }
                        finishMoves(wallet)
                    }
                    block(wallet, phrase)
                } finally {
                    runCatching { remember(wallet) }
                    wallet.close()
                }
            } finally {
                phrase.fill(0)
            }
        }
    }

    /** Keep what the screens need, so they can show it while the wallet is closed. */
    private suspend fun remember(wallet: ScrupleWallet) {
        val snap = wallet.refresh()
        val fed: FederationSummary? = snap.primaryFederation
        val devices = wallet.provisionedSubSeeds().map {
            val state = when (it.status) {
                SubSeedSlotStatus.ACTIVE -> Device.State.IN_USE
                SubSeedSlotStatus.RETIRED -> Device.State.RETIRED
                SubSeedSlotStatus.COMPROMISED -> Device.State.LOST
            }
            Device(it.subseedIndex, it.label, state)
        }
        val numbered = wallet.isSubSeedAllocationConfirmed()
        change { shown ->
            shown.copy(
                devices = devices,
                numbered = numbered,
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
                    )
                },
            )
        }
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
     * Give the next device a number and make its code. Its wallet shares no keys with this one, so
     * the two can be used at once. Call [askOwner] first.
     */
    suspend fun addDevice(name: String): DeviceCode = opened(finish = false) { wallet, _ ->
        val made = explain { wallet.provisionNextSubSeed(PaymentLink.clean(name, DEVICE_NAME_LIMIT)) }
        DeviceCode(made.subseedIndex, made.label, made.token)
    }

    /**
     * After a restore, take the owner's word for the [highest] device number in use, so no number is
     * given out twice. Those devices are listed again, and their codes can be shown. Call [askOwner]
     * first.
     */
    suspend fun startNumbers(highest: Long) = opened(finish = false) { wallet, _ ->
        // Listed first: if this stops halfway, the number still isn't confirmed and Garner asks again.
        val known = wallet.provisionedSubSeeds().map { it.subseedIndex }.toSet()
        for (number in 1..highest) if (number !in known) explain { wallet.deriveSubSeedToken(number) }
        explain { wallet.confirmNextSubSeedIndex(highest + 1) }
        Unit
    }

    /** Show a device's code again. Call [askOwner] first. */
    suspend fun deviceCode(device: Device): DeviceCode = opened(finish = false) { wallet, _ ->
        DeviceCode(device.number, device.name, explain { wallet.deriveSubSeedToken(device.number) })
    }

    /** Mark a device as retired or lost, for good. Its number is never used again. Call [askOwner] first. */
    suspend fun stopDevice(number: Long, lost: Boolean) = opened(finish = false) { wallet, _ ->
        val status = if (lost) SubSeedSlotStatus.COMPROMISED else SubSeedSlotStatus.RETIRED
        explain { wallet.setSubSeedStatus(number, status) }
        Unit
    }

    /** Forget the pocket on this phone, along with the Savings wallet. The words or device code bring both back. */
    fun remove() {
        dir.deleteRecursively()
        file.delete()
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

        const val DEFAULT_MINT = "https://scruple.grownostr.org"

        /** The ecash file's password: made from the words, so only someone who has them can open it. */
        internal fun fileKey(phrase: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("garner-cash-file-v1".toByteArray())
            digest.update(phrase)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
