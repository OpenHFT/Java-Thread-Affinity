/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.Utilities;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static net.openhft.affinity.AffinityLock.PROCESSORS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Pins the documented numbering: {@code acquireLockLastMinus(n)} counts from one ({@code 1..PROCESSORS-1}),
 * {@code "last-N"} from zero, {@code n == PROCESSORS} is rejected (keeping CPU 0 reserved),
 * and hybrid topologies prefer performance cores first.
 */
class AffinityLockLastMinusNumberingTest extends BaseAffinityTest {

    private static int cpuOf(AffinityLock lock) {
        try {
            return lock.cpuId();
        } finally {
            lock.close();
        }
    }

    @Test
    void lastMinusOneIsTheLastSelectableCpuAndMatchesLastStringSyntax() throws Exception {
        assumeTrue(Utilities.ISLINUX);
        assumeTrue(PROCESSORS > 3);

        int cpu1 = cpuOf(AffinityLock.acquireLockLastMinus(1));
        assertTrue(cpu1 > 0 && cpu1 < PROCESSORS);
        assertEquals(cpu1, cpuOf(AffinityLock.acquireLock("last")));

        int cpu2 = cpuOf(AffinityLock.acquireLockLastMinus(2));
        assertTrue(cpu2 > 0 && cpu2 < PROCESSORS && cpu2 != cpu1);
        assertEquals(cpu2, cpuOf(AffinityLock.acquireLock("last-1")));

        int cpu3 = cpuOf(AffinityLock.acquireLockLastMinus(3));
        assertTrue(cpu3 > 0 && cpu3 < PROCESSORS && cpu3 != cpu2 && cpu3 != cpu1);
        assertEquals(cpu3, cpuOf(AffinityLock.acquireLock("last-2")));

        // On hybrid Intel Linux hosts, -1 must pick the highest performance (P-core) CPU first.
        Path coreCpus = Paths.get("/sys/devices/cpu_core/cpus");
        Path atomCpus = Paths.get("/sys/devices/cpu_atom/cpus");
        if (Files.isRegularFile(coreCpus) && Files.isRegularFile(atomCpus)) {
            String coreText = new String(Files.readAllBytes(coreCpus), StandardCharsets.UTF_8).trim();
            int highestCore = highestCpuInList(coreText, PROCESSORS);
            if (highestCore > 0)
                assertEquals(highestCore, cpu1, "last-minus(1) must prefer highest P-core on hybrid topology");
        }
    }

    @Test
    void processorsOffsetIsRejectedKeepingCpuZeroReserved() {
        assertNoLock(PROCESSORS);
    }

    @Test
    void zeroOffsetReturnsAnUnallocatedLock() {
        assertNoLock(0);
    }

    @Test
    void onePastTheLayoutCannotReserveAnyCpu() {
        assertNoLock(PROCESSORS + 1);
    }

    @Test
    void fivePastTheLayoutReturnsAnUnallocatedLock() {
        assertNoLock(PROCESSORS + 5);
    }

    @Test
    void negativeOffsetReturnsAnUnallocatedLock() {
        assertNoLock(-1);
    }

    private static void assertNoLock(int offset) {
        try (AffinityLock lock = AffinityLock.acquireLockLastMinus(offset)) {
            assertFalse(lock.isAllocated());
            assertFalse(lock.isBound());
        }
    }

    private static int highestCpuInList(String list, int processors) {
        int max = -1;
        for (String part : list.split(",")) {
            String token = part.trim();
            if (token.isEmpty())
                continue;
            int dash = token.indexOf('-');
            int hi = dash < 0 ? Integer.parseInt(token) : Integer.parseInt(token.substring(dash + 1).trim());
            if (hi < processors && hi > max)
                max = hi;
        }
        return max;
    }
}
