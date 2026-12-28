/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity.impl;

import net.openhft.affinity.BaseAffinityTest;
import org.junit.jupiter.api.Test;

import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;

class UtilitiesTest extends BaseAffinityTest {

    private static String hex(BitSet set, int... bits) {
        set.clear();
        for (int b : bits) {
            set.set(b);
        }
        return Utilities.toHexString(set);
    }

    private static String bin(BitSet set, int... bits) {
        set.clear();
        for (int b : bits) {
            set.set(b);
        }
        return Utilities.toBinaryString(set);
    }

    @Test
    void testToHexString() {
        BitSet set = new BitSet();
        assertEquals("", hex(set));
        assertEquals("1", hex(set, 0));
        assertEquals("10", hex(set, 4));
        assertEquals(Long.toHexString(1L << 63), hex(set, 63));
        assertEquals("10000000000000000", hex(set, 64));
        assertEquals("100000000000000000000000000000001", hex(set, 0, 128));
    }

    @Test
    void toHexStringWritesHighestWordFirstAndPadsLowerWords() {
        BitSet set = new BitSet();
        assertEquals("10000000000000001", hex(set, 0, 64));
        assertEquals("10000000000000010", hex(set, 4, 64));
        assertEquals("100000000000000001", hex(set, 0, 68));
        assertEquals("18000000000000000", hex(set, 63, 64));
        // CPUs {4, 64} must not print the same mask as CPUs {0, 8}
        assertNotEquals(hex(set, 0, 8), hex(set, 4, 64));
        assertEquals("101", hex(set, 0, 8));
    }

    @Test
    void testToBinaryString() {
        BitSet set = new BitSet();
        assertEquals("", bin(set));
        assertEquals("1", bin(set, 0));
        assertEquals("10000", bin(set, 4));
        assertEquals(Long.toBinaryString(1L << 63), bin(set, 63));
        assertEquals("1" + zeros(64), bin(set, 64));
        assertEquals("1" + zeros(127) + "1", bin(set, 0, 128));
    }

    @Test
    void toBinaryStringWritesHighestWordFirstAndPadsLowerWords() {
        BitSet set = new BitSet();
        assertEquals("1" + zeros(63) + "1", bin(set, 0, 64));
        assertEquals("1" + zeros(59) + "10000", bin(set, 4, 64));
        assertEquals("11" + zeros(63), bin(set, 63, 64));
    }

    private static String zeros(int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append('0');
        }
        return sb.toString();
    }
}
