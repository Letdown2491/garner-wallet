package xyz.electuary.garner

import java.security.SecureRandom
import org.json.JSONObject
import xyz.electuary.WalletException
import xyz.electuary.deviceCodeNumber

/** Whether the wallet's words are used for Cash anywhere but here. Two apps with Cash on the same words can lose it. */
enum class WordsUse {
    /** Restored from words, and not asked yet. Garner asks before the first use of Cash. */
    UNKNOWN,

    /** Cash runs on the words themselves. */
    ONLY_HERE,

    /** Cash runs on a wallet of its own, made from the words and the Cash number. */
    ELSEWHERE,
}

/** Another device this wallet has made a code for. Its code isn't kept here: the words make it again. */
data class Device(
    val number: Long,
    /** When it was added here, in seconds since 1970. */
    val added: Long,
    val inUse: Boolean = true,
    /** Whether it was added before a restore, and looked up again by its number. */
    val found: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("number", number).put("added", added).put("inUse", inUse).put("found", found)

    companion object {
        fun fromJson(o: JSONObject) = Device(o.getLong("number"), o.optLong("added"), o.optBoolean("inUse", true), o.optBoolean("found"))
    }
}

/** A device's code, which can spend everything on that device. */
class DeviceCode(val number: Long, val code: String)

private const val HIGHEST_NUMBER = 0xFFFF_FFFFL

/**
 * A number for a wallet made from words that may have been used elsewhere, where nobody can say
 * which numbers are taken. Picked from over three billion, so two apps won't pick the same one.
 * Always ten digits, so a missing one shows.
 */
fun randomNumber(random: SecureRandom = SecureRandom()): Long =
    1_000_000_000L + (random.nextDouble() * (HIGHEST_NUMBER - 1_000_000_000L + 1)).toLong()

/** A Cash or device number in groups of three, which are easier to copy by hand. */
fun showNumber(number: Long): String = number.toString().reversed().chunked(3).joinToString(" ").reversed()

/** A Cash or device number as someone typed it, or null if it can't be one. */
fun readNumber(typed: String): Long? = readBlock(typed)?.takeIf { it in 1uL..HIGHEST_NUMBER.toULong() }?.toLong()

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

/** What's in the restore box: words or nothing yet, a good device code, or a code with something wrong. */
sealed interface TypedCode {
    data object NotACode : TypedCode
    data class Good(val number: Long) : TypedCode
    data class Bad(val problem: String) : TypedCode
}

/** Read a typed or pasted device code. */
fun readDeviceCode(typed: String): TypedCode = when {
    !looksLikeDeviceCode(typed) -> TypedCode.NotACode
    else -> try {
        TypedCode.Good(deviceCodeNumber(typed.trim().toByteArray()).toLong())
    } catch (e: WalletException) {
        TypedCode.Bad("That code is damaged or incomplete. Scan it, or copy all of it again.")
    }
}
