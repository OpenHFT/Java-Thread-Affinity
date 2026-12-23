/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.LinuxJNAAffinity;
import net.openhft.affinity.impl.NoCpuLayout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A layout can list a CPU that the kernel refuses, for example one outside the container's cpuset. The tests use
 * CPU ids that this host does not have, which Linux refuses with the same error.
 */
class RefusedBindingTest extends BaseAffinityTest {
    private static final int ABSENT_CPU = 250; // below the 256 CPUs that lock files support

    @BeforeEach
    void linuxOnly() {
        assumeTrue(Affinity.getAffinityImpl() instanceof LinuxJNAAffinity);
        assumeTrue(AffinityLock.BASE_AFFINITY.length() < ABSENT_CPU - 2);
        BitSet absent = new BitSet();
        absent.set(ABSENT_CPU);
        assertThrows(IllegalStateException.class, () -> Affinity.setAffinity(absent));
    }

    @Test
    void refusedCpuFallsBackToAnotherCpu() {
        int usable = AffinityLock.BASE_AFFINITY.length() - 1;
        assumeTrue(usable > 0);
        LockInventory inventory = inventory(usable);

        AffinityLock lock = inventory.acquireLock(true, ABSENT_CPU, AffinityStrategies.ANY);
        try {
            assertEquals(usable, lock.cpuId());
            BitSet expected = new BitSet();
            expected.set(usable);
            assertEquals(expected, Affinity.getAffinity());
            assertTrue(LockCheck.isCpuFree(ABSENT_CPU), "the refused CPU must not stay reserved");
        } finally {
            inventory.release(true);
        }
    }

    @Test
    void refusingEveryCpuLeavesTheThreadUnbound() {
        LockInventory inventory = inventory(ABSENT_CPU);

        AffinityLock lock = inventory.acquireLock(true, AffinityLock.ANY_CPU, AffinityStrategies.ANY);

        assertFalse(lock.isAllocated());
        assertEquals(AffinityLock.BASE_AFFINITY, Affinity.getAffinity());
        assertTrue(LockCheck.isCpuFree(ABSENT_CPU));
    }

    @Test
    void refusedExplicitCpuIsNotAcquired() {
        LockInventory inventory = inventory(ABSENT_CPU);

        assertNull(inventory.tryAcquireLock(true, ABSENT_CPU));

        assertTrue(LockCheck.isCpuFree(ABSENT_CPU));
    }

    @Test
    void refusedCoreReleasesEverySibling() {
        LockInventory inventory = inventory(ABSENT_CPU - 1, ABSENT_CPU - 2);

        AffinityLock lock = inventory.acquireCore(true, AffinityLock.ANY_CPU, AffinityStrategies.ANY);

        assertFalse(lock.isAllocated());
        assertEquals(AffinityLock.BASE_AFFINITY, Affinity.getAffinity());
        for (int cpu = ABSENT_CPU - 2; cpu < ABSENT_CPU; cpu++)
            assertTrue(LockCheck.isCpuFree(cpu), "cpu " + cpu);
    }

    /** Two threads for each core. Only the given CPUs can be chosen without asking for them by id. */
    private static LockInventory inventory(int... reservable) {
        BitSet chosen = new BitSet();
        for (int cpu : reservable)
            chosen.set(cpu);
        CpuLayout layout = new NoCpuLayout(ABSENT_CPU + 1) {
            @Override
            public int threadsPerCore() {
                return 2;
            }

            @Override
            public int coreId(int cpuId) {
                return cpuId / 2;
            }

            @Override
            public int threadId(int cpuId) {
                return cpuId % 2;
            }

            @Override
            public int pair(int cpuId) {
                return cpuId ^ 1;
            }
        };
        LockInventory inventory = new LockInventory(new NoCpuLayout(0)) {
            @Override
            protected AffinityLock newLock(int cpuId, int cpuId2, boolean base, boolean unused) {
                return new AffinityLock(cpuId, cpuId2, base, cpuId >= 0 && chosen.get(cpuId), this);
            }
        };
        inventory.set(layout);
        return inventory;
    }
}
