package io.github.soulteary.farpad

internal enum class TextReplacement {
    APPLIED, TOO_LONG, UNAVAILABLE;

    fun interface Writer {
        fun set(text: String, caret: Int): Boolean
    }

    companion object {
        @JvmStatic
        fun apply(before: String, start: Int, end: Int, input: String, maxLength: Int, writer: Writer): TextReplacement {
            // TextView applies its LengthFilter to the entire ACTION_SET_TEXT payload.
            // Truncation could remove the suffix after the selection.
            val length = before.length.toLong() - (end - start) + input.length
            if (maxLength >= 0 && length > maxLength) return TOO_LONG
            val after = before.substring(0, start) + input + before.substring(end)
            return if (writer.set(after, start + input.length)) APPLIED else UNAVAILABLE
        }
    }
}
