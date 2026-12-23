package com.github.nikipo.ussoi.control;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.Envelope;
import ussoi.v1.IceCandidate;
import ussoi.v1.Signal;

public class KeptSignalsTest {

    private final KeptSignals kept = new KeptSignals();

    private static Envelope.Builder ice(String candidate) {
        return Envelope.newBuilder().setSignal(Signal.newBuilder()
                .setIce(IceCandidate.newBuilder().setCandidate(candidate)));
    }

    private static Envelope.Builder answer() {
        return Envelope.newBuilder().setSignal(Signal.newBuilder().setAnswerSdp("answer"));
    }

    private List<String> taken() {
        List<String> out = new ArrayList<>();
        for (Envelope.Builder signal : kept.takeForNewConnection()) {
            out.add(signal.getSignal().hasIce() ? signal.getSignal().getIce().getCandidate() : "answer");
        }
        return out;
    }

    @Test
    public void candidatesAreRepeatedAndAnAnswerIsSentOnce() {
        kept.add(ice("a"), true);
        kept.add(answer(), false);
        kept.add(ice("b"), false);
        assertEquals(List.of("a", "answer", "b"), taken());
        assertEquals(List.of("a", "b"), taken());
        kept.add(answer(), true);
        assertEquals(List.of("a", "b"), taken());
        kept.clear();
        assertEquals(List.of(), taken());
    }

    @Test
    public void keepsTheNewest() {
        for (int i = 0; i <= KeptSignals.MAX; i++) kept.add(ice("c" + i), false);
        List<String> all = taken();
        assertEquals(KeptSignals.MAX, all.size());
        assertEquals("c1", all.get(0));
    }
}
