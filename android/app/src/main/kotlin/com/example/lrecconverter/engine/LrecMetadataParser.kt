package com.example.lrecconverter.engine

internal data class LrecMetadataInfo(
    val productName: String?,
    val productVersion: String?,
)

internal object LrecMetadataParser {
    private val VERSION_REGEX = Regex("""V\d+\.\d+(?:\.\d+)*""", RegexOption.IGNORE_CASE)

    /**
     * Extracts safe product/version markers from channel-8 metadata payload without assuming
     * fixed offsets across unverified LREC variants. Returns null fields when unknown.
     */
    fun parseMetadata(payload: ByteArray): LrecMetadataInfo {
        if (payload.size <= LrecProtocolConstants.MIN_PAYLOAD_BYTES) {
            return LrecMetadataInfo(productName = null, productVersion = null)
        }

        val tokens = extractAsciiTokens(payload)
        val productName = tokens.firstOrNull { token ->
            token.equals("Linktivity", ignoreCase = true) ||
                token.equals("Mitel", ignoreCase = true) ||
                token.equals("Inter-Tel", ignoreCase = true)
        }
        val productVersion = tokens.firstNotNullOfOrNull { token ->
            VERSION_REGEX.find(token)?.value
        }
        return LrecMetadataInfo(productName = productName, productVersion = productVersion)
    }

    /**
     * Checks whether a channel-2 / subtype-0x8004 packet contains the observed candidate
     * audio framing marker (0x10 0x04 at offset >= 16 with 277 remaining bytes).
     */
    fun isCandidateAudioPacket(packet: LrecPacket): Boolean {
        if (packet.channel != LrecProtocolConstants.CHANNEL_AUDIO ||
            packet.subtype != LrecProtocolConstants.SUBTYPE_AUDIO_DATA
        ) {
            return false
        }
        val payload = packet.payload
        val searchLimit = payload.size - 1
        for (j in LrecProtocolConstants.AUDIO_INTERNAL_SEARCH_START until searchLimit) {
            if ((payload[j].toInt() and 0xFF) == LrecProtocolConstants.AUDIO_INTERNAL_MARKER_0 &&
                (payload[j + 1].toInt() and 0xFF) == LrecProtocolConstants.AUDIO_INTERNAL_MARKER_1
            ) {
                return (payload.size - j) == LrecProtocolConstants.AUDIO_INTERNAL_REMAINING_BYTES
            }
        }
        return false
    }

    fun formatTypeKey(channel: Int, subtype: Int): String {
        return "ch$channel:${subtype.toString(16).padStart(4, '0')}"
    }

    private fun extractAsciiTokens(payload: ByteArray): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        for (i in LrecProtocolConstants.MIN_PAYLOAD_BYTES until payload.size) {
            val c = payload[i].toInt() and 0xFF
            if (c in 0x20..0x7E) {
                current.append(c.toChar())
            } else {
                if (current.length >= 3) {
                    tokens.add(current.toString().trim())
                }
                current.setLength(0)
            }
        }
        if (current.length >= 3) {
            tokens.add(current.toString().trim())
        }
        return tokens
    }
}
