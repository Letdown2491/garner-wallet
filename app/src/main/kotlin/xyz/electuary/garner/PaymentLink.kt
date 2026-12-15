package xyz.electuary.garner

import java.math.BigDecimal
import java.math.BigInteger
import java.net.URLDecoder

/** Why a payment link can't be used, in words to show. */
class BadLink(reason: String) : Exception(reason)

/**
 * A request to pay an address, from a `scruple:` link (the draft payment URI SIP) or a
 * `payto://scruple/` one (RFC 8905, which Nostr apps such as Satori use). [label] and [message]
 * come from whoever made the link, so they are only ever shown as the link's own words.
 * [legacy] marks an address in the old hex form, which says nothing about its network.
 */
data class PaymentLink(
    val address: String,
    val grains: ULong?,
    val label: String?,
    val message: String?,
    val legacy: Boolean = false,
) {
    companion object {
        /** Whether [text] is a link Garner reads, good or bad, rather than a bare address or anything else. */
        fun isLink(text: String): Boolean {
            val link = text.trim()
            return link.startsWith("payto:", ignoreCase = true) || link.startsWith("scruple:", ignoreCase = true)
        }

        /** The link in [text], or null if it isn't a link at all, such as a bare address. */
        fun parse(text: String): PaymentLink? {
            if (!isLink(text)) return null
            val link = text.trim()
            val payto = link.startsWith("payto:", ignoreCase = true)
            if (link.length > 2048) throw BadLink("This link is too long to be a payment.")

            val rest = link.substringBefore('#').substringAfter(':')
            val target = if (payto) {
                val path = rest.removePrefix("//")
                if (!path.startsWith("scruple/", ignoreCase = true)) throw BadLink("This link isn’t for a Scruple payment.")
                path.substringAfter('/')
            } else {
                rest.removePrefix("//")
            }
            val address = decode(target.substringBefore('?'))
            if (address.isEmpty()) throw BadLink("This link has no address in it.")
            // The SIP keeps old hex addresses out of scruple: links. Nostr apps such as Satori still
            // publish them as payment targets, so payto links may carry one.
            val legacy = payto && LEGACY.matches(address)
            if (':' in address && !legacy) throw BadLink("This link uses an old kind of address. Ask for a new one.")

            val fields = fields(target.substringAfter('?', ""))
            val label = fields[if (payto) "receiver-name" else "label"]
            return PaymentLink(
                address,
                fields["amount"]?.let { amount(it, payto) },
                label?.let { clean(it, 80) },
                fields["message"]?.let { clean(it, 120) },
                legacy,
            )
        }

        private val KEY = Regex("[A-Za-z0-9-]+")
        private val LEGACY = Regex("xsl[12]:[0-9a-fA-F]{64}")
        private val KNOWN = setOf("amount", "label", "message", "receiver-name")

        /** The fields after `?`, decoded. Repeats and unknown required fields make the link unusable. */
        private fun fields(query: String): Map<String, String> {
            val fields = mutableMapOf<String, String>()
            for (part in query.split('&')) {
                if (part.isEmpty()) continue
                if ('=' !in part) throw BadLink("This link is damaged.")
                val key = part.substringBefore('=').lowercase()
                if (!KEY.matches(key)) throw BadLink("This link is damaged.")
                if (key in fields) throw BadLink("This link gives its $key twice, so it can’t be trusted.")
                if (key.startsWith("req-") && key !in KNOWN) {
                    throw BadLink("This link needs something Garner doesn’t understand, so it can’t be paid here.")
                }
                fields[key] = decode(part.substringAfter('='))
            }
            return fields
        }

        private fun decode(text: String): String = try {
            URLDecoder.decode(text, "UTF-8")
        } catch (e: IllegalArgumentException) {
            throw BadLink("This link is damaged.")
        }

        private val AMOUNT = Regex("""\d+(\.\d{1,8})?|\.\d{1,8}""")
        private val MOST = BigInteger("18446744073709551615")

        /** XSL as grains, worked out exactly. Payto amounts name their currency first, as in `XSL:1.5`. */
        private fun amount(text: String, payto: Boolean): ULong {
            var number = text
            if (payto && ':' in text) {
                if (!text.substringBefore(':').equals("XSL", ignoreCase = true)) throw BadLink("This link asks for a currency other than XSL.")
                number = text.substringAfter(':')
            }
            if (!AMOUNT.matches(number)) throw BadLink("The amount in this link isn’t a number of XSL.")
            val grains = BigDecimal(number).movePointRight(8).toBigIntegerExact()
            if (grains.signum() <= 0 || grains > MOST) throw BadLink("The amount in this link can’t be paid.")
            return grains.toString().toULong()
        }

        /**
         * Text from the link, safe to show: line breaks and runs of spaces become one space, and
         * invisible characters go, so "Coin​base" can't pass for "Coinbase". Null if nothing's left.
         */
        internal fun clean(text: String, limit: Int): String? {
            val kept = StringBuilder()
            text.codePoints().forEach { c ->
                val type = Character.getType(c)
                when {
                    Character.isWhitespace(c) || Character.isSpaceChar(c) -> kept.append(' ')
                    type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() -> Unit
                    else -> kept.appendCodePoint(c)
                }
            }
            val tidy = kept.replace(Regex(" {2,}"), " ").trim()
            if (tidy.isEmpty()) return null
            if (tidy.codePointCount(0, tidy.length) <= limit) return tidy
            return tidy.substring(0, tidy.offsetByCodePoints(0, limit - 1)).trimEnd() + "…"
        }
    }
}
