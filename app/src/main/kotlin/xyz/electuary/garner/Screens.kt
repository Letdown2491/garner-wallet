package xyz.electuary.garner

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.text.NumberFormat
import kotlin.math.abs
import kotlinx.coroutines.launch
import xyz.electuary.HistoryEntry
import xyz.electuary.Network
import xyz.electuary.SendAmount
import xyz.electuary.newWalletBirthday

/** An amount, or a mask that's the same for every amount, so it doesn't give away the size. */
internal fun amount(grains: ULong, hidden: Boolean, unit: Denomination) = if (hidden) unit.mask else unit.format(grains)

internal fun count(n: ULong): String = NumberFormat.getIntegerInstance().format(n.toLong())

/** A block number as someone typed it. Garner shows them with separators, such as 6,000, so those are fine. */
internal fun readBlock(typed: String): ULong? {
    val digits = typed.filter { it.isLetterOrDigit() || it == '-' }
    if (!digits.all(Char::isDigit)) return null
    return digits.map { it.digitToInt() }.joinToString("").toULongOrNull()
}

internal fun host(url: String) = url.substringAfter("://")

@Composable
fun App(model: AppModel, activity: FragmentActivity) {
    val wallet by model.repo.view.collectAsStateWithLifecycle()
    val parent = model.screen.parent
    val back = { if (parent != null) model.show(parent) }
    BackHandler(parent != null && model.asking == null, back)
    BackHandler(model.asking != null) { model.leaveQuestion() }
    val view = wallet
    when {
        model.screen == Screen.NEW_PHRASE -> NewPhrase(model, activity, back)
        model.screen == Screen.SCAN_CODE -> Scanner(back, model::scannedCode)
        model.screen == Screen.RESTORE -> Restore(model, activity, back)
        view == null -> Welcome(model)
        model.asking == Asking.SHARED -> AskAboutWords(model)
        model.asking == Asking.NEW_NUMBER -> NewCashNumber(model, activity)
        model.asking == Asking.OLD_NUMBER -> OldCashNumber(model, activity)
        else -> when (model.screen) {
            Screen.RECEIVE -> Receive(model, view, back)
            Screen.SEND -> Send(model, view, activity, back)
            Screen.SCAN_ADDRESS -> Scanner(back, model::entered)
            Screen.REVIEW -> Review(model, view, back)
            Screen.PAYMENT -> PaymentDetails(model, view, activity, back)
            Screen.BUMP -> Bump(model, back)
            Screen.SETTINGS -> Settings(model, activity, back)
            Screen.PHRASE -> ShowPhrase(model, back)
            Screen.OWN_CODE, Screen.DEVICE_CODE -> ShowCode(model, back)
            Screen.DEVICES -> Devices(model, activity, back)
            Screen.ANOTHER_DEVICE -> AnotherDevice(model, activity, back)
            Screen.FIND_DEVICE -> FindDevice(model, activity, back)
            Screen.DEVICE -> DeviceDetails(model, activity, back)
            Screen.CHECKS -> ChooseChecks(model, back)
            Screen.SERVERS -> Servers(model, back)
            Screen.ADD_SERVER -> AddServer(model, back)
            Screen.SCAN_SERVER -> Scanner(back, model::scannedServer)
            Screen.CASH -> CashDetails(model, activity, back)
            Screen.MINT -> MintDetails(model, activity, back)
            Screen.SAVINGS -> SavingsDetails(model, view, back)
            Screen.SCAN_CASH -> Scanner(back, model::enteredCash)
            Screen.MOVE -> Move(model, view, activity, back)
            Screen.SEND_CASH -> SendCash(model, activity, back)
            Screen.CASH_SENT -> CashSent(model, back)
            Screen.CLAIM -> Claim(model, activity, back)
            else -> Home(model, view, activity)
        }
    }
}

@Composable
private fun Welcome(model: AppModel) = Page(null, actions = {
    Action("Make a new wallet") { model.show(Screen.NEW_PHRASE) }
    Action("Restore a wallet", look = Look.LINE) { model.show(Screen.RESTORE) }
}) {
    Spacer(Modifier.height(48.dp))
    Image(painterResource(R.drawable.mark), null, Modifier.size(72.dp))
    Text(
        "A Scruple wallet that keeps its secrets",
        Modifier.semantics { heading() },
        style = Type.amount.copy(fontSize = 38.sp, lineHeight = 39.sp),
    )
    Text("Your device works out which payments are yours. Servers never learn your addresses.", color = Palette.soft)
    if (model.waiting != null) Text("Make or restore a wallet first. The payment link you opened will be waiting.", color = Palette.gold)
}

/** In test builds, a switch to the devnet on a connected computer. */
@Composable
internal fun rememberNetwork(): Pair<Network, @Composable () -> Unit> {
    var devnet by rememberSaveable { mutableStateOf(false) }
    val toggle = @Composable {
        if (BuildConfig.TEST_CHAIN) CheckRow("Use the test chain on this computer", devnet) { devnet = it }
    }
    return (if (devnet) Network.DEVNET else Network.MAINNET) to toggle
}

@Composable
private fun Words(phrase: ByteArray) {
    val words = remember(phrase) { String(phrase).split(" ") }
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        for (half in words.withIndex().chunked(12)) {
            Column { for ((i, word) in half) Text("${i + 1}".padStart(2) + " $word", style = Type.data) }
        }
    }
}

@Composable
private fun NewPhrase(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val (network, networkToggle) = rememberNetwork()
    var written by rememberSaveable { mutableStateOf(false) }
    Page("Your recovery phrase", back, {
        Message(model.message)
        Action("Make the wallet", enabled = written && !model.busy) { model.create(activity, network) }
    }) {
        Text("Write these 24 words down in order, and keep them offline. Anyone who has them can spend your coins, and nothing else can bring the wallet back.", color = Palette.soft)
        model.phrase?.let { Words(it) }
        val birthday = newWalletBirthday(network)
        if (birthday > 0uL) Text("Write down block ${count(birthday)} too. Restoring is faster when you know it.", color = Palette.soft)
        networkToggle()
        CheckRow("I’ve written them down", written) { written = it }
    }
}

@Composable
private fun Restore(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val (network, networkToggle) = rememberNetwork()
    var advanced by rememberSaveable { mutableStateOf(false) }
    var birthday by rememberSaveable { mutableStateOf("") }
    val typed = model.typedSecret
    val code = remember(typed) { readDeviceCode(typed) }
    // Only the words take a block. A code that was typed after one ignores it.
    val block = if (code == TypedCode.NotACode) readBlock(birthday) else null
    val valid = when (code) {
        is TypedCode.NotACode -> typed.isNotBlank() && (birthday.isBlank() || block != null)
        is TypedCode.Good -> true
        is TypedCode.Bad -> false
    }
    Page("Restore a wallet", back, {
        Message(model.message)
        Action(if (code is TypedCode.Good) "Set up this device" else "Restore", enabled = valid && !model.busy) {
            model.restore(activity, block, network)
        }
    }) {
        // Keyboards don't learn from password fields.
        val secret = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
        Field("24 words, or a code from another device", typed, { model.typedSecret = it }, "Type or paste here", lines = 4, keyboard = secret)
        when (code) {
            is TypedCode.Good -> Text("That’s a code from another device. This one will have its own balance.", color = Palette.good)
            is TypedCode.Bad -> Message(code.problem)
            is TypedCode.NotACode -> {}
        }
        if (code !is TypedCode.Good) PasteOrScan({ model.typedSecret = it }) { model.show(Screen.SCAN_CODE) }
        if (code == TypedCode.NotACode) {
            if (advanced) {
                Field("Start from block", birthday, { birthday = it }, "Leave empty if unsure", keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
                Text("Finds your payments faster, if you wrote the number down.", style = Type.small, color = Palette.muted)
            } else {
                Link("Advanced") { advanced = true }
            }
        }
        networkToggle()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Home(model: AppModel, view: WalletView, activity: FragmentActivity) {
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
        model.refreshing,
        model::refresh,
        Modifier.fillMaxSize().safeDrawingPadding(),
        pull,
        indicator = {
            PullToRefreshDefaults.Indicator(pull, model.refreshing, Modifier.align(Alignment.TopCenter), containerColor = Palette.block, color = Palette.gold)
        },
    ) { HomeList(model, view, activity) }
}

@Composable
private fun HomeList(model: AppModel, view: WalletView, activity: FragmentActivity) {
    val hidden = model.hidden
    val unit = model.unit
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val rows = remember(view.history, pocket.payments) { listRows(view.history, pocket.payments) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(24.dp, 8.dp, 24.dp, 24.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.mark), null, Modifier.size(26.dp))
                Text(stringResource(R.string.app_name), Modifier.weight(1f).padding(start = 10.dp), style = Type.title.copy(fontSize = 19.sp))
                IconButton({ model.hide(!hidden) }, Modifier.offset(x = 12.dp)) {
                    Icon(painterResource(if (hidden) R.drawable.eye_off else R.drawable.eye), if (hidden) "Show amounts" else "Hide amounts", tint = Color.Unspecified)
                }
                IconButton({ model.show(Screen.SETTINGS) }, Modifier.offset(x = 12.dp)) {
                    Icon(painterResource(R.drawable.settings), "Settings", tint = Color.Unspecified)
                }
            }
            Spacer(Modifier.height(32.dp))
            Box(
                Modifier.clickable(onClickLabel = "Show as ${unit.other.label}") { model.switchUnit() },
            ) { BigAmount(savings(view) + pocket.grains + pocket.moving, unit, hidden) }
            Spacer(Modifier.height(16.dp))
            Pockets(model, view, pocket)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Action("Receive", Modifier.weight(1f), Look.LINE) { model.show(Screen.RECEIVE) }
                Action("Send", Modifier.weight(1f)) { model.show(Screen.SEND) }
            }
            Spacer(Modifier.height(24.dp))
            Chain(view) { model.show(Screen.SERVERS) }
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Message(model.message, Palette.gold)
                Toast(model)
                if (model.waiting != null) {
                    Text("You opened a payment link.")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Action("Fill it in", Modifier.weight(1f), Look.QUIET, !model.busy) { model.openWaiting() }
                        Action("Ignore it", Modifier.weight(1f), Look.QUIET) { model.dropWaiting() }
                    }
                }
                if (view.problem != null && view.syncing == null) {
                    Message(view.problem)
                    Action("Try again", look = Look.QUIET) { model.repo.startSync() }
                }
                if (view.needsUnlock) {
                    Text("The wallet has been paid, and needs more addresses. Unlock it to look for payments to them.")
                    Action("Unlock and sync", look = Look.QUIET, enabled = !model.busy) { model.unlockAndSync(activity) }
                }
                for (warning in view.warnings) Message(warning)
            }
            Spacer(Modifier.height(24.dp))
            Text("Payments", Modifier.padding(bottom = 10.dp).semantics { heading() }, style = Type.heading)
        }
        if (rows.isEmpty()) item {
            HorizontalDivider(color = Palette.rule)
            Text("None yet. Tap Receive to get your address.", Modifier.padding(vertical = 14.dp), color = Palette.soft)
        }
        items(rows, key = { it.key }) { row ->
            HorizontalDivider(color = Palette.rule)
            when (row) {
                is ListRow.Chain -> {
                    val entry = row.entry
                    Entry(entry, hidden, unit) { model.showPayment(entry.txid) }
                    if (entry.txid in view.unsure) {
                        Action("Send again", Modifier.padding(bottom = 12.dp), Look.QUIET, !model.busy) { model.sendAgain(entry.txid) }
                    }
                }
                is ListRow.Cash -> CashEntry(model, activity, row.payment)
            }
        }
    }
}

@Composable
internal fun BigAmount(grains: ULong, unit: Denomination, hidden: Boolean = false) {
    val text = amount(grains, hidden, unit)
    Text(
        buildAnnotatedString {
            append(text)
            withStyle(SpanStyle(Palette.muted, 20.sp, letterSpacing = (-0.02).em)) { append(" ${unit.label}") }
        },
        // Long amounts get smaller, so they stay on one line.
        style = Type.amount.copy(
            fontSize = when {
                text.length > 16 -> 22.sp
                text.length > 12 -> 28.sp
                text.length > 9 -> 34.sp
                else -> 44.sp
            },
        ),
        maxLines = 1,
    )
}

/** The last 24 blocks, gold where one paid this wallet. During a sync it fills up instead. */
@Composable
private fun Chain(view: WalletView, onClick: () -> Unit) {
    val tip = view.tipHeight
    val syncing = view.syncing
    val status = when {
        syncing != null -> syncing.doing
        tip == null -> "Not synced yet"
        else -> "Block ${count(tip)}"
    }
    Column(Modifier.clickable(onClickLabel = "Show servers", onClick = onClick).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val paid = view.history.filter { it.net > 0 }.mapNotNull { it.height }.toSet()
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for (i in 0 until BLOCKS) {
                val color = when {
                    syncing?.done != null -> if (i < syncing.done * BLOCKS) Palette.good else Palette.block
                    tip != null && tip.toLong() - (BLOCKS - 1 - i) in paid.map { it.toLong() } -> Palette.gold
                    else -> Palette.block
                }
                Box(Modifier.weight(1f).height(22.dp).background(color))
            }
        }
        Row {
            Text(status, Modifier.weight(1f), style = Type.small, color = Palette.soft)
            when {
                view.problem != null && syncing == null -> Text("Couldn’t sync", style = Type.small, color = Palette.warning)
                view.agreed == null -> {}
                view.agreed >= 2 -> Text("${view.agreed} servers agree", style = Type.small, color = Palette.good)
                else -> Text("${view.agreed} server", style = Type.small, color = Palette.soft)
            }
        }
    }
}

private const val BLOCKS = 24

@Composable
internal fun Entry(entry: HistoryEntry, hidden: Boolean, unit: Denomination, label: String? = null, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Show details", onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val waiting = entry.height == null
        Column(Modifier.weight(1f)) {
            Text(label ?: kind(entry))
            val context = LocalContext.current
            val time = entry.time
            val detail = when {
                waiting -> "Waiting for a block"
                time != null -> DateUtils.getRelativeDateTimeString(context, time.toLong() * 1000, DateUtils.DAY_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0).toString()
                else -> "Block ${count(entry.height!!)}"
            }
            Text(detail, style = Type.small, color = if (waiting) Palette.gold else Palette.muted)
        }
        val sign = if (entry.net < 0) "-" else "+"
        Text(sign + amount(abs(entry.net).toULong(), hidden, unit), style = Type.data, color = if (waiting) Palette.gold else Palette.ink)
    }

private fun kind(entry: HistoryEntry) = when {
    entry.coinbase -> "Mined"
    entry.net >= 0 -> "Received"
    entry.paid.isEmpty() -> "Moved to yourself"
    else -> "Sent"
}

@Composable
private fun PaymentDetails(model: AppModel, view: WalletView, activity: FragmentActivity, back: () -> Unit) {
    val entry = view.history.find { it.txid == model.selected }
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    if (entry == null) return Page("Payment", back) {
        Text("This payment isn’t in the wallet any more. Another one may have replaced it.", color = Palette.soft)
    }
    val height = entry.height
    Page(kind(entry), back, {
        Message(model.message)
        if (height == null && entry.txid in view.pending) {
            Action(if (model.busy) "Preparing" else "Speed it up", enabled = !model.busy) { model.reviewBump(activity) }
        }
        if (model.repo.network == Network.MAINNET) {
            Action("View in block explorer", look = Look.QUIET) {
                val page = Intent(Intent.ACTION_VIEW, "https://explorer.scruple.money/tx/${entry.txid}".toUri())
                try {
                    context.startActivity(page)
                } catch (e: ActivityNotFoundException) {
                    // The phone has no browser.
                }
            }
            Text("The explorer will see your internet address and which payment you looked up.", style = Type.small, color = Palette.muted)
        }
    }) {
        val sent = if (entry.net < 0) entry.paid.fold(0uL) { sum, p -> sum + p.amount } else 0uL
        val unit = model.unit
        BigAmount(if (sent > 0uL) sent else abs(entry.net).toULong(), unit)
        if (entry.paid.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (entry.net < 0) "To" else "To your address", style = Type.small, color = Palette.soft)
            for (paid in entry.paid) {
                SelectionContainer { Text(paid.address, style = Type.data) }
                if (entry.paid.size > 1) Text("${unit.format(paid.amount)} ${unit.label}", style = Type.small, color = Palette.soft)
            }
        }
        Column {
            val fee = entry.fee
            if (entry.net < 0 && fee != null) {
                Line("Fee", unit.format(fee))
                if (sent > 0uL) Line("Total", unit.format(sent + fee), strong = true)
            }
            if (height == null) {
                Line("Status", "Waiting for a block")
            } else {
                val time = entry.time
                if (time != null) {
                    val format = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH
                    Line("Date", DateUtils.formatDateTime(context, time.toLong() * 1000, format))
                }
                Line("Block", count(height))
                view.tipHeight?.takeIf { it >= height }?.let { Line("Confirmations", count(it - height + 1uL)) }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Transaction ID", style = Type.small, color = Palette.soft)
            Text(entry.txid, style = Type.small)
            Action(if (copied) "Copied" else "Copy ID", Modifier, Look.QUIET) {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Transaction ID", entry.txid)))
                    copied = true
                }
            }
        }
    }
}

@Composable
private fun Bump(model: AppModel, back: () -> Unit) {
    val details = remember(model.bump) { model.bump?.details() } ?: return
    Page("Speed it up", back, {
        Message(model.message)
        Action(if (model.busy) "Sending" else "Pay the higher fee", enabled = !model.busy) { model.sendBump() }
        Action("Cancel", look = Look.QUIET, enabled = !model.busy, onClick = back)
    }) {
        Text("Miners pick the payments that pay them most. A higher fee gets yours into a block sooner. The person you’re paying still gets the same amount.", color = Palette.soft)
        Column {
            val unit = model.unit
            Line("Fee now", unit.format(details.oldFee))
            Line("New fee", unit.format(details.fee), strong = true)
            Line("Extra cost", unit.format(details.fee - details.oldFee))
        }
    }
}

@Composable
private fun Receive(model: AppModel, view: WalletView, back: () -> Unit) {
    val address = view.address
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember(address) { mutableStateOf(false) }
    Page("Receive", back, {
        if (address != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Action("Share", Modifier.weight(1f), Look.LINE) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address)
                context.startActivity(Intent.createChooser(send, null))
            }
            Action(if (copied) "Copied" else "Copy", Modifier.weight(1f)) {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Scruple address", address)))
                    copied = true
                }
            }
        }
    }) {
        if (address == null) {
            Text("The wallet needs to sync once before it can give out another address.")
        } else {
            QrCode(address)
            SelectionContainer { Text(address, style = Type.data) }
            Text("You get a new address after each payment, which makes your payments harder to link.", color = Palette.soft)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Message(model.message)
            Text("Got cash from someone? Paste or scan it.", style = Type.small, color = Palette.soft)
            PasteOrScan(model::enteredCash) { model.show(Screen.SCAN_CASH) }
        }
    }
}

@Composable
internal fun QrCode(text: String, description: String = "The address as a QR code") {
    val code = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    }
    Canvas(
        Modifier.fillMaxWidth().aspectRatio(1f).background(Color(0xFFF3EFE4))
            .semantics { contentDescription = description },
    ) {
        val cell = size.width / code.width
        for (y in 0 until code.height) for (x in 0 until code.width) {
            // A little over, so no lines show between the squares.
            if (code[x, y]) drawRect(Color(0xFF17140D), Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

@Composable
internal fun PasteOrScan(onPaste: (String) -> Unit, onScan: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Action("Paste", Modifier, Look.QUIET) {
            scope.launch {
                val clip = clipboard.getClipEntry()?.clipData ?: return@launch
                if (clip.itemCount > 0) clip.getItemAt(0).text?.let { onPaste(it.toString().trim()) }
            }
        }
        Action("Scan a code", Modifier, Look.QUIET, onClick = onScan)
    }
}

@Composable
private fun Send(model: AppModel, view: WalletView, activity: FragmentActivity, back: () -> Unit) {
    val unit = model.unit
    val typed = if (model.all) null else unit.parse(model.amount)
    // Nodes won't pass on a smaller payment, so it's caught here rather than after the fingerprint.
    // Sending everything can still fall short once the fee is taken, which only preparing it shows.
    val tooSmall = (if (model.all) view.balance.spendable else typed ?: SMALLEST_PAYMENT) < SMALLEST_PAYMENT
    val sending = when {
        tooSmall -> null
        model.all -> SendAmount.All
        else -> typed?.let { SendAmount.Exact(it) }
    }
    Page("Send", back, {
        Message(model.message)
        Action(if (model.busy) "Preparing" else "Review", enabled = model.to.isNotBlank() && sending != null && !model.busy) {
            model.review(activity, sending!!)
        }
    }) {
        PayFrom(model, cash = false)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("To", model.to, model::typeAddress, "Scruple address", lines = 2, keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii))
            PasteOrScan(model::entered) { model.show(Screen.SCAN_ADDRESS) }
        }
        model.fromLink?.let { FromLink(it) }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val shown = if (model.all) "Everything" else model.amount
            val keys = if (unit == Denomination.GRAINS) KeyboardType.Number else KeyboardType.Decimal
            Field("Amount in ${unit.label}", shown, { model.amount = it }, "0", enabled = !model.all, keyboard = KeyboardOptions(keyboardType = keys))
            if (tooSmall) {
                Text("The smallest payment is ${unit.format(SMALLEST_PAYMENT)} ${unit.label}.", style = Type.small, color = Palette.gold)
            }
            Text("${amount(view.balance.spendable, model.hidden, unit)} to spend", style = Type.small, color = Palette.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Show as ${unit.other.label}", Modifier, Look.QUIET, !model.all) { model.switchUnit() }
                Action(if (model.all) "Type an amount" else "Send all", Modifier, Look.QUIET) { model.all = !model.all }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Fee", style = Type.small, color = Palette.soft)
            Row(Modifier.border(1.dp, Palette.muted)) {
                FeeChoice(model, Fee.LOW, "Low", "can wait")
                FeeChoice(model, Fee.NORMAL, "Normal", "usual choice")
                FeeChoice(model, Fee.PRIORITY, "Priority", "when busy")
            }
        }
    }
}

/** What a payment link said, marked as its own words: anyone can make a link that says "Corner Café". */
@Composable
private fun FromLink(link: PaymentLink) {
    if (link.label == null && link.message == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("From the link, not checked", style = Type.small, color = Palette.soft)
        link.label?.let { Text(it) }
        link.message?.let { Text(it, color = Palette.soft) }
    }
}

@Composable
internal fun androidx.compose.foundation.layout.RowScope.FeeChoice(model: AppModel, fee: Fee, name: String, detail: String) {
    val on = model.fee == fee
    Column(
        Modifier.weight(1f).background(if (on) Palette.ink else Color.Transparent)
            .selectable(on, role = Role.RadioButton) { model.fee = fee }
            .heightIn(min = 60.dp).padding(4.dp, 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val color = if (on) Palette.paper else Palette.ink
        Text(name, style = Type.small.copy(fontSize = 14.sp, fontWeight = FontWeight(if (on) 800 else 500)), color = color)
        Text(detail, style = Type.small.copy(fontSize = 12.sp), color = color, textAlign = TextAlign.Center)
    }
}

/** Shows what the signed payment really does, not what was typed. */
@Composable
private fun Review(model: AppModel, view: WalletView, back: () -> Unit) {
    val details = remember(model.payment) { model.payment?.details() } ?: return
    Page("Check the payment", back, {
        Message(model.message)
        Action(if (model.busy) "Sending" else "Send it", enabled = !model.busy) { model.send() }
        Action("Cancel", look = Look.QUIET, enabled = !model.busy) { model.show(Screen.HOME) }
    }) {
        val unit = model.unit
        BigAmount(details.amount, unit)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("To", style = Type.small, color = Palette.soft)
            Text(details.address, style = Type.data)
        }
        Column {
            val total = details.amount + details.fee
            Line("Fee", unit.format(details.fee))
            Line("Total", unit.format(total), strong = true)
            if (!model.hidden && view.balance.spendable >= total) Line("Left over", unit.format(view.balance.spendable - total))
        }
        Text("Signed, but not sent yet. Once it’s in a block, nobody can undo it.", color = Palette.soft)
    }
}

@Composable
internal fun Line(name: String, value: String, strong: Boolean = false) {
    HorizontalDivider(color = Palette.rule)
    Row(Modifier.padding(vertical = 11.dp)) {
        Text(name, Modifier.weight(1f), style = Type.data.copy(fontSize = 15.sp), color = Palette.soft)
        Text(value, style = if (strong) Type.strong else Type.data.copy(fontSize = 15.sp))
    }
}

@Composable
internal fun Setting(name: String, detail: String, color: Color = Palette.ink, onClick: () -> Unit) {
    HorizontalDivider(color = Palette.rule)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 74.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, color = color)
            Text(detail, style = Type.small, color = Palette.muted)
        }
        Icon(painterResource(R.drawable.forward), null, Modifier.size(18.dp), tint = color)
    }
}

private fun howToGetBack(repo: WalletRepo): String = when {
    repo.device != null -> "Only its code can bring it back. Your main wallet can show that again, under number ${showNumber(repo.device!!)}."
    repo.cashNumber != null -> "Only your 24 words can bring it back, and Cash needs the number ${showNumber(repo.cashNumber!!)} too. Make sure you have both."
    else -> "Only your 24 words can bring it back. Make sure you have them."
}

@Composable
private fun Settings(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    // Which of the two big actions has been tapped once, and is waiting to be confirmed.
    var sure by rememberSaveable { mutableStateOf<String?>(null) }
    Page("Settings", back, {
        Message(model.message)
        Text("Version ${BuildConfig.VERSION_NAME}, ${model.repo.network.name.lowercase()}", style = Type.small, color = Palette.muted)
        Text("Built on Electuary", style = Type.small, color = Palette.muted)
    }) {
        Column {
            val servers = model.repo.servers.size
            Setting("Servers", if (servers == 1) "1 in use. Two or more is safer" else "$servers in use") { model.show(Screen.SERVERS) }
            val device = model.repo.device
            if (device == null) {
                Setting("Recovery phrase", "Show the 24 words again") { model.showPhrase(activity) }
                Setting("Use Cash on another device", "Set it up with a code") { model.show(Screen.ANOTHER_DEVICE) }
                model.repo.cashNumber?.let { number ->
                    Setting("Stop using this Cash number", "Put Cash back on your 24 words") { sure = "number" }
                    if (sure == "number") StopNumber(model, activity, number) { sure = null }
                }
            } else {
                Setting("Device code", "Number ${showNumber(device)}. Show the code again") { model.showPhrase(activity) }
            }
            val every = if (model.checks == Checks.OFF) "Off. Looks only while open" else model.checks.label
            Setting("Payment notifications", every) { model.show(Screen.CHECKS) }
            Setting("Check all blocks again", "If a payment seems to be missing") { sure = "rescan" }
            if (sure == "rescan") Confirm("Your balance will be wrong until it finishes.", "Check all blocks", !model.busy, { sure = null }) { model.rescan() }
            Setting("Remove this wallet", "From this device only", Palette.warning) { sure = "remove" }
            if (sure == "remove") Confirm(howToGetBack(model.repo), "Remove the wallet", !model.busy, { sure = null }) { model.remove() }
        }
    }
}

@Composable
internal fun Confirm(text: String, action: String, enabled: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) =
    Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text, color = Palette.soft)
        Action(action, enabled = enabled, onClick = onConfirm)
        Action("Cancel", look = Look.QUIET, onClick = onCancel)
    }

@Composable
private fun ChooseChecks(model: AppModel, back: () -> Unit) = Page("Payment notifications", back) {
    Column {
        for (choice in Checks.entries) {
            HorizontalDivider(color = Palette.rule)
            Row(
                Modifier.fillMaxWidth().selectable(model.checks == choice, role = Role.RadioButton) { model.check(choice) }.heightIn(min = 60.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(choice.label, Modifier.weight(1f))
                if (model.checks == choice) Icon(painterResource(R.drawable.check), null, Modifier.size(18.dp), tint = Palette.good)
            }
        }
    }
    Text("Garner looks for payments this often while it’s closed. More often uses a little more battery and data.", style = Type.small, color = Palette.muted)
}

@Composable
private fun ShowPhrase(model: AppModel, back: () -> Unit) = Page("Your recovery phrase", back) {
    Text("Anyone who has these words can spend your coins. Don’t photograph them or type them into a website.", color = Palette.soft)
    model.phrase?.let { Words(it) }
    model.repo.cashNumber?.let {
        Number("Cash number", it)
        Text("Your Cash needs this number as well as the words. Keep them together.", color = Palette.soft)
    }
    Text("The words open your Savings in any Scruple app. For Cash, set the other device up with a code instead, in Settings.", color = Palette.soft)
}

@Composable
private fun Servers(model: AppModel, back: () -> Unit) = Page("Servers", back, {
    Message(model.message)
    Action("Add a server") { model.show(Screen.ADD_SERVER) }
}) {
    Text("Your wallet compares these servers to catch one that lies. Use at least two, run by different people.", color = Palette.soft)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for ((url, state) in model.servers) Row(
            Modifier.fillMaxWidth().background(Palette.raised).border(1.dp, Palette.rule).padding(16.dp, 14.dp, 4.dp, 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(host(url), style = Type.strong)
                val (text, color) = when (state) {
                    is ServerState.Checking -> "Checking" to Palette.muted
                    is ServerState.Broken -> state.problem to Palette.warning
                    is ServerState.Answers -> when (state.agrees) {
                        true -> "Agrees at block ${count(state.tipHeight)}" to Palette.good
                        false -> "Disagrees with this wallet" to Palette.warning
                        null -> "Answers at block ${count(state.tipHeight)}" to Palette.soft
                    }
                }
                Text(text, style = Type.small, color = color)
            }
            IconButton({ model.removeServer(url) }, enabled = !model.busy) {
                Icon(painterResource(R.drawable.close), "Remove ${host(url)}", tint = Palette.soft)
            }
        }
    }
    Text("No server sees your addresses or balance. Each one does see your device’s internet address.", color = Palette.muted)
}

@Composable
private fun AddServer(model: AppModel, back: () -> Unit) {
    val state = model.newServerState
    val used = model.repo.servers
    val good = state is ServerState.Answers && state.agrees != false
    Page("Add a server", back, {
        Message(model.message)
        if (good) {
            Action("Add this server", enabled = !model.busy) { model.addServer() }
        } else {
            val ready = model.newServer.isNotBlank() && state !is ServerState.Checking
            Action(if (state is ServerState.Checking) "Checking" else "Check it", enabled = ready) { model.checkNewServer() }
        }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Server address", model.newServer, model::typeServer, "https://", keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
            PasteOrScan({ model.typeServer(it); model.checkNewServer() }) { model.show(Screen.SCAN_SERVER) }
        }
        when (state) {
            null, is ServerState.Checking -> {}
            is ServerState.Broken -> Message(state.problem)
            is ServerState.Answers -> Column(
                Modifier.fillMaxWidth().background(Palette.raised).border(1.dp, Palette.rule).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Passed("It answers, at block ${count(state.tipHeight)}")
                Passed("It’s on the right network")
                if (state.agrees == true) Passed("It agrees with your wallet")
                if (state.agrees == false) Message("It disagrees with your wallet about the chain. One of your servers is wrong, so don’t add it unless you’re sure it isn’t this one.")
            }
        }
        val others = model.listed
        if (others.isNotEmpty()) Column {
            Text("Listed on electuary.xyz", Modifier.padding(bottom = 10.dp).semantics { heading() }, style = Type.heading)
            for (server in others) {
                HorizontalDivider(color = Palette.rule)
                Row(Modifier.heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(host(server.url), style = Type.data)
                        Text("Run by ${server.operator}", style = Type.small, color = Palette.muted)
                    }
                    if (server.url in used) {
                        Text("Added", style = Type.small, color = Palette.muted)
                    } else {
                        Action("Use", Modifier, Look.QUIET) {
                            model.typeServer(server.url)
                            model.checkNewServer()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Passed(text: String) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(painterResource(R.drawable.check), null, Modifier.size(16.dp), tint = Palette.good)
    Text(text, style = Type.small, color = Palette.soft)
}
