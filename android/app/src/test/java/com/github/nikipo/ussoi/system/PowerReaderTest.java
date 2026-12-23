package com.github.nikipo.ussoi.system;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PowerReaderTest {

    @Test
    public void signComesFromChargingAndUnitFromSize() {
        assertEquals(Integer.valueOf(-850), PowerReader.milliamps(850_000, false));
        assertEquals(Integer.valueOf(1200), PowerReader.milliamps(-1_200_000, true));
        assertEquals(Integer.valueOf(-430), PowerReader.milliamps(430, false));
    }

    @Test
    public void unknownIsNull() {
        assertNull(PowerReader.milliamps(Integer.MIN_VALUE, false));
        assertNull(PowerReader.milliamps(0, false));
    }
}
