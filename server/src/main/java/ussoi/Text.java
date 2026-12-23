package ussoi;

/** Makes text from the network safe to log and store. */
public final class Text {
    public static String clean(String value, int maxLength) {
        String oneLine = value.replaceAll("\\p{Cntrl}", " ").strip();
        return oneLine.length() <= maxLength ? oneLine : oneLine.substring(0, maxLength);
    }

    private Text() {}
}
