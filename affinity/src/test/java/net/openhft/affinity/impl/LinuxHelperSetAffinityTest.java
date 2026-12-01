/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity.impl;

import net.openhft.affinity.Affinity;
import net.openhft.affinity.BaseAffinityTest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class LinuxHelperSetAffinityTest extends BaseAffinityTest {
    @BeforeAll
    static void checkJniLibraryPresent() {
        assumeTrue(LinuxJNAAffinity.LOADED);
    }

    @Test
    void cpuBeyondCpuSetSizeIsRejected() {
        BitSet affinity = new BitSet();
        affinity.set(1024);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> LinuxHelper.sched_setaffinity(affinity));
        assertTrue(e.getMessage().contains("1024"), e.getMessage());
    }

    @Test
    void farBeyondCpuSetSizeIsRejected() {
        BitSet affinity = new BitSet();
        affinity.set(1);
        affinity.set(2000);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> LinuxHelper.sched_setaffinity(0, affinity));
        assertTrue(e.getMessage().contains("2000"), e.getMessage());
    }

    @Test
    void emptyAffinityIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> LinuxHelper.sched_setaffinity(new BitSet()));
    }

    @Test
    void highestCpuSetBitReachesTheKernel() {
        // CPU 1023 fits in cpu_set_t, so the call reaches sched_setaffinity; it fails there
        // only when the host has no CPU 1023.
        BitSet affinity = new BitSet();
        affinity.set(1023);
        try {
            LinuxHelper.sched_setaffinity(affinity);
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("errno="), expected.getMessage());
        } finally {
            Affinity.resetToBaseAffinity();
        }
    }
}
