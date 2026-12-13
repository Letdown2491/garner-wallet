package xyz.electuary.example

import android.content.Context
import android.util.AtomicFile
import java.io.File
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
import xyz.electuary.Account
import xyz.electuary.Balance
import xyz.electuary.HistoryEntry
import xyz.electuary.HttpServer
import xyz.electuary.Network
import xyz.electuary.Payment
import xyz.electuary.Progress
import xyz.electuary.ProgressListener
import xyz.electuary.SendAmount
import xyz.electuary.Sent
import xyz.electuary.StreamAction
import xyz.electuary.SyncReport
import xyz.electuary.Wallet
import xyz.electuary.WalletException
import xyz.electuary.feeRates

/** What the screens show of the wallet. */
data class WalletView(
    val balance: Balance,
    val history: List<HistoryEntry>,
    val address: String?,
    val tipHeight: ULong?,
    /** Payments this wallet sent that haven't confirmed. */
    val pending: List<String>,
    /** What the sync is doing, or null when there isn't one. */
    val syncing: String? = null,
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
        get() = settings.getString("servers", DEFAULT_SERVER)!!.lines()
        set(urls) {
            urls.forEach(::connect)  // throws if one can't be used
            require(urls.isNotEmpty()) { "Enter at least one server" }
            settings.edit().putString("servers", urls.joinToString("\n")).apply()
        }

    init {
        // The wallet opens locked. Only signing needs the phrase.
        if (file.baseFile.exists()) {
            wallet = Wallet.openLocked(file.readFully())
            refresh()
        }
    }

    private fun connect(url: String) = HttpServer(url, allowUnencrypted = network == Network.DEVNET)

    /** Store a new or restored wallet. Call [askOwner] first. */
    suspend fun add(phrase: ByteArray, network: Network, birthday: ULong?) = withContext(Dispatchers.Default) {
        val new = Wallet.create(phrase, network, birthday)
        phrases.store(phrase)
        val server = if (network == Network.DEVNET) DEVNET_SERVER else DEFAULT_SERVER
        settings.edit().putString("network", network.name).putString("servers", server).commit()
        wallet = new
        save()
        refresh()
        // Synced once with its keys, so it has every address it needs to start with.
        startSync().invokeOnCompletion { new.lock() }
    }

    /** Remove the wallet from this phone. Only its recovery phrase can bring it back. */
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
        shown.update { it?.copy(syncing = "Connecting", problem = null) }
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
            shown.update { it?.copy(warnings = report.warnings, needsUnlock = report.needsUnlock) }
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

    /** Unlock the wallet for as long as [block] runs. Call [askOwner] first. */
    private suspend fun <T> unlocked(block: suspend (Wallet) -> T): T {
        val wallet = wallet!!
        val phrase = phrases.read()
        try {
            wallet.unlock(phrase)
            return block(wallet)
        } finally {
            wallet.lock()
            phrase.fill(0)
        }
    }

    /** Sync with the keys, to look for more addresses. Call [askOwner] first. */
    suspend fun syncUnlocked() {
        sync?.cancelAndJoin()
        unlocked { startSync().await() }
    }

    /** Build and sign a payment, without sending it. Call [askOwner] first. */
    suspend fun prepare(address: String, amount: SendAmount): Payment = change {
        val rate = feeRates(connect(servers.first())).normal
        unlocked { it.preparePayment(address, amount, rate) }
    }

    /** Send a payment. If this throws [WalletException.Unsure], it may have been sent. */
    suspend fun send(payment: Payment): Sent = change { it.submit(servers.map(::connect), payment) }

    suspend fun sendAgain(txid: String): Sent = change { it.resubmit(servers.map(::connect), txid) }

    /** Take in a message from the live stream. */
    suspend fun onStreamMessage(message: ByteArray) {
        val wallet = wallet ?: return
        when (val action = wallet.onStreamMessage(message)) {
            is StreamAction.Nothing -> {}
            is StreamAction.Changed -> {
                save()
                refresh()
            }
            is StreamAction.Sync -> syncIn(action.afterMs.toLong())
            is StreamAction.Warn -> shown.update { it?.copy(warnings = it.warnings + action.text) }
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
        val fresh = WalletView(
            balance = wallet.balance(account),
            history = wallet.history(account).reversed(),
            address = runCatching { wallet.receiveAddress(account) }.getOrNull(),
            tipHeight = wallet.tipHeight(),
            pending = wallet.pending(),
        )
        shown.update {
            fresh.copy(
                syncing = it?.syncing,
                problem = it?.problem,
                warnings = it?.warnings.orEmpty(),
                needsUnlock = it?.needsUnlock ?: false,
            )
        }
    }

    private fun describe(p: Progress): String = when (p) {
        is Progress.Servers -> "Comparing servers"
        is Progress.Headers -> "Headers ${p.done} of ${p.total}"
        is Progress.Keys -> "Deriving addresses"
        is Progress.Blocks -> "Blocks ${p.done} of ${p.total}"
        is Progress.Mempool -> "Unconfirmed payments"
    }

    companion object {
        const val DEFAULT_SERVER = "https://node1.electuary.xyz"
        const val DEVNET_SERVER = "http://127.0.0.1:8750"
    }
}
