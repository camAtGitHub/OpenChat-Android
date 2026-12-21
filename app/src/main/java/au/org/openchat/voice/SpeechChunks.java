package au.org.openchat.voice;

import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SpeechChunks {
    private static final Pattern END = Pattern.compile("([.!?]+)[\"”’')]*\\s+|\\n{2,}");
    private static final Pattern DOTS = Pattern.compile("\\.{3,}");
    private static final String ELLIPSIS = "[ \\t]*(?:\\.{3,}|…+)[ \\t]*";
    private static final Pattern ELLIPSIS_BEFORE_PUNCTUATION = Pattern.compile(ELLIPSIS + "(?=[!?,;:])");
    private static final Pattern FINAL_ELLIPSIS = Pattern.compile(ELLIPSIS + "(?=[\"”’')]*\\s*$)");
    private static final Pattern ELLIPSIS_BEFORE_QUOTE = Pattern.compile(ELLIPSIS + "(?=[\"”’')])");
    private static final Pattern MID_SENTENCE_ELLIPSIS = Pattern.compile(ELLIPSIS);
    private static final Pattern ABBREVIATION = Pattern.compile(
            "(?i)(?:\\b(?:mr|mrs|ms|dr|prof|sr|jr|st|vs|etc|fig|no)\\.|\\b(?:[a-z]\\.){1,3})$");
    private static final int MAX = 550;
    private final Consumer<String> receiver;
    private final StringBuilder buffer = new StringBuilder();
    private boolean first = true;

    SpeechChunks(Consumer<String> receiver) { this.receiver = receiver; }

    void append(String text) {
        buffer.append(text);
        for (int end; (end = boundary()) > 0;) send(end);
    }

    void finish() { send(buffer.length()); }

    private int boundary() {
        int minimum = first ? 55 : 150;
        Matcher sentence = END.matcher(buffer);
        while (sentence.find()) {
            int end = sentence.end();
            if (end > MAX) break;
            if (end < minimum) continue;
            String punctuation = sentence.group(1);
            if (punctuation == null || sentence.group().contains("\n\n")) return end;
            if (!DOTS.matcher(punctuation).matches()
                    && !ABBREVIATION.matcher(buffer.substring(0, end).trim()).find()) return end;
        }
        if (buffer.length() <= MAX) return 0;
        for (int i = MAX; i > MAX / 2; i--) {
            if (Character.isWhitespace(buffer.charAt(i))) return i + 1;
        }
        return Character.isHighSurrogate(buffer.charAt(MAX - 1)) ? MAX - 1 : MAX;
    }

    private void send(int end) {
        String text = buffer.substring(0, end)
                .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                .replaceAll("(?m)^\\s{0,3}#{1,6} +", "")
                .replace("*", "").replace("`", "").trim();
        buffer.delete(0, end);
        if (!text.isEmpty()) {
            // Give speech models a short pause while leaving the chat text intact.
            text = ELLIPSIS_BEFORE_PUNCTUATION.matcher(text).replaceAll("");
            text = FINAL_ELLIPSIS.matcher(text).replaceAll(".");
            text = ELLIPSIS_BEFORE_QUOTE.matcher(text).replaceAll(",");
            text = MID_SENTENCE_ELLIPSIS.matcher(text).replaceAll(", ");
            first = false;
            receiver.accept(text);
        }
    }
}
