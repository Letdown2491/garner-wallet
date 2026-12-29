package xyz.electuary.garner

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import xyz.electuary.HistoryEntry

/** A line in the payment list: an on-chain payment, or a cash one. */
sealed interface ListRow {
    val key: String

    data class Chain(val entry: HistoryEntry) : ListRow {
        override val key get() = entry.txid
    }

    data class Cash(val payment: CashPayment) : ListRow {
        override val key get() = "cash:" + payment.id
    }
}

/**
 * The Savings payments that paid for moves to Cash. Moves made before Garner kept the payment's
 * ID are matched by amount and time instead.
 */
fun moveTxids(history: List<HistoryEntry>, cash: List<CashPayment>): Set<String> {
    val moves = cash.filter { it.kind == CashPayment.Kind.MOVED_IN }
    val taken = moves.mapNotNull { it.txid }.toMutableSet()
    for (move in moves.filter { it.txid == null }) {
        // Each payment pays for one move: the closest in time that paid the same amount.
        // Only payments in a block, which have a time to compare. Those moves are long confirmed.
        val match = history.mapNotNull { e -> e.time?.let { e to abs(it.toLong() * 1000 - move.at) } }
            .filter { (e, apart) -> e.txid !in taken && e.net < 0 && e.paid.any { it.amount == move.grains } && apart < 3_600_000 }
            .minByOrNull { it.second }?.first
        match?.let { taken += it.txid }
    }
    return taken
}

/** Both kinds of payment, newest first. Payments still waiting for a block come before the rest. A move shows once. */
fun listRows(history: List<HistoryEntry>, cash: List<CashPayment>): List<ListRow> {
    val moves = moveTxids(history, cash)
    val chain = history.filter { it.txid !in moves }.map { ListRow.Chain(it) to (it.time?.toLong()?.times(1000) ?: Long.MAX_VALUE) }
    val notes = cash.map { ListRow.Cash(it) to it.at }
    return (chain + notes).sortedByDescending { it.second }.map { it.first }
}

/**
 * Change coming back from this wallet's own payments that aren't in a block yet. It's the wallet's
 * money whatever happens: if a payment never confirms, the coins it spent stay. Electuary counts it
 * in with payments from other people, so it's worked out from the history until Electuary reports
 * it separately (Letdown2491/electuary#7).
 */
internal fun ownChange(view: WalletView): ULong {
    val fromOthers = view.history.filter { it.height == null && it.net > 0 }.sumOf { it.net }.toULong()
    return if (view.balance.incoming > fromOthers) view.balance.incoming - fromOthers else 0uL
}

/** What Savings holds: what can be spent, plus change on its way back. Others' payments count once they're in a block. */
internal fun savings(view: WalletView): ULong = view.balance.spendable + ownChange(view)

/** Said on Savings while some of it, or a payment to it, waits for a block. */
private fun waiting(view: WalletView): String? = when {
    view.balance.incoming > 0uL -> "Some waiting for a block"
    view.balance.immature > 0uL -> "Some mined, not ready yet"
    else -> null
}

/** Cash and Savings side by side, under the total. Each opens its own screen. */
@Composable
internal fun Pockets(model: AppModel, view: WalletView, pocket: CashView) =
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Pocket("Cash", pocket.grains, null, model, Modifier.weight(1f)) { model.openCash() }
        Pocket("Savings", savings(view), waiting(view), model, Modifier.weight(1f)) { model.show(Screen.SAVINGS) }
    }

@Composable
private fun Pocket(name: String, grains: ULong, note: String?, model: AppModel, modifier: Modifier, onClick: () -> Unit) =
    Row(
        modifier.border(1.dp, Palette.rule).clickable(onClickLabel = "Open $name", onClick = onClick).padding(14.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Type.small, color = Palette.soft)
            Text(amount(grains, model.hidden, model.unit), style = Type.data, maxLines = 1)
            note?.let { Text(it, style = Type.small.copy(fontSize = 12.sp), color = Palette.gold, maxLines = 1) }
        }
        Icon(painterResource(R.drawable.forward), null, Modifier.size(14.dp), tint = Palette.muted)
    }

/** A choice of two, like the fee picker. */
@Composable
internal fun RowScope.Choice(on: Boolean, name: String, onClick: () -> Unit) = Text(
    name,
    Modifier.weight(1f).background(if (on) Palette.ink else Color.Transparent)
        .selectable(on, role = Role.RadioButton, onClick = onClick)
        .padding(8.dp, 12.dp),
    style = Type.small.copy(fontSize = 14.sp, fontWeight = FontWeight(if (on) 800 else 500)),
    color = if (on) Palette.paper else Palette.ink,
    textAlign = TextAlign.Center,
)

/** Which pocket Send pays from. Only shown when there's cash to send. */
@Composable
internal fun PayFrom(model: AppModel, cash: Boolean) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    if (pocket.grains == 0uL && !cash) return
    Row(Modifier.border(1.dp, Palette.muted)) {
        Choice(!cash, "From Savings") { if (cash) model.show(Screen.SEND) }
        Choice(cash, "From Cash") { if (!cash) model.show(Screen.SEND_CASH) }
    }
}

private fun describe(p: CashPayment) = when (p.kind) {
    CashPayment.Kind.SENT -> "Sent as cash"
    CashPayment.Kind.RECEIVED -> "Cash received"
    CashPayment.Kind.MOVED_IN -> "Moved to Cash"
    CashPayment.Kind.MOVED_OUT -> "Moved to Savings"
}

private fun status(p: CashPayment): String? = when (p.state) {
    CashPayment.State.UNCLAIMED -> "Not claimed yet"
    CashPayment.State.RECLAIMED -> "Reclaimed"
    CashPayment.State.READY -> "Ready. Tap to add it to Cash"
    CashPayment.State.REFUNDED -> "Didn’t go through. It’s still in Cash"
    CashPayment.State.FAILED -> "Didn’t go through"
    CashPayment.State.WAITING -> if (p.required > 0) "${p.confirmations} of ${p.required} confirmations" else "On its way"
    CashPayment.State.DONE -> if (p.kind == CashPayment.Kind.SENT) "Claimed" else null
}

/** One cash payment in a list. A move that's ready is claimed by tapping it. */
@Composable
internal fun CashEntry(model: AppModel, activity: FragmentActivity, p: CashPayment) {
    val ready = p.state == CashPayment.State.READY
    val onClick = if (ready) ({ model.updateCash(activity) }) else ({ model.show(Screen.CASH) })
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = if (ready) "Add it to Cash" else "Open Cash", onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val waiting = p.state in setOf(CashPayment.State.WAITING, CashPayment.State.READY, CashPayment.State.UNCLAIMED)
        Column(Modifier.weight(1f)) {
            Text(describe(p))
            val context = LocalContext.current
            val time = DateUtils.getRelativeTimeSpanString(context, p.at).toString()
            val note = p.note?.let { "“$it”" }
            // A note tells sent codes apart, so it stays beside what's become of them.
            val second = if (p.kind == CashPayment.Kind.SENT && note != null) listOfNotNull(status(p), note).joinToString(". ") else status(p) ?: note ?: time
            Text(second, style = Type.small, color = if (waiting) Palette.gold else Palette.muted, maxLines = 1)
        }
        // Moving between pockets doesn't change the total, so it gets no sign.
        val sign = when {
            p.kind == CashPayment.Kind.SENT && p.state != CashPayment.State.RECLAIMED -> "-"
            p.kind == CashPayment.Kind.RECEIVED -> "+"
            else -> ""
        }
        Text(sign + amount(p.grains, model.hidden, model.unit), style = Type.data, color = if (waiting) Palette.gold else Palette.ink)
    }
}

/** A short-lived line saying something worked. */
@Composable
internal fun Toast(model: AppModel) {
    model.toast?.let { Text(it, color = Palette.good) }
}

@Composable
internal fun CashDetails(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val mint = pocket.mint
    Page("Cash", back, {
        Message(model.message)
        Toast(model)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Action("Add from Savings", Modifier.weight(1f), Look.LINE, !model.busy) { model.startMove(true) }
            Action("Send cash", Modifier.weight(1f), enabled = !model.busy && pocket.grains > 0uL) { model.show(Screen.SEND_CASH) }
        }
        if (pocket.grains > 0uL) Action("Move to Savings", look = Look.QUIET, enabled = !model.busy) { model.startMove(false) }
    }) {
        Column {
            BigAmount(pocket.grains, model.unit, model.hidden)
            val holder = mint?.url ?: model.cash.suggestedMint
            Text(
                if (holder != null) "Ecash, held by ${host(holder)} ›" else "Ecash. Choose a mint ›",
                Modifier.clickable(onClickLabel = "Show the mint") { model.show(Screen.MINT) }.padding(vertical = 8.dp),
                style = Type.small,
                color = Palette.soft,
            )
        }
        Column {
            for (p in pocket.payments) {
                HorizontalDivider(color = Palette.rule)
                CashEntry(model, activity, p)
                if (p.state == CashPayment.State.UNCLAIMED) {
                    Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Action("Show code", Modifier.weight(1f), Look.QUIET, !model.busy) { model.showCashCode(activity, p.id) }
                        Action("Reclaim", Modifier.weight(1f), Look.QUIET, !model.busy) { model.reclaim(activity, p.id) }
                    }
                }
            }
            if (pocket.payments.isEmpty()) {
                HorizontalDivider(color = Palette.rule)
                Text(if (pocket.grains > 0uL) "Payments you make here will show up here." else "Nothing yet. Add some from Savings.", Modifier.padding(vertical = 14.dp), color = Palette.soft)
                if (mint == null && model.repo.cashNumber == null && model.cash.suggestedMint != null) {
                    Action(if (model.repo.device == null) "Used these words for cash before? Look for it" else "Used this code for cash before? Look for it", look = Look.QUIET, enabled = !model.busy) { model.updateCash(activity) }
                }
            }
        }
    }
}

/** Who holds the cash, and how much to trust them. */
@Composable
internal fun MintDetails(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val mint = pocket.mint
    val suggested = model.cash.suggestedMint
    Page("Mint", back, {
        Message(model.message)
        Toast(model)
        when {
            mint != null -> {}
            suggested != null -> Action("Look for cash", look = Look.LINE, enabled = !model.busy) { model.updateCash(activity) }
            else -> Action("Use this mint", enabled = !model.busy && model.mintUrl.isNotBlank()) { model.useMint(activity) }
        }
    }) {
        if (mint != null) {
            Text(host(mint.url), style = Type.title)
            Column {
                Line("Guardians", "${mint.guardians}")
                Line("Needed to pay out", "${mint.threshold}")
                Line("Cash limit", "${model.unit.format(pocket.cap)} ${model.unit.label}")
            }
            if (mint.names.isNotEmpty()) Text("Run by ${mint.names.joinToString(", ")}", style = Type.small, color = Palette.muted)
        } else if (suggested != null) {
            Text(host(suggested), style = Type.title)
            Text("Garner starts with the mint Scruple’s Android wallet uses. Look for cash if you’ve used ${if (model.repo.device == null) "these words" else "this code"} there.", color = Palette.soft)
        } else {
            Field("Mint address", model.mintUrl, { model.mintUrl = it }, "https://", keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
        }
        Text("A mint holds the coins behind your cash, and nobody has audited this one. Keep amounts small, and savings in Savings.", color = Palette.gold)
        Text(
            when {
                model.repo.device != null -> "Use this device’s code here only. Two devices with Cash on the same code can lose it."
                model.repo.cashNumber != null -> "This Cash has its own number, so it can’t clash with your other app’s. You can see the number in Settings, with your 24 words."
                else -> "Use Cash with these words here only. Two apps with Cash on the same words can lose it. To add another, choose “Use Cash on another device” in Settings."
            },
            style = Type.small,
            color = Palette.muted,
        )
    }
}

@Composable
internal fun SavingsDetails(model: AppModel, view: WalletView, back: () -> Unit) = Page("Savings", back, {
    Message(model.message)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Action("Receive", Modifier.weight(1f), Look.LINE) { model.show(Screen.RECEIVE) }
        Action("Send", Modifier.weight(1f)) { model.show(Screen.SEND) }
    }
    if (view.balance.spendable > 0uL) Action("Move to Cash", look = Look.QUIET, enabled = !model.busy) { model.startMove(true) }
}) {
    Column {
        BigAmount(savings(view), model.unit, model.hidden)
        Text("On-chain, held by you", Modifier.padding(vertical = 8.dp), style = Type.small, color = Palette.soft)
        val b = view.balance
        val change = ownChange(view)
        val fromOthers = b.incoming - change
        val unit = model.unit
        if (change > 0uL) Text("${amount(change, model.hidden, unit)} of it is change, back once your payment is in a block", style = Type.small, color = Palette.gold)
        if (fromOthers > 0uL) Text("+${amount(fromOthers, model.hidden, unit)} on its way to you, counted once it’s in a block", style = Type.small, color = Palette.gold)
        if (b.immature > 0uL) Text("+${amount(b.immature, model.hidden, unit)} mined, not ready to spend", style = Type.small, color = Palette.soft)
    }
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val moves = remember(view.history, pocket.payments) { moveTxids(view.history, pocket.payments) }
    Column {
        for (entry in view.history) {
            HorizontalDivider(color = Palette.rule)
            Entry(entry, model.hidden, model.unit, if (entry.txid in moves) "Moved to Cash" else null) { model.showPayment(entry.txid) }
        }
        if (view.history.isEmpty()) {
            HorizontalDivider(color = Palette.rule)
            Text("Nothing yet. Tap Receive to get your address.", Modifier.padding(vertical = 14.dp), color = Palette.soft)
        }
    }
}

@Composable
internal fun Move(model: AppModel, view: WalletView, activity: FragmentActivity, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val unit = model.unit
    val typed = unit.parse(model.amount)
    val from = if (model.intoCash) view.balance.spendable else pocket.grains
    val enough = typed != null && typed >= SMALLEST_PAYMENT && typed <= from
    Page(if (model.intoCash) "Move to Cash" else "Move to Savings", back, {
        Message(model.message)
        Action(if (model.busy) "Moving" else "Move it", enabled = enough && !model.busy) { model.move(activity) }
    }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val keys = if (unit == Denomination.GRAINS) KeyboardType.Number else KeyboardType.Decimal
            Field("Amount in ${unit.label}", model.amount, { model.amount = it }, "0", keyboard = KeyboardOptions(keyboardType = keys))
            val hint = when {
                typed != null && typed < SMALLEST_PAYMENT -> "The smallest move is ${unit.format(SMALLEST_PAYMENT)} ${unit.label}" to Palette.gold
                model.intoCash && typed != null && pocket.grains + typed > pocket.cap -> "More than Cash’s limit of ${unit.format(pocket.cap)} ${unit.label}" to Palette.gold
                else -> "${amount(from, model.hidden, unit)} in ${if (model.intoCash) "Savings" else "Cash"}" to Palette.muted
            }
            Text(hint.first, style = Type.small, color = hint.second)
        }
        if (model.intoCash) {
            Row(Modifier.border(1.dp, Palette.muted)) {
                FeeChoice(model, Fee.LOW, "Low", "can wait")
                FeeChoice(model, Fee.NORMAL, "Normal", "usual choice")
                FeeChoice(model, Fee.PRIORITY, "Priority", "when busy")
            }
            // Said once, before the first cash. After that it lives with the mint's details.
            if (pocket.mint == null) Text("Cash is held by a mint nobody has audited. Keep amounts small.", color = Palette.gold)
        }
    }
}

@Composable
internal fun SendCash(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val unit = model.unit
    val typed = unit.parse(model.amount)
    val ok = typed != null && typed > 0uL && typed <= pocket.grains
    Page("Send", back, {
        Message(model.message)
        Action(if (model.busy) "Creating code" else "Create cash code", enabled = ok && !model.busy) { model.sendCash(activity) }
    }) {
        PayFrom(model, cash = true)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val keys = if (unit == Denomination.GRAINS) KeyboardType.Number else KeyboardType.Decimal
            Field("Amount in ${unit.label}", model.amount, { model.amount = it }, "0", keyboard = KeyboardOptions(keyboardType = keys))
            Text("${amount(pocket.grains, model.hidden, unit)} in Cash", style = Type.small, color = Palette.muted)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Note", model.note, { if (it.length <= NOTE_LIMIT) model.note = it }, "Optional")
            Text("Anyone holding the cash can read it.", style = Type.small, color = Palette.muted)
        }
    }
}

/** The code of cash that was sent, and then a tick once someone has claimed it. */
@Composable
internal fun CashSent(model: AppModel, back: () -> Unit) {
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val sent = pocket.payments.find { it.id == model.made } ?: return
    val token = sent.token
    val context = LocalContext.current
    Page("Cash code", back, {
        if (token != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Action("Share", Modifier.weight(1f), Look.LINE) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, token)
                context.startActivity(Intent.createChooser(send, null))
            }
            // Whoever has the code can claim it.
            CopySecret("Scruple cash", token, Modifier.weight(1f))
        }
        Action("Done", look = if (token != null) Look.QUIET else Look.MAIN, onClick = back)
    }) {
        BigAmount(sent.grains, model.unit, model.hidden)
        sent.note?.let { Text("“$it”", color = Palette.soft) }
        if (token != null) {
            QrCode(token, "The cash as a QR code")
            Text("Waiting for someone to claim it", color = Palette.gold)
            Text("Whoever has this code can claim the cash. If nobody does, reclaim it from Cash.", style = Type.small, color = Palette.muted)
        } else {
            Row(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.check), null, Modifier.size(28.dp), tint = Palette.good)
                Text("Claimed", color = Palette.good)
            }
        }
    }
}

@Composable
internal fun Claim(model: AppModel, activity: FragmentActivity, back: () -> Unit) {
    val code = model.claiming ?: return
    val pocket by model.cash.view.collectAsStateWithLifecycle()
    val unit = model.unit
    val first = pocket.mint == null
    val problem = whyNotClaim(code, pocket.mint)
    // Where the cash will be kept. A code can name any of the mint's guardians, which would look like another mint.
    val keeper = if (problem == null) pocket.mint?.url ?: model.cash.suggestedMint ?: code.mintUrl else code.mintUrl
    Page("Cash for you", back, {
        Message(problem ?: model.message)
        if (problem == null) {
            Action(if (model.busy) "Claiming" else "Claim it", enabled = !model.busy) { model.claim(activity) }
        }
        Action("Not now", look = Look.QUIET, enabled = !model.busy) { model.show(Screen.HOME) }
    }) {
        BigAmount(code.grains, unit)
        code.note?.let { Text("“$it”", color = Palette.soft) }
        Column {
            Line("From the mint", host(keeper))
        }
        // Said once, before the first cash. After that it lives with the mint's details.
        if (first && problem == null) Text("Claiming starts your Cash pocket at this mint. Nobody has audited it, so keep amounts small.", color = Palette.gold)
    }
}
