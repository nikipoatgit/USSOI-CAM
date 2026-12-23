package ussoi.shell;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds the lines in what an admin types, for the command log. It sees keys, not what the shell makes of them: a line
 * finished with Tab or taken from the history is marked, because its full text is known only to the phone.
 */
final class TypedLines {
    static final String INCOMPLETE = " [Tab, history or cursor keys used]";
    private static final int MAX_BYTES = 1000;
    private static final int ESC = 0x1b;

    private enum Escape { NONE, STARTED, SEQUENCE, ONE_MORE }

    private final byte[] line = new byte[MAX_BYTES];
    private int length;
    private boolean incomplete;
    private Escape escape = Escape.NONE;
    private final StringBuilder sequence = new StringBuilder();

    /** The lines that these bytes finish. Empty ones are left out. */
    List<String> feed(byte[] typed) {
        List<String> finished = new ArrayList<>();
        for (byte b : typed) {
            int key = b & 0xff;
            if (escape != Escape.NONE) {
                inEscape(key);
                continue;
            }
            switch (key) {
                case ESC -> escape = Escape.STARTED;
                case '\r', '\n' -> finish(finished);
                case 0x7f, 0x08 -> deleteCharacter();
                case 0x15, 0x03 -> clear();           // Ctrl U, Ctrl C
                case 0x17 -> deleteWord();            // Ctrl W
                default -> {
                    if (key < 0x20) incomplete = true;
                    else if (length < MAX_BYTES) line[length++] = b;
                }
            }
        }
        return finished;
    }

    private void inEscape(int key) {
        switch (escape) {
            case STARTED -> {
                sequence.setLength(0);
                escape = key == '[' ? Escape.SEQUENCE : key == 'O' ? Escape.ONE_MORE : Escape.NONE;
                if (escape == Escape.NONE) incomplete = true;
            }
            case SEQUENCE -> {
                if (sequence.length() < 16) sequence.append((char) key);
                if (key < 0x40 || key > 0x7e) return;
                escape = Escape.NONE;
                // The marks around pasted text change nothing.
                String done = sequence.toString();
                if (!done.equals("200~") && !done.equals("201~")) incomplete = true;
            }
            default -> {
                escape = Escape.NONE;
                incomplete = true;
            }
        }
    }

    private void finish(List<String> finished) {
        String text = new String(line, 0, length, StandardCharsets.UTF_8).strip();
        if (!text.isEmpty() || incomplete) finished.add(incomplete ? (text + INCOMPLETE).strip() : text);
        clear();
    }

    private void clear() {
        length = 0;
        incomplete = false;
    }

    private void deleteCharacter() {
        while (length > 0 && (line[--length] & 0xc0) == 0x80) { }  // the later bytes of one UTF-8 character
    }

    private void deleteWord() {
        while (length > 0 && line[length - 1] == ' ') length--;
        while (length > 0 && line[length - 1] != ' ') length--;
    }
}
