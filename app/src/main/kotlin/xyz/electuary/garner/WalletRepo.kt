package xyz.electuary.garner

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import xyz.electuary.Account
import xyz.electuary.Balance
import xyz.electuary.FeeBump
import xyz.electuary.HistoryEntry
import xyz.electuary.HttpServer
import xyz.electuary.Network
import xyz.electuary.Payment
import xyz.electuary.Progress
import xyz.electuary.ProgressListener
import xyz.electuary.SendAmount
import xyz.electuary.ServerException
import xyz.electuary.Sent
import xyz.electuary.StreamAction
import xyz.electuary.SyncReport
import xyz.electuary.Wallet
import xyz.electuary.WalletException
import xyz.electuary.deviceCodeNumber
import xyz.electuary.feeRates

/** What a sync is doing, and how much of it is done, from 0 to 1, if that's known. */
data class Syncing(val doing: String, val done: Float? = null)

/** What's known about one of the wallet's servers. */
sealed interface ServerState {
    data object Checking : ServerState
    data class Answers(val tipHeight: ULong, val agrees: Boolean?) : ServerState
    data class Broken(val problem: String) : ServerState
}

/** A server from the public list on electuary.xyz. */
data class Listed(val url: String, val operator: String)

enum class Fee { LOW, NORMAL, PRIORITY }

/** How often Garner looks for payments while closed. Android won't run it more often than every 15 minutes. */
enum class Checks(val minutes: Long, val label: String) {
    OFF(0, "Off"),
    QUARTER_HOUR(15, "Every 15 minutes"),
    HOUR(60, "Every hour"),
    SIX_HOURS(360, "Every 6 hours"),
    DAY(1440, "Once a day"),
}

/** What the screens show of the wallet. */
data class WalletView(
    val balance: Balance,
    val history: List<HistoryEntry>,
    val address: String?,
    val tipHeight: ULong?,
    /** Payments that may not have reached a server, so it's worth offering to send them again. */
    val unsure: Set<String>,
    /** Payments this wallet sent that haven't confirmed, so their fees can still be raised. */
    val pending: Set<String>,
    /** What the sync is doing, or null when there isn't one. */
    val syncing: Syncing? = null,
    /** How many servers agreed at the last sync, or null before the first one since the app started. */
    val agreed: Int? = null,
    val problem: String? = null,
    val warnings: List<String> = emptyList(),
    /** Whether the wallet needs its phrase to look for more addresses. */
    val needsUnlock: Boolean = false,
)

/**
 * The app's one wallet. The screens, the live stream and background work all go through here, so
 * nothing else has to think about saving, or about two things changing the wallet at once.
 */
class WalletRepo(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val file = AtomicFile(File(context.filesDir, "wallet"))
    private val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val phrases = PhraseVault(context)

    @Volatile
    private var wallet: Wallet? = null

    private var unsure: Set<String>
        get() = settings.getStringSet("unsure", emptySet())!!
        set(txids) = settings.edit().putStringSet("unsure", txids).apply()

    /** Whether to keep amounts off the screen and out of notifications. */
    var hidden: Boolean
        get() = settings.getBoolean("hidden", false)
        set(on) = settings.edit().putBoolean("hidden", on).apply()

    /** Whether amounts are shown and typed in XSL or grains. */
    var unit: Denomination
        get() = Denomination.entries.find { it.name == settings.getString("unit", null) } ?: Denomination.XSL
        set(chosen) = settings.edit().putString("unit", chosen.name).apply()

    /** How often to look for payments in the background and say when one arrives. */
    var checks: Checks
        get() = Checks.entries.find { it.name == settings.getString("checks", null) }
            // Before 0.3.0 this was only on or off, and on meant every six hours.
            ?: if (settings.getBoolean("notify", true)) Checks.SIX_HOURS else Checks.OFF
        set(chosen) = settings.edit().putString("checks", chosen.name).apply()

    val notifies: Boolean get() = checks != Checks.OFF

    /** Whether another app uses this wallet's words for Cash, as far as the owner has said. */
    val words: WordsUse
        get() = WordsUse.entries.find { it.name == settings.getString("words", null) }
            // Useless without its number, so Garner asks again.
            ?.takeUnless { it == WordsUse.ELSEWHERE && settings.getLong("cashNumber", 0) == 0L }
            ?: WordsUse.UNKNOWN

    /** The number Cash runs on, if it has a wallet of its own. It can't be found again from the words. */
    val cashNumber: Long? get() = settings.getLong("cashNumber", 0).takeIf { words == WordsUse.ELSEWHERE }

    /** Stored at once: Cash must never open on the wrong keys because Garner stopped here. */
    fun keepCashOnWords() = settle(WordsUse.ONLY_HERE, null)

    fun keepCashOn(number: Long) = settle(WordsUse.ELSEWHERE, number)

    private fun settle(use: WordsUse, number: Long?) {
        val edit = settings.edit().putString("words", use.name)
        if (number != null) edit.putLong("cashNumber", number)
        check(edit.commit()) { "Garner couldn't save that. Check the device has space left." }
    }

    /** The number to suggest for Cash. The same one each time, in case it's been written down already. */
    fun offerCashNumber(): Long = settings.getLong("offeredNumber", 0).takeIf { it > 0 }
        ?: randomNumber().also { settings.edit().putLong("offeredNumber", it).commit() }

    /** Whether Garner made this wallet's words itself, so no other wallet can have made device codes from them. */
    val madeHere: Boolean get() = settings.getBoolean("madeHere", false)

    /** This device's number if its wallet runs on a device code, or null if it has the words. */
    val device: Long? get() = settings.getLong("device", 0).takeIf { it > 0 }

    /** Null while there's no wallet. */
    val view: StateFlow<WalletView?> get() = shown
    private val shown = MutableStateFlow<WalletView?>(null)

    /** Held by whatever is changing the wallet: a sync, a payment, or a message from the stream. */
    private val changing = Mutex()
    private var sync: Deferred<SyncReport>? = null
    private var nextSync: Job? = null

    val network: Network
        get() = Network.valueOf(settings.getString("network", Network.MAINNET.name)!!)

    var servers: List<String>
        get() = settings.getString("servers", null)?.lines() ?: PUBLIC_SERVERS
        set(urls) {
            require(urls.isNotEmpty()) { "The wallet needs at least one server. Add another before you remove this one." }
            settings.edit().putString("servers", urls.joinToString("\n")).apply()
        }

    init {
        // The wallet opens locked. Only signing needs the phrase.
        if (file.baseFile.exists()) {
            wallet = Wallet.openLocked(file.readFully())
            refresh()
        }
    }

    /** Check that a server works, and agrees with what the wallet holds. */
    suspend fun check(url: String): ServerState = withContext(Dispatchers.Default) {
        try {
            val found = wallet!!.checkServer(connect(url))
            ServerState.Answers(found.tipHeight, found.agrees)
        } catch (e: WalletException) {
            ServerState.Broken(e.message ?: "It didn't answer")
        } catch (e: IllegalArgumentException) {
            ServerState.Broken("That isn't a server address. They look like https://node1.electuary.xyz.")
        }
    }

    /** The public list of servers. Empty if it can't be fetched. */
    suspend fun listed(): List<Listed> = withContext(Dispatchers.IO) {
        try {
            val list = JSONArray(String(HttpServer("https://electuary.xyz").get("/servers.json")))
            (0 until list.length()).map(list::getJSONObject).map { Listed(it.getString("url"), it.getString("operator")) }
        } catch (e: ServerException) {
            emptyList()
        } catch (e: JSONException) {
            emptyList()
        }
    }

    private fun connect(url: String) = HttpServer(url, allowUnencrypted = network == Network.DEVNET)

    /**
     * Store a wallet: a new one if [madeHere], or one from words or a device code the owner typed,
     * in the form [tidySecret] gives. Only typed words might be in use elsewhere, so those are asked
     * about later. Call [askOwner] first.
     */
    suspend fun add(phrase: ByteArray, network: Network, birthday: ULong?, madeHere: Boolean = false) = withContext(Dispatchers.Default) {
        val new = Wallet.create(phrase, network, birthday)
        val device = if (isDeviceCode(phrase)) deviceCodeNumber(phrase).toLong() else 0
        phrases.store(phrase)
        val start = if (network == Network.DEVNET) listOf(DEVNET_SERVER) else PUBLIC_SERVERS
        settings.edit().putString("network", network.name).putString("servers", start.joinToString("\n"))
            .putString("words", (if (madeHere || device > 0) WordsUse.ONLY_HERE else WordsUse.UNKNOWN).name).putBoolean("madeHere", madeHere).putLong("device", device)
            .commit()
        wallet = new
        save()
        refresh()
        // Synced once with its keys, so it has every address it needs to start with.
        startSync().invokeOnCompletion { new.lock() }
    }

    /** Remove the wallet from this device. Only its words or device code can bring it back. */
    suspend fun remove() {
        nextSync?.cancel()
        sync?.cancelAndJoin()
        changing.withLock {
            wallet?.close()
            wallet = null
            file.delete()
            phrases.delete()
            settings.edit().clear().commit()
            shown.value = null
        }
    }

    /** Start a sync, or join the one that's running. */
    @Synchronized
    fun startSync(): Deferred<SyncReport> {
        sync?.takeIf { it.isActive }?.let { return it }
        nextSync?.cancel()
        return scope.async { changing.withLock { runSync(wallet!!) } }.also { sync = it }
    }

    private suspend fun runSync(wallet: Wallet): SyncReport {
        shown.update { it?.copy(syncing = Syncing("Connecting"), problem = null) }
        val listener = object : ProgressListener {
            private var saved = System.nanoTime()

            override fun onProgress(progress: Progress) {
                shown.update { it?.copy(syncing = describe(progress)) }
                // Android can kill the app at any moment, so don't leave it all to the end.
                if (System.nanoTime() - saved > 15_000_000_000) {
                    save()
                    saved = System.nanoTime()
                }
            }
        }
        try {
            val report = wallet.sync(servers.map(::connect), listener)
            shown.update { it?.copy(warnings = report.warnings, agreed = report.agreed.size, needsUnlock = report.needsUnlock) }
            return report
        } catch (e: WalletException) {
            shown.update { it?.copy(problem = e.message) }
            throw e
        } finally {
            // Saved even if it failed or was cancelled: the next sync carries on from here.
            save()
            refresh()
            shown.update { it?.copy(syncing = null) }
        }
    }

    /** Stop any sync, change the wallet, and save it. Stopping a sync loses nothing. */
    private suspend fun <T> change(block: suspend (Wallet) -> T): T = withContext(Dispatchers.Default) {
        sync?.cancelAndJoin()
        changing.withLock {
            try {
                block(wallet!!)
            } finally {
                save()
                refresh()
            }
        }
    }

    /** Unlock the wallet for as long as [block] runs. Call [askOwner] first, unless [phrase] is given. */
    private suspend fun <T> unlocked(phrase: ByteArray? = null, block: suspend (Wallet) -> T): T {
        val wallet = wallet!!
        val words = phrase ?: phrases.read()
        try {
            wallet.unlock(words)
            return block(wallet)
        } finally {
            wallet.lock()
            if (phrase == null) words.fill(0)
        }
    }

    /** Check the whole chain again. Pending payments and addresses stay. */
    suspend fun rescan() {
        change { it.rescan() }
        startSync()
    }

    /** Sync with the keys, to look for more addresses. Call [askOwner] first. */
    suspend fun syncUnlocked() {
        sync?.cancelAndJoin()
        unlocked { startSync().await() }
    }

    /** The going rate. Get it before [askOwner], as the phrase can only be read for a few seconds after. */
    suspend fun rate(fee: Fee): ULong = withContext(Dispatchers.Default) {
        val rates = feeRates(servers.map(::connect))
        when (fee) {
            Fee.LOW -> rates.minimum
            Fee.NORMAL -> rates.normal
            Fee.PRIORITY -> rates.priority
        }
    }

    /** Build and sign a payment, without sending it. Call [askOwner] first. */
    suspend fun prepare(address: String, amount: SendAmount, rate: ULong): Payment =
        change { unlocked { it.preparePayment(address, amount, rate) } }

    /** Build and sign a payment with a [phrase] that's been read already, as moving to Cash does. */
    internal suspend fun prepare(address: String, amount: SendAmount, rate: ULong, phrase: ByteArray): Payment =
        change { unlocked(phrase) { it.preparePayment(address, amount, rate) } }

    /** Send a payment. If this throws [WalletException.Unsure], it may have been sent. */
    suspend fun send(payment: Payment): Sent = change {
        try {
            it.submit(servers.map(::connect), payment)
        } catch (e: WalletException.Unsure) {
            unsure += payment.details().txid
            throw e
        }
    }

    /** Build and sign a higher fee for a payment that's stuck, without sending it. Call [askOwner] first. */
    suspend fun prepareBump(txid: String, rate: ULong): FeeBump = change { unlocked { it.prepareBump(txid, rate) } }

    suspend fun send(bump: FeeBump): Sent = change { it.submitBump(servers.map(::connect), bump) }

    suspend fun sendAgain(txid: String): Sent = change {
        it.resubmit(servers.map(::connect), txid).also { unsure -= txid }
    }

    /** Take in a message from the live stream. */
    suspend fun onStreamMessage(message: ByteArray) {
        if (!changing.tryLock()) {
            // Something is changing the wallet. Catch up with a sync afterwards, rather than get in
            // the way of a payment.
            syncIn(Random.nextLong(2_000, 10_000))
            return
        }
        try {
            wallet?.let { take(it, message) }
        } finally {
            changing.unlock()
        }
    }

    private fun take(wallet: Wallet, message: ByteArray) {
        when (val action = wallet.onStreamMessage(message)) {
            is StreamAction.Nothing -> {}
            is StreamAction.Changed -> {
                save()
                refresh()
            }
            is StreamAction.Sync -> syncIn(action.afterMs.toLong())
            is StreamAction.Warn -> shown.update { it?.copy(warnings = (it.warnings + action.text).distinct()) }
        }
    }

    /** One sync covers everything before it, so there's no need for a second while one is due. */
    @Synchronized
    private fun syncIn(milliseconds: Long) {
        if (nextSync?.isActive == true) return
        nextSync = scope.launch {
            delay(milliseconds)
            sync?.join()  // one that's running may have started too early to see the change
            startSync()
        }
    }

    @Synchronized
    private fun save() {
        val bytes = wallet?.save() ?: return
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun refresh() {
        val wallet = wallet ?: return
        val account = Account.Main
        val pending = wallet.pending().toSet()
        val fresh = WalletView(
            balance = wallet.balance(account),
            history = wallet.history(account).reversed(),
            address = runCatching { wallet.receiveAddress(account) }.getOrNull(),
            tipHeight = wallet.tipHeight(),
            unsure = unsure intersect pending,
            pending = pending,
        )
        shown.update {
            fresh.copy(
                syncing = it?.syncing,
                agreed = it?.agreed,
                problem = it?.problem,
                warnings = it?.warnings.orEmpty(),
                needsUnlock = it?.needsUnlock ?: false,
            )
        }
    }

    private fun describe(p: Progress): Syncing = when (p) {
        is Progress.Servers -> Syncing("Connecting")
        is Progress.Headers -> Syncing("Checking blocks", share(p.done.toLong(), p.total.toLong()))
        is Progress.Keys -> Syncing("Making addresses")
        is Progress.Blocks -> Syncing("Fetching payments", share(p.done.toLong(), p.total.toLong()))
        is Progress.Mempool -> Syncing("Looking for new payments")
    }

    private fun share(done: Long, total: Long) = if (total > 0) done.toFloat() / total else null

    companion object {
        /** Where a wallet starts: two servers run by different people, so one can catch the other lying. */
        val PUBLIC_SERVERS = listOf("https://node1.electuary.xyz", "https://electuary.ruxit.tech")
        const val DEVNET_SERVER = "http://127.0.0.1:8750"
    }
}
