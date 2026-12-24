package ussoi.shell;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShellLineParserTest {
    private final ShellLineParser typed = new ShellLineParser();

    private List<String> type(String keys) {
        return typed.feed(keys.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void findsLinesOverSeveralMessages() {
        assertEquals(List.of(), type("ls "));
        assertEquals(List.of("ls -l", "pwd"), type("-l\r\r  pwd \n"));
        assertEquals(List.of("last"), type("last\r"));
    }

    @Test
    void followsCorrections() {
        assertEquals(List.of("ls"), type("lx\u007fs\r"));
        assertEquals(List.of("cat"), type("caté\u007f\r"));
        assertEquals(List.of("b"), type("a\u0015b\r"));
        assertEquals(List.of("ls b"), type("ls aa \u0017b\r"));
        assertEquals(List.of(), type("rm x\u0003\r"));
        assertEquals(List.of("x"), type("\u007f\u007fx\r"));
    }

    @Test
    void marksWhatOnlyThePhoneKnows() {
        assertEquals(List.of("cd Dow" + ShellLineParser.INCOMPLETE), type("cd Dow\t\r"));
        assertEquals(List.of(ShellLineParser.INCOMPLETE.strip()), type("\u001b[A\r"));
        assertEquals(List.of("a" + ShellLineParser.INCOMPLETE), type("\u001bOAa\r"));
        assertEquals(List.of("next"), type("next\r"));
    }

    @Test
    void readsPastedTextAndLimitsALine() {
        assertEquals(List.of("a b"), type("\u001b[200~a b\u001b[201~\r"));
        assertEquals(1000, type("x".repeat(5000) + "\r").getFirst().length());
    }
}
