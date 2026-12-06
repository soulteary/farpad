package io.github.soulteary.farpad;

enum TextReplacement {
    APPLIED, TOO_LONG, UNAVAILABLE;

    interface Writer { boolean set(String text, int caret); }

    static TextReplacement apply(String before, int start, int end, String input,
            int maxLength, Writer writer) {
        // TextView applies its LengthFilter to the entire ACTION_SET_TEXT payload.
        // Letting it truncate the payload can remove text following the selection.
        long length = (long) before.length() - (end - start) + input.length();
        if (maxLength >= 0 && length > maxLength) return TOO_LONG;
        String after = before.substring(0, start) + input + before.substring(end);
        return writer.set(after, start + input.length()) ? APPLIED : UNAVAILABLE;
    }
}
