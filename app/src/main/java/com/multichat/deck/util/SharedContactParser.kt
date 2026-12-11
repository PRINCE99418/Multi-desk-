package com.multichat.deck.util

import com.multichat.deck.data.model.normalizePhoneToJid

data class ParsedSharedContact(
    val displayName: String,
    val phoneDigits: String,
    val chatJid: String
)

object SharedContactParser {

    private val waLinkRegex = Regex(
        """(?:wa\.me/|api\.whatsapp\.com/send\?[^#\s]*phone=)(\+?[0-9]{7,15})""",
        RegexOption.IGNORE_CASE
    )
    private val phoneRegex = Regex("""\+?[0-9][0-9\s\-().]{6,20}[0-9]""")

    fun parseVCard(vcardText: String, defaultCountryCode: String = "92"): ParsedSharedContact? {
        if (!vcardText.contains("VCARD", ignoreCase = true) && !vcardText.contains("TEL", ignoreCase = true)) {
            return null
        }
        var name: String? = null
        var phone: String? = null
        for (rawLine in vcardText.lines()) {
            val line = rawLine.trim()
            if (line.startsWith("FN", ignoreCase = true) && line.contains(":")) {
                val value = line.substringAfter(":").trim()
                if (value.isNotBlank() && name == null) name = value
            } else if (line.startsWith("N:", ignoreCase = true) && name == null) {
                val parts = line.substringAfter(":").split(";").filter { it.isNotBlank() }
                if (parts.isNotEmpty()) name = parts.reversed().joinToString(" ").trim()
            } else if (line.startsWith("TEL", ignoreCase = true) && line.contains(":")) {
                val value = line.substringAfter(":").trim()
                val digits = value.filter { it.isDigit() }
                if (digits.length >= 7 && phone == null) {
                    phone = value
                }
            }
        }
        val foundPhone = phone ?: return null
        val jid = toJidFromRawPhone(foundPhone, defaultCountryCode) ?: return null
        val digits = jid.substringBefore("@")
        return ParsedSharedContact(
            displayName = name?.takeIf { it.isNotBlank() } ?: "+$digits",
            phoneDigits = digits,
            chatJid = jid
        )
    }

    fun parseSharedText(text: String, subject: String? = null, defaultCountryCode: String = "92"): ParsedSharedContact? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        parseVCard(trimmed, defaultCountryCode)?.let { return it }

        waLinkRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { linkNum ->
            val jid = toJidFromRawPhone(linkNum, defaultCountryCode)
            if (jid != null) {
                val digits = jid.substringBefore("@")
                val cleanName = subject?.trim()?.takeIf { it.isNotBlank() } ?: "+$digits"
                return ParsedSharedContact(cleanName, digits, jid)
            }
        }

        val match = phoneRegex.find(trimmed) ?: return null
        val rawNum = match.value
        val jid = toJidFromRawPhone(rawNum, defaultCountryCode) ?: return null
        val digits = jid.substringBefore("@")
        val remainingName = trimmed
            .replace(rawNum, "")
            .lines()
            .firstOrNull { it.trim().length in 2..40 && it.any { c -> c.isLetter() } }
            ?.trim()
        val display = subject?.trim()?.takeIf { it.isNotBlank() }
            ?: remainingName
            ?: "+$digits"
        return ParsedSharedContact(
            displayName = display,
            phoneDigits = digits,
            chatJid = jid
        )
    }

    private fun toJidFromRawPhone(rawPhone: String, defaultCountryCode: String): String? {
        val trimmed = rawPhone.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < 7) return null
        return when {
            trimmed.startsWith("+") -> "${digits}@s.whatsapp.net"
            digits.startsWith("00") && digits.length > 9 -> "${digits.drop(2)}@s.whatsapp.net"
            else -> normalizePhoneToJid(defaultCountryCode, digits)
        }
    }
}
