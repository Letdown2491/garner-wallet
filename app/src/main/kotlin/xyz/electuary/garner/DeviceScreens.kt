package xyz.electuary.garner

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import xyz.electuary.newWalletBirthday

/** Copy something that can spend money. Android keeps it out of clipboard previews. */
@Composable
internal fun CopySecret(label: String, secret: String, modifier: Modifier = Modifier.fillMaxWidth(), look: Look = Look.MAIN) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(secret) { mutableStateOf(false) }
    Action(if (copied) "Copied" else "Copy", modifier, look) {
        scope.launch {
            val clip = ClipData.newPlainText(label, secret)
            if (Build.VERSION.SDK_INT >= 33) {
                clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            }
            clipboard.setClipEntry(ClipEntry(clip))
            copied = true
        }
    }
}

/** Asked before any words are typed, so a phone that shouldn't have them never sees them. */
@Composable
internal fun AskBeforeRestore(model: AppModel, back: () -> Unit) = Page("Restore a wallet", back, {
    Action("No, this phone replaces it") { model.show(Screen.RESTORE) }
    Action("Yes, I’m adding this phone", look = Look.LINE) { model.show(Screen.USE_CODE) }
}) {
    Text("Is another app or phone still using this wallet’s words?", style = Type.heading)
    Text("Two apps on the same 24 words can lose cash, even when you’re only receiving. An extra phone gets a device code instead of the words.", color = Palette.soft)
    Text("If this phone replaces another, stop using the wallet there.", color = Palette.soft)
}

/** Set this phone up with a code from the wallet that has the words. */
@Composable
internal fun UseCode(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val (network, networkToggle) = rememberNetwork()
    var birthday by rememberSaveable { mutableStateOf("") }
    val block = readBlock(birthday)
    val typed = remember(model.typedCode) { readDeviceCode(model.typedCode) }
    Page("Use a device code", back, {
        Message(model.message)
        Action("Set up this phone", enabled = typed is TypedCode.Good && (birthday.isBlank() || block != null) && !model.busy) {
            model.useCode(activity, block, network)
        }
    }) {
        Text("Get the code from the wallet that has your 24 words. In Garner, it’s under Settings, Other devices.", color = Palette.soft)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Keyboards don't learn from password fields.
            val secret = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
            Field("Device code", model.typedCode, { model.typedCode = it }, "xslsubA…", lines = 4, keyboard = secret)
            // Above the buttons, where the keyboard leaves room for it.
            when (typed) {
                is TypedCode.Empty -> {}
                is TypedCode.Good -> Text("This phone will be Device ${typed.number}.", color = Palette.good)
                is TypedCode.Bad -> Message(typed.problem)
            }
            PasteOrScan({ model.typedCode = it }) { model.show(Screen.SCAN_CODE) }
        }
        Text("This phone gets its own Savings and Cash, separate from the main wallet’s. Move money between them with ordinary payments.", color = Palette.soft)
        Field("First block to check", birthday, { birthday = it }, "Leave empty if unsure", keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
        Text("If the main wallet showed a block number with the code, it makes setting up faster.", style = Type.small, color = Palette.muted)
        networkToggle()
    }
}

/** A code on screen, for another device to scan. It goes away after a minute. */
@Composable
internal fun ShowCode(model: AppModel, back: () -> Unit) {
    val shown = model.shownCode ?: return
    LaunchedEffect(shown) {
        delay(60_000)
        back()
    }
    // A phone that runs on this code is showing its own.
    val own = model.repo.device != null
    Page("Device ${shown.number}", back, {
        CopySecret("Device code", shown.code, look = Look.LINE)
        Action("Done", onClick = back)
    }) {
        Text(
            if (own) "Anyone who has this code can spend what’s on this phone. Don’t photograph it or type it into a website."
            else "On ${shown.name.ifEmpty { "the other device" }}, choose “Use a device code” and scan this. Use it on that device only: whoever has it can spend what’s there.",
            color = Palette.soft,
        )
        QrCode(shown.code, "The device code as a QR code")
        // Its first block is only true of a code that has never been used.
        val block = newWalletBirthday(model.repo.network)
        if (model.codeIsNew && block > 0uL) Text("First block to check: ${count(block)}. The other device will be ready sooner if you type it there.", color = Palette.soft)
        Text(
            (if (own) "The main wallet can show this code again too." else "You don’t need to write it down. This wallet can show it again.") +
                " Scanning is safer than copying, as other apps might see what you copy.",
            style = Type.small,
            color = Palette.muted,
        )
    }
}

/** The devices this wallet has made codes for. */
@Composable
internal fun Devices(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    if (!pocket.numbered && !model.repo.madeHere) return StartNumbers(model, activity, back)
    Page("Other devices", back, {
        Message(model.message)
        Toast(model)
        Action("Add another device", enabled = !model.busy) { model.show(Screen.NEW_DEVICE) }
    }) {
        Text("To use another phone or app, give it a device code instead of your 24 words. It gets its own Savings and Cash, and your words can recover it.", color = Palette.soft)
        Column {
            for (device in pocket.devices) {
                HorizontalDivider(color = Palette.rule)
                Row(
                    Modifier.fillMaxWidth().clickable { model.showDevice(device.number) }.heightIn(min = 68.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(device.title)
                        Text(if (device.name.isEmpty()) about(device) else "Device ${device.number}, ${about(device).lowercase()}", style = Type.small, color = Palette.muted)
                    }
                    Icon(painterResource(R.drawable.forward), null, Modifier.size(18.dp))
                }
            }
            if (pocket.devices.isEmpty()) {
                HorizontalDivider(color = Palette.rule)
                Text("None yet.", Modifier.padding(vertical = 14.dp), color = Palette.soft)
            }
        }
        Text("Add devices from this wallet only. Two wallets adding them from the same words could give two devices the same number.", style = Type.small, color = Palette.muted)
    }
}

private fun about(device: Device): String = when (device.state) {
    Device.State.IN_USE -> "In use"
    Device.State.RETIRED -> "No longer used"
    Device.State.LOST -> "Lost"
}

/** After a restore, Garner can't know which numbers are taken, so the owner has to say. */
@Composable
private fun StartNumbers(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    val highest = typed.trim().toLongOrNull()?.takeIf { it in 0..MOST_DEVICES }
    Page("Other devices", back, {
        Message(model.message)
        Action("Continue", enabled = highest != null && !model.busy) { model.startNumbers(activity, highest!!) }
    }) {
        Text("Have these words already made codes for other devices?", style = Type.heading)
        Text("Every device needs its own number, and Garner can’t tell which are taken. Check your other devices. In Garner, the number is in Settings.", color = Palette.soft)
        Field("Highest device number so far", typed, { typed = it }, "0 if there are none", keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
        if (typed.isNotBlank() && highest == null) Message("Type a number from 0 to $MOST_DEVICES.")
        Text("If you’re not sure, choose a higher number. Skipping some does no harm, but using one twice can lose cash.", color = Palette.gold)
    }
}

@Composable
internal fun NewDevice(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    Page("Add another device", back, {
        Message(model.message)
        Action("Make its code", enabled = !model.busy) { model.addDevice(activity, name) }
    }) {
        Field("Name", name, { if (it.length <= DEVICE_NAME_LIMIT) name = it }, "Tablet, old phone")
        Text("Garner makes a code for the other device to scan. It can run Garner, or any wallet that takes codes starting with xslsubA.", color = Palette.soft)
    }
}

@Composable
internal fun DeviceDetails(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val device = pocket.devices.find { it.number == model.device } ?: return
    var sure by rememberSaveable { mutableStateOf<String?>(null) }
    Page(device.title, back, {
        Message(model.message)
        Toast(model)
        if (device.state == Device.State.IN_USE) Action("Show its code", look = Look.LINE, enabled = !model.busy) { model.showCode(activity, device) }
    }) {
        Column {
            Line("Number", "${device.number}")
            Line("State", about(device))
        }
        if (device.state != Device.State.IN_USE) {
            Text("This number won’t be used again. Your 24 words can still recover anything left on it, in a wallet that restores devices by number.", color = Palette.soft)
            return@Page
        }
        Text("If it’s gone, get its money out first. Set another phone up with its code, and send everything from there to this wallet.", color = Palette.soft)
        Column {
            Setting("I’ve stopped using it", "Its money is out, and the device is wiped") { sure = "retired" }
            if (sure == "retired") Confirm("Garner won’t show this code again.", "Stop using it", !model.busy, { sure = null }) { model.stopDevice(activity, device, lost = false) }
            Setting("It’s lost or stolen", "Whoever has it might spend from it", Palette.warning) { sure = "lost" }
            if (sure == "lost") Confirm("Have you moved its money out? This can’t lock the other device, and Garner won’t show its code again.", "Mark it as lost", !model.busy, { sure = null }) { model.stopDevice(activity, device, lost = true) }
        }
    }
}

/** Asked once of wallets from before Garner asked at the start. */
@Composable
internal fun AskAboutWords(model: AppModel) = Page("Before you go on", { model.dismissQuestion() }, {
    Action("Only Garner uses them") { model.answer(WordsUse.ONLY_HERE) }
    Action("Another app uses them too", look = Look.LINE) { model.answer(WordsUse.ELSEWHERE) }
}) {
    Text("Does another app or phone use the same 24 words?", style = Type.heading)
    Text("Two apps on the same words can lose cash, even when you’re only receiving. Garner can’t tell, so it has to ask. You’ll only see this once.", color = Palette.soft)
    Text("An old phone or an app you’ve stopped using doesn’t count, as long as you never open that wallet again.", style = Type.small, color = Palette.muted)
}

/** How to get from shared words to a device code without losing anything. */
@Composable
internal fun SharedWords(model: AppModel, view: WalletView, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val unclaimed = pocket.unclaimed.size
    val unit = model.unit
    Page("Cash is paused", back, {
        Message(model.message)
        if (pocket.grains > 0uL) Action("Move to Savings", enabled = !model.busy) { model.startMove(false) }
        Action("Only Garner uses the words now", look = Look.LINE, enabled = !model.busy) { model.answer(WordsUse.ONLY_HERE) }
    }) {
        Text("Another app uses the same 24 words, so new cash here could be lost. Savings is safe and works as usual.", color = Palette.soft)
        Text("To use Cash on this phone, give it its own device code:", style = Type.heading)
        Step(1, "Reclaim cash nobody has claimed", if (unclaimed == 0) "Done" else "$unclaimed to reclaim, in Cash", unclaimed == 0)
        val moving = pocket.moving > 0uL
        val left = when {
            pocket.grains > 0uL -> "${amount(pocket.grains, model.hidden, unit)} ${unit.label} left in Cash"
            moving -> "On its way. Wait for it to arrive"
            else -> "Done"
        }
        Step(2, "Move all your cash to Savings", left, pocket.grains == 0uL && !moving)
        Step(3, "Make a device code in the other app", "If it can’t make one, keep cash in that app only")
        Step(4, "Remove the wallet here, in Settings", "Your savings stay with the 24 words, in the other app")
        Step(5, "Set Garner up again with the code", "Choose “Use a device code”")
        if (view.pending.isNotEmpty()) Text("A payment from Savings hasn’t confirmed yet. Wait for it before you remove the wallet.", color = Palette.gold)
    }
}

@Composable
private fun Step(number: Int, what: String, detail: String, done: Boolean = false) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    Text("$number", style = Type.strong, color = if (done) Palette.good else Palette.gold)
    Column {
        Text(what)
        Text(detail, style = Type.small, color = if (done) Palette.good else Palette.muted)
    }
}
