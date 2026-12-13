package xyz.electuary.example

import android.content.ClipData
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.math.BigDecimal
import kotlinx.coroutines.launch
import xyz.electuary.HistoryEntry
import xyz.electuary.Network
import xyz.electuary.SendAmount
import xyz.electuary.newWalletBirthday

/** Grains as XSL, such as "1.5". */
fun xsl(grains: ULong): String =
    BigDecimal(grains.toString()).movePointLeft(8).stripTrailingZeros().toPlainString()

/** XSL as grains, or null if it isn't an amount. */
fun grains(xsl: String): ULong? =
    runCatching { BigDecimal(xsl.trim()).movePointRight(8).longValueExact() }.getOrNull()?.takeIf { it > 0 }?.toULong()

@Composable
fun ExampleTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT < 31 -> if (dark) darkColorScheme() else lightColorScheme()
        dark -> dynamicDarkColorScheme(context)
        else -> dynamicLightColorScheme(context)
    }
    MaterialTheme(colors, content = content)
}

@Composable
fun App(model: AppModel, activity: FragmentActivity) {
    val wallet by model.repo.view.collectAsStateWithLifecycle()
    BackHandler(model.screen != Screen.HOME) {
        model.show(if (model.screen == Screen.REVIEW) Screen.SEND else Screen.HOME)
    }
    Surface(Modifier.fillMaxSize()) {
        val view = wallet
        when (model.screen) {
            Screen.NEW_PHRASE -> NewPhrase(model, activity)
            Screen.RESTORE -> Restore(model, activity)
            else -> when {
                view == null -> Welcome(model)
                model.screen == Screen.RECEIVE -> Receive(view)
                model.screen == Screen.SEND -> Send(model, view, activity)
                model.screen == Screen.REVIEW -> Review(model)
                model.screen == Screen.SETTINGS -> Settings(model)
                else -> Home(model, view, activity)
            }
        }
    }
}

@Composable
private fun Page(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        content()
    }
}

@Composable
private fun Message(text: String?) {
    if (text != null) Text(text, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Wide(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth(), enabled) { Text(text) }
}

@Composable
private fun Welcome(model: AppModel) = Page("Electuary Example") {
    Text("A small Scruple wallet that shows how to use the Electuary library. Nobody has audited it, so don't keep real savings in it.")
    Wide("Make a new wallet") { model.show(Screen.NEW_PHRASE) }
    OutlinedButton({ model.show(Screen.RESTORE) }, Modifier.fillMaxWidth()) { Text("Restore from a recovery phrase") }
}

/** In test builds, a switch to the devnet on a connected computer. */
@Composable
private fun rememberNetwork(): Pair<Network, @Composable () -> Unit> {
    var devnet by rememberSaveable { mutableStateOf(false) }
    val toggle = @Composable {
        if (BuildConfig.TEST_CHAIN) CheckRow("Use the test chain on this computer", devnet) { devnet = it }
    }
    return (if (devnet) Network.DEVNET else Network.MAINNET) to toggle
}

@Composable
private fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, Modifier.semantics { contentDescription = text })
        Text(text)
    }
}

@Composable
private fun NewPhrase(model: AppModel, activity: FragmentActivity) = Page("Your recovery phrase") {
    val (network, networkToggle) = rememberNetwork()
    var written by rememberSaveable { mutableStateOf(false) }
    Text("Write these 24 words down, in order, and keep them offline. Anyone who has them can spend your coins, and nothing else can bring the wallet back.")
    val words = model.phrase?.let { String(it).split(" ") }.orEmpty()
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        for (half in words.withIndex().chunked(12)) {
            Column { for ((i, word) in half) Text("${i + 1}. $word", fontFamily = FontFamily.Monospace) }
        }
    }
    val birthday = newWalletBirthday(network)
    if (birthday > 0uL) Text("Birthday: block $birthday. Write it down too. It makes restoring faster.")
    networkToggle()
    CheckRow("I've written them down", written) { written = it }
    Message(model.message)
    Wide("Make the wallet", written && !model.busy) { model.create(activity, network) }
}

@Composable
private fun Restore(model: AppModel, activity: FragmentActivity) = Page("Restore a wallet") {
    val (network, networkToggle) = rememberNetwork()
    // Not saveable: Android would write it to disk.
    var phrase by remember { mutableStateOf("") }
    var birthday by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        phrase,
        { phrase = it },
        Modifier.fillMaxWidth(),
        label = { Text("Recovery phrase") },
        minLines = 4,
        // Keyboards don't learn from password fields.
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
    OutlinedTextField(
        birthday,
        { birthday = it },
        Modifier.fillMaxWidth(),
        label = { Text("Birthday, if you know it") },
        supportingText = { Text("A block height from before the first payment. Without it, the first sync checks every block.") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    networkToggle()
    Message(model.message)
    val valid = birthday.isBlank() || birthday.trim().toULongOrNull() != null
    Wide("Restore", phrase.isNotBlank() && valid && !model.busy) {
        model.restore(activity, phrase, birthday.trim().toULongOrNull(), network)
    }
}

@Composable
private fun Home(model: AppModel, view: WalletView, activity: FragmentActivity) {
    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(24.dp))
            Text("${xsl(view.balance.spendable)} XSL", style = MaterialTheme.typography.displaySmall)
            val b = view.balance
            if (b.incoming > 0uL) Text("${xsl(b.incoming)} on its way in")
            if (b.outgoing > 0uL) Text("${xsl(b.outgoing)} in payments that haven't confirmed")
            if (b.immature > 0uL) Text("${xsl(b.immature)} mined and not ready to spend")
            val status = view.syncing ?: view.tipHeight?.let { "Up to date at block $it" } ?: "Not synced yet"
            Text(if (view.problem != null && view.syncing == null) "Couldn't sync" else status, color = MaterialTheme.colorScheme.secondary)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button({ model.show(Screen.RECEIVE) }, Modifier.weight(1f)) { Text("Receive") }
                Button({ model.show(Screen.SEND) }, Modifier.weight(1f)) { Text("Send") }
            }
            Row {
                TextButton({ model.repo.startSync() }, enabled = view.syncing == null) { Text("Sync now") }
                TextButton({ model.show(Screen.SETTINGS) }) { Text("Settings") }
            }
        }
        model.message?.let { item { Message(it) } }
        view.problem?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (view.needsUnlock) item {
            Text("The wallet has been paid, and needs more addresses. Unlock it to look for payments to them.")
            TextButton({ model.unlockAndSync(activity) }, enabled = !model.busy) { Text("Unlock and sync") }
        }
        items(view.warnings) { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (view.history.isEmpty()) item { Text("No payments yet.") }
        items(view.history, key = { it.txid }) { entry ->
            Entry(entry)
            if (entry.txid in view.pending) {
                TextButton({ model.sendAgain(entry.txid) }, enabled = !model.busy) { Text("Send again") }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun Entry(entry: HistoryEntry) = Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
    Column(Modifier.weight(1f)) {
        Text(if (entry.coinbase) "Mined" else if (entry.net < 0) "Sent" else "Received")
        Text(entry.height?.let { "Block $it" } ?: "Pending", style = MaterialTheme.typography.bodySmall)
    }
    val sign = if (entry.net < 0) "-" else "+"
    Text(sign + xsl(kotlin.math.abs(entry.net).toULong()), fontFamily = FontFamily.Monospace)
}

@Composable
private fun Receive(view: WalletView) = Page("Receive") {
    val address = view.address
    if (address == null) {
        Text("The wallet needs to sync once before it can give out another address.")
        return@Page
    }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    QrCode(address)
    Text(address, fontFamily = FontFamily.Monospace)
    Wide("Copy address") {
        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Scruple address", address))) }
    }
    Text("It changes once it's been paid, which keeps your payments harder to link.")
}

@Composable
private fun QrCode(text: String) {
    val code = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0) }
    Canvas(
        Modifier.fillMaxWidth().aspectRatio(1f).background(Color.White)
            .semantics { contentDescription = "The address as a QR code" },
    ) {
        val cell = size.width / code.width
        for (y in 0 until code.height) for (x in 0 until code.width) {
            // A little over, so no lines show between the squares.
            if (code[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

@Composable
private fun Send(model: AppModel, view: WalletView, activity: FragmentActivity) = Page("Send") {
    var address by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var all by rememberSaveable { mutableStateOf(false) }
    Text("${xsl(view.balance.spendable)} XSL to spend")
    OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Address") })
    OutlinedTextField(
        amount,
        { amount = it },
        Modifier.fillMaxWidth(),
        enabled = !all,
        label = { Text("Amount in XSL") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
    CheckRow("Send everything", all) { all = it }
    Message(model.message)
    val sending = if (all) SendAmount.All else grains(amount)?.let { SendAmount.Exact(it) }
    Wide("Review", address.isNotBlank() && sending != null && !model.busy) {
        model.review(activity, address, sending!!)
    }
}

/** Shows what the signed payment really does, not what was typed. */
@Composable
private fun Review(model: AppModel) = Page("Check the payment") {
    val details = remember(model.payment) { model.payment?.details() } ?: return@Page
    Text("${xsl(details.amount)} XSL", style = MaterialTheme.typography.displaySmall)
    Text("to")
    Text(details.address, fontFamily = FontFamily.Monospace)
    Text("plus a fee of ${xsl(details.fee)} XSL")
    Message(model.message)
    Wide(if (model.busy) "Sending" else "Send it", !model.busy) { model.send() }
    OutlinedButton({ model.show(Screen.HOME) }, Modifier.fillMaxWidth(), !model.busy) { Text("Cancel") }
}

@Composable
private fun Settings(model: AppModel) = Page("Settings") {
    var servers by rememberSaveable { mutableStateOf(model.repo.servers.joinToString("\n")) }
    var sure by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        servers,
        { servers = it },
        Modifier.fillMaxWidth(),
        label = { Text("Servers, one per line") },
        supportingText = { Text("Use two or more, run by different people. The wallet compares them to catch one that lies.") },
    )
    Wide("Save servers", !model.busy) { model.saveServers(servers) }
    Message(model.message)
    HorizontalDivider()
    Text("Removing the wallet deletes it from this phone. Only its recovery phrase can bring it back.")
    CheckRow("I have the recovery phrase", sure) { sure = it }
    OutlinedButton({ model.remove() }, Modifier.fillMaxWidth(), sure && !model.busy) { Text("Remove the wallet") }
}
