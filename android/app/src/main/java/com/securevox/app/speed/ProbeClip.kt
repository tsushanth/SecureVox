package com.securevox.app.speed

import com.securevox.app.whisper.WhisperLanguage

/** The bundled probe clips (assets/probe, CC0 Common Voice speech, each under 5 s) and how to read them. */
object ProbeClip {
    /** Which clip speaks for [language]: Hindi and Hinglish time the (token-dense) Hindi clip, everything else the English one. */
    fun idFor(language: WhisperLanguage): String =
        if (language == WhisperLanguage.HINDI || language == WhisperLanguage.HINGLISH) "hi" else "en"

    fun assetFor(clipId: String): String = "probe/probe_$clipId.wav"

    /** The language the decoder is told for a clip. */
    fun decoderLanguage(clipId: String): String = if (clipId == "hi") "hi" else "en"

    /**
     * Float samples (-1..1) of a 16 kHz mono 16-bit PCM WAV, or null for anything else (so a wrong asset can never be
     * timed as if it were the right one). Walks the chunks instead of assuming a 44-byte header.
     */
    fun decodeWav(bytes: ByteArray): FloatArray? {
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var pos = 12
        var fmtOk = false
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = le32(bytes, pos + 4)
            val body = pos + 8
            if (size < 0) return null
            when (id) {
                "fmt " -> {
                    if (body + 16 > bytes.size) return null
                    val format = le16(bytes, body)
                    val channels = le16(bytes, body + 2)
                    val rate = le32(bytes, body + 4)
                    val bits = le16(bytes, body + 14)
                    fmtOk = format == 1 && channels == 1 && rate == 16_000 && bits == 16
                    if (!fmtOk) return null
                }
                "data" -> {
                    if (!fmtOk) return null
                    val n = minOf(size, bytes.size - body) / 2
                    if (n <= 0) return null
                    return FloatArray(n) { i -> (le16s(bytes, body + i * 2)) / 32768f }
                }
            }
            pos = body + size + (size and 1)
        }
        return null
    }

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun le16s(b: ByteArray, o: Int) = le16(b, o).toShort().toInt()
    private fun le32(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
}
