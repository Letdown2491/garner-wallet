package xyz.electuary.garner

import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import xyz.electuary.FeeBump
import xyz.electuary.Network
import xyz.electuary.Payment
import xyz.electuary.SendAmount
import xyz.electuary.WalletException
import xyz.electuary.checkAddress
import xyz.electuary.newPhrase
import xyz.electuary.newWalletBirthday

enum class Screen(val parent: Screen?) {
    HOME(null),
    NEW_PHRASE(HOME),
    RESTORE(HOME),
    SCAN_CODE(RESTORE),
    RECEIVE(HOME),
    SEND(HOME),
    SCAN_ADDRESS(SEND),
    REVIEW(SEND),
    PAYMENT(HOME),
    BUMP(PAYMENT),
    SETTINGS(HOME),
    PHRASE(SETTINGS),
    OWN_CODE(SETTINGS),
    ANOTHER_DEVICE(SETTINGS),
    DEVICES(ANOTHER_DEVICE),
    FIND_DEVICE(DEVICES),
    DEVICE(DEVICES),
    DEVICE_CODE(DEVICES),
    CHECKS(SETTINGS),
    SERVERS(SETTINGS),
    ADD_SERVER(SERVERS),
    SCAN_SERVER(ADD_SERVER),
    CASH(HOME),
    MINT(CASH),
    SAVINGS(HOME),
    SCAN_CASH(RECEIVE),
    MOVE(HOME),
    SEND_CASH(HOME),
    CASH_SENT(CASH),
    CLAIM(HOME),
}

/** What Garner is asking before Cash is used for the first time on words that were typed in. */
enum class Asking {
    SHARED,
    NEW_NUMBER,
    OLD_NUMBER,
}

/** What has to outlive a rotation: the screen, what's typed, and work that's half done. */
class AppModel(app: Application) : AndroidViewModel(app) {
    val repo = (app as GarnerApp).repo
    val cash = (app as GarnerApp).cash
    var screen by mutableStateOf(Screen.HOME)
        private set
    var busy by mutableStateOf(false)
        private set

    /** The result of the last action, good or bad. */
    var message by mutableStateOf<String?>(null)
        private set
    var phrase by mutableStateOf<ByteArray?>(null)
        private set
    var payment by mutableStateOf<Payment?>(null)
        private set

    var bump by mutableStateOf<FeeBump?>(null)
        private set

    /** The payment on the details screen. */
    var selected by mutableStateOf<String?>(null)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var hidden by mutableStateOf(repo.hidden)
        private set
    var unit by mutableStateOf(repo.unit)
        private set

    var to by mutableStateOf("")
    var amount by mutableStateOf("")
    var all by mutableStateOf(false)
    var fee by mutableStateOf(Fee.NORMAL)

    /** A note to go with cash. */
    var note by mutableStateOf("")

    /** Which way Move between pockets goes: into Cash, or back to Savings. */
    var intoCash by mutableStateOf(true)

    /** The sent payment whose code is on screen, to hand over. */
    var made by mutableStateOf<String?>(null)
        private set

    /** Cash someone handed over, waiting to be claimed. */
    var claiming by mutableStateOf<CashCode?>(null)
        private set

    var mintUrl by mutableStateOf("")

    /** The words or device code being typed, scanned or pasted to restore a wallet. Never saved. */
    var typedSecret by mutableStateOf("")

    /** A device code on screen. */
    var shownCode by mutableStateOf<DeviceCode?>(null)
        private set

    /** Whether the code on screen was just made, so its number needs writing down. */
    var codeIsNew by mutableStateOf(false)
        private set

    /** The number of the device on the details screen. */
    var device by mutableStateOf<Long?>(null)
        private set

    /** A question to settle before anything else. The screen underneath stays as it was. */
    var asking by mutableStateOf<Asking?>(null)
        private set

    /** A Cash number that was looked up and had no cash, so it may be mistyped. */
    var emptyNumber by mutableStateOf<Long?>(null)
        private set
    private var afterAnswer: Screen? = null

    /** A line saying something worked, which goes away by itself. */
    var toast by mutableStateOf<String?>(null)
        private set
    private var toastJob: Job? = null

    private fun say(text: String) {
        toast = text
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(4_000)
            toast = null
        }
    }

    /** The link that filled in the payment, for what it says about it. */
    var fromLink by mutableStateOf<PaymentLink?>(null)
        private set

    /** A payment link that came in at a bad moment, kept until the wallet is ready for it. */
    var waiting by mutableStateOf<String?>(null)
        private set

    var servers by mutableStateOf(emptyMap<String, ServerState>())
        private set
    var listed by mutableStateOf(emptyList<Listed>())
        private set
    var newServer by mutableStateOf("")
        private set
    var newServerState by mutableStateOf<ServerState?>(null)
        private set
    var checks by mutableStateOf(repo.checks)
        private set

    fun show(next: Screen) {
        if (busy) return
        phrase?.fill(0)
        phrase = if (next == Screen.NEW_PHRASE) newPhrase() else null
        if (next != Screen.REVIEW) payment = null
        if (next != Screen.BUMP) bump = null
        if (next == Screen.HOME) {
            to = ""
            amount = ""
            all = false
            fee = Fee.NORMAL
            fromLink = null
            note = ""
            intoCash = true
        }
        if (next != Screen.CASH_SENT) made = null
        if (next != Screen.CLAIM) claiming = null
        if (next != Screen.RESTORE && next != Screen.SCAN_CODE) typedSecret = ""
        if (next != Screen.DEVICE_CODE && next != Screen.OWN_CODE) shownCode = null
        asking = null
        if (next == Screen.SERVERS) checkServers()
        if (next == Screen.ADD_SERVER && screen == Screen.SERVERS) {
            typeServer("")
            viewModelScope.launch { listed = repo.listed() }
        }
        message = null
        screen = next
    }

    /** Run [block] unless something else is running, and show what goes wrong. */
    private fun act(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: e.toString()
            } finally {
                busy = false
            }
        }
    }

    private fun goTo(next: Screen) {
        busy = false
        show(next)
    }

    fun create(activity: FragmentActivity, network: Network) = act {
        val phrase = phrase ?: return@act
        if (protect(activity)) {
            repo.add(phrase, network, newWalletBirthday(network), madeHere = true)
            goTo(Screen.HOME)
        }
    }

    /** Restore from the words or device code that's been typed. */
    fun restore(activity: FragmentActivity, birthday: ULong?, network: Network) = act {
        val phrase = tidySecret(typedSecret).toByteArray()
        try {
            if (protect(activity)) {
                repo.add(phrase, network, birthday)
                goTo(Screen.HOME)
            }
        } finally {
            phrase.fill(0)
        }
    }

    fun scannedCode(text: String) {
        show(Screen.RESTORE)
        typedSecret = text.trim()
    }

    private suspend fun protect(activity: FragmentActivity): Boolean {
        check(repo.phrases.canProtect()) {
            "Set a screen lock on this device first. It's what protects the wallet."
        }
        return askOwner(activity, "Protect the wallet")
    }

    /** Show the words, or the device code if that's what this device runs on. */
    fun showPhrase(activity: FragmentActivity) = act {
        val number = repo.device
        if (!askOwner(activity, if (number == null) "Show the recovery phrase" else "Show the device code")) return@act
        val secret = repo.phrases.read()
        if (number == null) {
            goTo(Screen.PHRASE)
            phrase = secret
        } else {
            goTo(Screen.OWN_CODE)
            showing(DeviceCode(number, String(secret)), new = false)
            secret.fill(0)
        }
    }

    private fun showing(code: DeviceCode, new: Boolean) {
        shownCode = code
        codeIsNew = new
    }

    /**
     * Whether it's settled which keys Cash runs on. If the owner was never asked, this asks, and
     * [then] is where the answer leads.
     */
    private fun cashIsSettled(then: Screen? = null): Boolean {
        if (repo.words != WordsUse.UNKNOWN) return true
        message = null
        afterAnswer = then
        asking = Asking.SHARED
        return false
    }

    /** Open Cash. If it's never been used here, settle the question first, as there's nothing to see yet. */
    fun openCash() {
        val unused = cash.view.value.let { it.mint == null && it.payments.isEmpty() }
        if (!unused || cashIsSettled(Screen.CASH)) show(Screen.CASH)
    }

    fun onlyHere() = act {
        repo.keepCashOnWords()
        answered()
    }

    fun ask(next: Asking) {
        if (busy) return
        message = null
        emptyNumber = null
        asking = next
    }

    /** Give Cash its own wallet, once its number has been written down. */
    fun useNumber(activity: FragmentActivity, number: Long) = act {
        if (askOwner(activity, "Set up Cash")) {
            cash.startOwn(number)
            answered()
        }
    }

    fun findCash(activity: FragmentActivity, number: Long) = act {
        emptyNumber = null
        if (!askOwner(activity, "Look for your Cash")) return@act
        if (cash.findOwn(number)) {
            answered()
            say("Your Cash is back")
        } else {
            emptyNumber = number
        }
    }

    /** Give up Cash's own number and go back to the words. */
    fun stopNumber(activity: FragmentActivity) = act {
        if (askOwner(activity, "Put Cash back on your words")) {
            cash.stopOwn()
            goTo(Screen.CASH)
            say("Cash is back on your 24 words")
        }
    }

    private fun answered() {
        val next = afterAnswer
        dismissQuestion()
        next?.let(::goTo)
    }

    /** Back from a question: from a number to the first question, and from that to the screen underneath. */
    fun leaveQuestion() {
        if (busy) return
        if (asking == Asking.SHARED) dismissQuestion() else ask(Asking.SHARED)
    }

    private fun dismissQuestion() {
        asking = null
        afterAnswer = null
        emptyNumber = null
        message = null
    }

    fun showDevice(number: Long) {
        show(Screen.DEVICE)
        device = number
    }

    fun addDevice(activity: FragmentActivity) = act {
        if (askOwner(activity, "Make a code")) {
            val made = cash.addDevice()
            goTo(Screen.DEVICE_CODE)
            showing(made, new = true)
        }
    }

    fun findDevice(activity: FragmentActivity, number: Long) = act {
        if (askOwner(activity, "Find a device")) {
            cash.findDevice(number)
            busy = false
            showDevice(number)
        }
    }

    fun showCode(activity: FragmentActivity, device: Device) = act {
        if (askOwner(activity, "Show the code")) {
            val code = cash.deviceCode(device)
            goTo(Screen.DEVICE_CODE)
            showing(code, new = false)
        }
    }

    fun stopDevice(activity: FragmentActivity, device: Device) = act {
        if (askOwner(activity, "Stop using a device")) cash.stopDevice(device.number)
    }

    fun typeAddress(text: String) {
        to = text.filterNot(Char::isWhitespace)
        fromLink = null
    }

    /** Fill in Send from a pasted or scanned code, which may be an address or a payment link. */
    fun entered(text: String) {
        // Cash someone handed over goes straight to Claim, which says what it is before anything happens.
        readCashCode(text)?.let { code ->
            show(Screen.CLAIM)
            claiming = code
            return
        }
        // A device code can spend money, so it doesn't belong in a box for addresses.
        if (looksLikeDeviceCode(text)) {
            show(Screen.SEND)
            message = "That’s a device code, not an address. It sets up a wallet on another device."
            return
        }
        val link = try {
            PaymentLink.parse(text)
        } catch (e: BadLink) {
            show(Screen.SEND)
            message = e.message
            return
        }
        show(Screen.SEND)
        if (link == null) {
            typeAddress(text)
            return
        }
        if ((link.grains ?: 0uL) > MOST_GRAINS) {
            message = "The amount in this link is more than any wallet can pay."
            return
        }
        if (link.legacy && repo.network != Network.MAINNET) {
            message = "This link uses an old kind of address, which Garner only accepts on mainnet."
            return
        }
        // Only fills in the payment. Nothing is signed or sent until the owner reviews it.
        // checkAddress turns an old hex address into the usual form, which is what gets shown.
        val address = try {
            checkAddress(link.address, repo.network).address
        } catch (e: WalletException) {
            val other = networkOf(link.address)
            message = if (other != null && other != repo.network) {
                "This link is for a ${other.name.lowercase()} wallet, and this one is on ${repo.network.name.lowercase()}."
            } else {
                "The address in this link isn’t valid."
            }
            return
        }
        to = address
        amount = link.grains?.let(unit::forInput) ?: ""
        all = false
        fromLink = link
    }

    /** A link another app opened. It waits if a wallet is being made or a payment is being checked. */
    fun opened(link: String) {
        // An app can start Garner directly with any text at all. Only links are taken, so another
        // app can't pass off an address as one the owner typed.
        if (!PaymentLink.isLink(link)) return
        val later = busy || repo.view.value == null ||
            asking != null || screen in setOf(Screen.NEW_PHRASE, Screen.RESTORE, Screen.REVIEW, Screen.BUMP, Screen.DEVICE_CODE)
        if (later) waiting = link else fresh(link)
    }

    fun openWaiting() {
        val link = waiting ?: return
        waiting = null
        fresh(link)
    }

    /** A link from another app starts from an empty payment, so a bad one leaves nothing filled in. */
    private fun fresh(link: String) {
        show(Screen.HOME)
        entered(link)
    }

    fun dropWaiting() {
        waiting = null
    }

    fun review(activity: FragmentActivity, amount: SendAmount) = act {
        // Catches a mistyped address before asking for a fingerprint.
        val address = try {
            checkAddress(to, repo.network).address
        } catch (e: WalletException) {
            error("That isn’t a valid address. Check it for a typo, or scan it instead.")
        }
        val rate = repo.rate(fee)
        if (askOwner(activity, "Sign a payment")) {
            payment = repo.prepare(address, amount, rate)
            goTo(Screen.REVIEW)
        }
    }

    fun send() = act {
        val sending = payment ?: return@act
        try {
            repo.send(sending)
            goTo(Screen.HOME)
        } catch (e: WalletException.Unsure) {
            goTo(Screen.HOME)
            message = "The connection dropped, so this may or may not have been sent. Don't pay again: " +
                "it's listed below, and Send again is safe."
        }
    }

    /** Sync because someone pulled the screen down, and show that it's happening. */
    fun refresh() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                repo.startSync().await()
            } catch (e: WalletException) {
                // The home screen shows what went wrong.
            } finally {
                refreshing = false
            }
        }
    }

    /**
     * Show and type amounts in the other unit, converting any amount already typed. One that isn't
     * an amount is cleared, since "1.5" refused as grains would otherwise turn into 1.5 XSL.
     */
    fun switchUnit() {
        val typed = unit.parse(amount)
        repo.unit = unit.other
        unit = repo.unit
        amount = typed?.let(unit::forInput) ?: ""
    }

    fun hide(on: Boolean) {
        repo.hidden = on
        hidden = on
    }

    fun showPayment(txid: String) {
        selected = txid
        show(Screen.PAYMENT)
    }

    fun reviewBump(activity: FragmentActivity) = act {
        val txid = selected ?: return@act
        val rate = repo.rate(Fee.PRIORITY)
        if (askOwner(activity, "Raise the fee")) {
            bump = repo.prepareBump(txid, rate)
            goTo(Screen.BUMP)
        }
    }

    fun sendBump() = act {
        val sending = bump ?: return@act
        try {
            repo.send(sending)
            selected = sending.details().txid
            goTo(Screen.PAYMENT)
        } catch (e: WalletException.Unsure) {
            goTo(Screen.PAYMENT)
            message = "The connection dropped, so the new fee may or may not apply. The payment can only go through once."
        }
    }

    fun sendAgain(txid: String) = act {
        repo.sendAgain(txid)
        message = "Sent again."
    }

    fun unlockAndSync(activity: FragmentActivity) = act {
        if (askOwner(activity, "Look for more addresses")) repo.syncUnlocked()
    }

    fun checkServers() {
        val urls = repo.servers
        servers = urls.associateWith { ServerState.Checking }
        for (url in urls) viewModelScope.launch {
            val found = repo.check(url)
            if (url in servers) servers = servers + (url to found)
        }
    }

    fun typeServer(text: String) {
        newServer = text.trim()
        newServerState = null
    }

    /** Check the server that's been typed, scanned or picked, so it can be added. */
    fun checkNewServer() {
        if ("://" !in newServer) newServer = "https://$newServer"
        newServer = newServer.trimEnd('/')
        val url = newServer
        newServerState = ServerState.Checking
        viewModelScope.launch {
            val found = repo.check(url)
            if (newServer == url) newServerState = found
        }
    }

    fun scannedServer(text: String) {
        show(Screen.ADD_SERVER)
        typeServer(text)
        checkNewServer()
    }

    fun addServer() = act {
        repo.servers = (repo.servers + newServer).distinct()
        goTo(Screen.SERVERS)
        repo.startSync()
    }

    fun removeServer(url: String) = act {
        repo.servers = repo.servers - url
        servers = servers - url
        repo.startSync()
    }

    fun check(every: Checks) {
        repo.checks = every
        checks = every
        SyncWorker.schedule(getApplication(), every)
    }

    fun rescan() = act {
        repo.rescan()
        goTo(Screen.HOME)
    }

    fun remove() = act {
        repo.remove()
        cash.remove()
        hidden = repo.hidden
        check(repo.checks)
        goTo(Screen.HOME)
    }

    /** Scanned or pasted on the Cash screen: only cash makes sense there. */
    fun enteredCash(text: String) {
        val code = readCashCode(text)
        if (code == null) {
            show(Screen.RECEIVE)
            message = "That isn’t cash."
            return
        }
        show(Screen.CLAIM)
        claiming = code
    }

    fun sendCash(activity: FragmentActivity) = act {
        if (!settledOrLeave()) return@act
        val grains = unit.parse(amount) ?: error("Type an amount.")
        if (askOwner(activity, "Create a cash code")) {
            val token = cash.send(grains, note.ifBlank { null })
            goTo(Screen.CASH_SENT)
            made = cash.view.value.unclaimed.find { it.token == token }?.id
            amount = ""
            note = ""
        }
    }

    /** Show the code of cash that nobody has claimed yet. Whoever sees it can claim it, so this asks first. */
    fun showCashCode(activity: FragmentActivity, id: String) = act {
        if (askOwner(activity, "Show the cash code")) {
            goTo(Screen.CASH_SENT)
            made = id
        }
    }

    fun claim(activity: FragmentActivity) = act {
        val code = claiming ?: return@act
        if (!settledOrLeave()) return@act
        if (askOwner(activity, "Claim cash")) {
            val got = cash.claim(code)
            goTo(Screen.HOME)
            say(if (hidden) "Claimed. It’s in Cash" else "Claimed ${unit.format(got)} ${unit.label}")
        }
    }

    fun reclaim(activity: FragmentActivity, id: String) = act {
        if (askOwner(activity, "Reclaim cash")) {
            cash.reclaim(id)
            say("It’s back in Cash")
        }
    }

    fun move(activity: FragmentActivity) = act {
        val grains = unit.parse(amount) ?: error("Type an amount.")
        // Moving cash out always works: it's how to empty Cash before giving it a number.
        if (intoCash && !settledOrLeave()) return@act
        if (intoCash) {
            // Got before the fingerprint, as the phrase can only be read for a few seconds after.
            val rate = repo.rate(fee)
            if (askOwner(activity, "Move to Cash")) {
                cash.moveIn(grains, rate)
                CashWorker.schedule(getApplication())
                goTo(Screen.HOME)
                say("On its way to Cash")
            }
        } else if (askOwner(activity, "Move to Savings")) {
            cash.moveOut(grains)
            CashWorker.schedule(getApplication())
            goTo(Screen.HOME)
            say("On its way to Savings")
        }
    }

    /** [cashIsSettled], from inside [act], which has to end before the screen can change. */
    private fun settledOrLeave(): Boolean {
        busy = false
        return cashIsSettled().also { busy = it }
    }

    /** Finish moves that were waiting, and look at the mint again. */
    fun updateCash(activity: FragmentActivity) = act {
        val before = cash.view.value.grains
        // Money already on its way in can still arrive.
        if (cash.view.value.ready.isEmpty() && !settledOrLeave()) return@act
        if (askOwner(activity, "Add it to Cash")) {
            cash.update()
            val gained = cash.view.value.grains.let { if (it > before) it - before else 0uL }
            say(
                when {
                    gained == 0uL -> "Cash is up to date"
                    hidden -> "Added to Cash"
                    else -> "Added ${unit.format(gained)} ${unit.label} to Cash"
                },
            )
        }
    }

    /** Open Move, going the given way. */
    fun startMove(intoCash: Boolean) {
        if (intoCash && !cashIsSettled()) return
        show(Screen.MOVE)
        this.intoCash = intoCash
    }

    fun useMint(activity: FragmentActivity) = act {
        if (!settledOrLeave()) return@act
        var url = mintUrl.trim()
        if (url.isEmpty()) error("Type the mint’s address.")
        if ("://" !in url) url = "https://$url"
        if (!isSafeMint(url)) error("Garner only uses mints with an https address.")
        if (askOwner(activity, "Use this mint")) {
            cash.join(url)
            mintUrl = ""
            say("Garner now keeps cash at ${host(url)}")
        }
    }

    /** Don't leave the words or a device code on screen for whoever opens the app next. */
    fun leave() {
        if (screen == Screen.PHRASE || screen == Screen.OWN_CODE) show(Screen.SETTINGS)
        if (screen == Screen.DEVICE_CODE) show(Screen.DEVICES)
    }

    override fun onCleared() {
        phrase?.fill(0)
    }
}

/** The network an address is for, from its prefix, or null if it has none. */
private fun networkOf(address: String): Network? = address.lowercase().let {
    when {
        it.startsWith("xsl1") -> Network.MAINNET
        it.startsWith("txsl1") -> Network.TESTNET
        it.startsWith("dxsl1") -> Network.DEVNET
        else -> null
    }
}

class MainActivity : FragmentActivity() {
    private val model by viewModels<AppModel>()

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.leave()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    /** A scruple: or payto://scruple/ link, which fills in a payment to check. */
    private fun open(intent: Intent) {
        // Reopening Garner from recent apps hands back the old link, which was dealt with already.
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let(model::opened)
    }

    private val askToNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        // Keeps the recovery phrase and balance out of screenshots and the recent apps list.
        if (!BuildConfig.DEBUG) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        setContent { ExampleTheme { App(model, this) } }
        // After a rotation the link has been dealt with already.
        if (savedInstanceState == null) open(intent)

        // While the app is on screen: catch up, then follow along.
        val repo = model.repo
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repo.view.map { it != null }.distinctUntilChanged().collectLatest { hasWallet ->
                    if (hasWallet) {
                        if (Build.VERSION.SDK_INT >= 33 && repo.notifies) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                        repo.startSync()
                        launch { followMoves(model.cash) }
                        launch { followClaims(model.cash, snapshotFlow { model.screen == Screen.CASH_SENT }) }
                        followLive(repo)
                    }
                }
            }
        }
    }
}
