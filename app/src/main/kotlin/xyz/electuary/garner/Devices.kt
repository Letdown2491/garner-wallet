package xyz.electuary.garner

import org.json.JSONObject
import xyz.electuary.WalletException
import xyz.electuary.deviceCodeNumber

/** Whether the wallet's words are used anywhere but here. Cash is only safe if they aren't. */
enum class WordsUse {
    /** Wallets from before 0.4.0 were never asked. */
    UNKNOWN,
    ONLY_HERE,
    ELSEWHERE,
}

/** Another device this wallet has made a code for. Its code isn't kept here: the words make it again. */
data class Device(val number: Long, val name: String, val state: State) {
    enum class State { IN_USE, RETIRED, LOST }

    val title get() = name.ifEmpty { "Device $number" }

    fun toJson(): JSONObject = JSONObject().put("number", number).put("name", name).put("state", state.name)

    companion object {
        fun fromJson(o: JSONObject) = Device(o.getLong("number"), o.getString("name"), State.valueOf(o.getString("state")))
    }
}

/** A device's code, which can spend everything on that device. */
class DeviceCode(val number: Long, val name: String, val code: String)

const val DEVICE_NAME_LIMIT = 40

/** The most devices Garner lists again after a restore. */
const val MOST_DEVICES = 100L

/** Whether [text] is meant as a device code, even a damaged one, rather than words. */
fun looksLikeDeviceCode(text: String): Boolean = text.trim().startsWith("xslsub", ignoreCase = true)

/** Whether a stored [secret] is a device code. It doesn't turn the secret into a string. */
fun isDeviceCode(secret: ByteArray): Boolean {
    val start = "xslsubA".toByteArray()
    return secret.size > start.size && start.indices.all { secret[it] == start[it] }
}

/**
 * What someone typed or pasted, in the form Garner stores: words in lower case with single spaces,
 * or a device code without the space around it. The key to the ecash file is made from this, and the
 * ecash library takes a device code only when it's exact.
 */
fun tidySecret(typed: String): String =
    if (looksLikeDeviceCode(typed)) typed.trim() else typed.trim().lowercase().split(Regex("\\s+")).joinToString(" ")

/** What's in the device code box: nothing yet, a good code's number, or what's wrong with it. */
sealed interface TypedCode {
    data object Empty : TypedCode
    data class Good(val number: Long) : TypedCode
    data class Bad(val problem: String) : TypedCode
}

/** Read a typed or pasted device code. Words are refused: an extra device must never keep them. */
fun readDeviceCode(typed: String): TypedCode = when {
    typed.isBlank() -> TypedCode.Empty
    !looksLikeDeviceCode(typed) && typed.trim().contains(Regex("\\s")) ->
        TypedCode.Bad("Those look like recovery words. Don’t type them here: get a device code from the wallet that has them.")
    !looksLikeDeviceCode(typed) -> TypedCode.Bad("That isn’t a device code. They start with xslsubA.")
    else -> try {
        TypedCode.Good(deviceCodeNumber(typed.trim().toByteArray()).toLong())
    } catch (e: WalletException) {
        TypedCode.Bad("That device code is damaged or incomplete. Scan it, or copy all of it again.")
    }
}
