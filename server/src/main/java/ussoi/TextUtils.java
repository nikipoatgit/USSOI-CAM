package ussoi;

import java.util.regex.Pattern;

/** Makes text from the network safe to log and store. */
public final class TextUtils {
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");

    /**
     * Replaces control characters with spaces, so that the text stays on one line, and cuts it to the given length.
     *
     * @param value not null
     * @param maxLength in characters
     * @return may be empty, never null
     */
    public static String clean(String value, int maxLength) {
        String oneLine = CONTROL.matcher(value).replaceAll(" ").strip();
        return oneLine.length() <= maxLength ? oneLine : oneLine.substring(0, maxLength);
    }

    private TextUtils() {}
}
