package xyz.electuary.garner

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Copy something that can spend money. Android keeps it out of clipboard previews. */
@Composable
internal fun CopySecret(label: String, secret: String, modifier: Modifier = Modifier.fillMaxWidth(), look: Look = Look.MAIN, text: String = "Copy") {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(secret) { mutableStateOf(false) }
    Action(if (copied) "Copied" else text, modifier, look) {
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

/** A line that leads somewhere few people need to go. */
@Composable
internal fun Link(text: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), style = Type.small.copy(fontSize = 14.sp), color = Palette.soft)
    Icon(painterResource(R.drawable.forward), null, Modifier.size(18.dp), tint = Palette.soft)
}

/** A number to write down. */
@Composable
internal fun Number(name: String, number: Long) = Column(
    Modifier.fillMaxWidth().background(Palette.raised).border(1.dp, Palette.rule).padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    Text(name, style = Type.small, color = Palette.soft)
    Text(showNumber(number), style = Type.title.copy(fontSize = 26.sp), maxLines = 1)
}

/** Asked once of a wallet whose words were typed in, the first time it uses cash. */
@Composable
internal fun AskAboutWords(model: AppModel) = Page("Cash", { model.leaveQuestion() }, {
    Message(model.message)
    Action("No, only here", enabled = !model.busy) { model.onlyHere() }
    Action("Yes, in another app", look = Look.LINE, enabled = !model.busy) { model.ask(Asking.NEW_NUMBER) }
}) {
    Text("Do you use Cash with these words in another app?", style = Type.title.copy(lineHeight = 29.sp))
    Text("If you do, Cash gets its own balance here so the two don’t mix. Savings is the same in both.", color = Palette.soft)
    Link("I have a Cash number") { model.ask(Asking.OLD_NUMBER) }
}

/** Another app uses the words for Cash, so this one gets a wallet of its own. */
@Composable
internal fun NewCashNumber(model: AppModel, activity: FragmentActivity) {
    val number = remember { model.repo.offerCashNumber() }
    Page("Cash", { model.leaveQuestion() }, {
        Message(model.message)
        Action("I’ve written it down", enabled = !model.busy) { model.useNumber(activity, number) }
    }) {
        Text("Cash has its own balance here", style = Type.title.copy(lineHeight = 29.sp))
        Text("Your other app keeps its own. To move cash between them, send it to yourself.", color = Palette.soft)
        Number("Cash number", number)
        Text("Write this down with your 24 words. You’ll need both to get this Cash back on a new device.", color = Palette.soft)
    }
}

/** Get cash back after a restore, in the wallet its number opens. */
@Composable
internal fun OldCashNumber(model: AppModel, activity: FragmentActivity) {
    var typed by rememberSaveable { mutableStateOf("") }
    val number = readNumber(typed)
    val empty = number != null && number == model.emptyNumber
    Page("Cash number", { model.leaveQuestion() }, {
        Message(model.message)
        Action(if (model.busy) "Looking" else "Get my Cash back", enabled = number != null && !model.busy) { model.findCash(activity, number!!) }
        if (empty) Action("Use this number anyway", look = Look.QUIET, enabled = !model.busy) { model.useNumber(activity, number) }
    }) {
        Field("Cash number", typed, { typed = it }, "Such as 2 481 903 746", keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
        if (typed.isNotBlank() && number == null) Message("That isn’t a Cash number. They have up to ten digits.")
        if (empty) Message("There’s no cash for this number${model.cash.suggestedMint?.let { " at ${host(it)}" }.orEmpty()}. Check it for a typo. If you spent it all or used another mint, use the number anyway.")
        Text("It’s marked “Cash number” beside your 24 words. Don’t use a device number here: that device’s Cash would clash with this one.", color = Palette.soft)
    }
}

/** In Settings: put Cash back on the words, once there's nothing left to move out. */
@Composable
internal fun StopNumber(model: AppModel, activity: FragmentActivity, number: Long, onCancel: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    if (!pocket.finished) {
        Confirm("First take back any cash nobody claimed and move the rest to Savings. Once it arrives, come back here.", "Open Cash", !model.busy, onCancel) { model.show(Screen.CASH) }
        return
    }
    val left = if (pocket.grains > 0uL) " The ${amount(pocket.grains, model.hidden, model.unit)} ${model.unit.label} still there is too little to move. It stays under number ${showNumber(number)}." else ""
    Confirm("Only do this if no other app uses Cash with these words. Using both can lose money.$left", "Put Cash back on my words", !model.busy, onCancel) { model.stopNumber(activity) }
}

/** A code on screen, for another device to scan. It goes away after a minute. */
@Composable
internal fun ShowCode(model: AppModel, back: () -> Unit) {
    val shown = model.shownCode ?: return
    LaunchedEffect(shown) {
        delay(CODE_SHOWN_FOR)
        back()
    }
    // A device that runs on this code is showing its own.
    val own = model.repo.device != null
    Page(if (own) "This device’s code" else if (model.codeIsNew) "New device" else "Its code", back, {
        Action("Done", onClick = back)
        CopySecret("Device code", shown.code, look = Look.QUIET, text = "Copy instead")
    }) {
        Text(
            if (own) "This sets this wallet up again on a new device. Use it on one device at a time."
            else "On the other device, choose “Restore a wallet” and scan or paste this.",
            color = Palette.soft,
        )
        QrCode(shown.code, "The code as a QR code")
        if (!own) Text(
            buildAnnotatedString {
                append("Write down device number ")
                withStyle(SpanStyle(Palette.ink)) { append(showNumber(shown.number).replace(' ', '\u00a0')) }
                append(" with your 24 words. You’d need both if you ever lost all your devices.")
            },
            color = Palette.soft,
        )
        Text("Keep the code to yourself. Anyone who has it can spend that money.", style = Type.small, color = Palette.muted)
    }
}

private const val CODE_SHOWN_FOR = 60_000L

@Composable
internal fun AnotherDevice(model: AppModel, activity: FragmentActivity, back: () -> Unit) = Page("Another device", back, {
    Message(model.message)
    Action("Show a code", enabled = !model.busy) { model.addDevice(activity) }
    Action("Devices you’ve added", look = Look.QUIET, enabled = !model.busy) { model.show(Screen.DEVICES) }
}) {
    Text("Set the other device up with a code instead of your 24 words.", color = Palette.soft)
    Text("It gets its own balance, separate from this one. To move money between them, send a payment.", color = Palette.soft)
}

/** The devices this wallet has made codes for. */
@Composable
internal fun Devices(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    Page("Your devices", back, {
        Message(model.message)
        Action(if (pocket.devices.isEmpty()) "Add a device" else "Add another", enabled = !model.busy) { model.addDevice(activity) }
    }) {
        Column {
            // Newest first: the one just added is the one most likely wanted.
            for (device in pocket.devices.sortedByDescending { it.added }) {
                Setting(title(device), "Number ${showNumber(device.number)}" + if (device.inUse) "" else ". No longer used") { model.showDevice(device.number) }
            }
            if (pocket.devices.isEmpty()) {
                HorizontalDivider(color = Palette.rule)
                Text("None yet.", Modifier.padding(vertical = 14.dp), color = Palette.soft)
            }
        }
        // A wallet made here has never been restored, so its list is complete.
        if (!model.repo.madeHere) Link("Missing one from before you restored?") { model.show(Screen.FIND_DEVICE) }
    }
}

/** A device's name in the list: when it was added, since Garner knows nothing else about it. */
@Composable
private fun title(device: Device): String {
    val at = device.added * 1000
    val day = when {
        DateUtils.isToday(at) -> "today"
        DateUtils.isToday(at + DateUtils.DAY_IN_MILLIS) -> "yesterday"
        else -> DateUtils.formatDateTime(LocalContext.current, at, DateUtils.FORMAT_SHOW_DATE)
    }
    return if (device.found) "Found $day" else "Added $day"
}

@Composable
internal fun DeviceDetails(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val device = pocket.devices.find { it.number == model.device } ?: return
    var sure by rememberSaveable { mutableStateOf(false) }
    Page(title(device), back, { Message(model.message) }) {
        Line("Number", showNumber(device.number))
        if (!device.inUse) {
            Text("You’ve stopped using this device, so Garner won’t show its code.", color = Palette.soft)
            return@Page
        }
        Column {
            Setting("Show its code again", "To set it up again") { model.showCode(activity, device) }
            Setting("Stop using this device", "If it’s sold, broken or lost", Palette.warning) { sure = true }
            if (sure) Confirm("Have you moved its money out? This can’t lock the other device, and Garner won’t show its code again.", "Stop using it", !model.busy, { sure = false }) { model.stopDevice(activity, device) }
        }
        Text("Lost it? Set up another device with its code first, and send the money back to yourself.", style = Type.small, color = Palette.muted)
    }
}

/** List a device again that was added before a restore. */
@Composable
internal fun FindDevice(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    val number = readNumber(typed)
    Page("Find a device", back, {
        Message(model.message)
        Action("Find it", enabled = number != null && !model.busy) { model.findDevice(activity, number!!) }
    }) {
        Field("Device number", typed, { typed = it }, "Such as 2 481 903 747", keyboard = KeyboardOptions(keyboardType = KeyboardType.Number))
        if (typed.isNotBlank() && number == null) Message("That isn’t a device number. They have up to ten digits.")
        Text("It’s in that device’s Settings. You only need this to get its code again. If the device still works, there’s nothing to do.", color = Palette.soft)
    }
}
