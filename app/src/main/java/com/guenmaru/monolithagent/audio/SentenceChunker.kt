package com.guenmaru.monolithagent.audio

/**
 * Splits streaming LLM output tokens into speakable Japanese/English clauses
 * on sentence boundaries (。！？!?\n) so TTS can begin speaking with low latency.
 */
class SentenceChunker(
    private val minClauseChars: Int = 6
) {
    private val buffer = StringBuilder()
    private val delimiters = setOf('。', '！', '？', '!', '?', '\n')

    fun append(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        val emitted = mutableListOf<String>()
        for (ch in delta) {
            buffer.append(ch)
            if (ch in delimiters && buffer.length >= minClauseChars) {
                val sentence = sanitizeForSpeech(buffer.toString())
                buffer.clear()
                if (sentence.isNotEmpty()) {
                    emitted.add(sentence)
                }
            }
        }
        return emitted
    }

    fun flush(): String? {
        if (buffer.isEmpty()) return null
        val sentence = sanitizeForSpeech(buffer.toString())
        buffer.clear()
        return sentence.takeIf { it.isNotEmpty() }
    }

    fun clear() {
        buffer.clear()
    }

    private fun sanitizeForSpeech(raw: String): String =
        raw.replace(Regex("[*#`>\\-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
