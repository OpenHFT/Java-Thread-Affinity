/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.VanillaCpuLayout;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.BitSet;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AffinityResetToBaseAffinityTest extends BaseAffinityTest {

    @Test
    void resettingShouldRestoreBaseAffinity() throws Exception {
        if (!new File("/proc/cpuinfo").exists()) {
            System.out.println("Cannot run affinity test as this system doesn't have a /proc/cpuinfo file");
            return;
        }

        // initialise CPU layout from the running machine so acquireLock works
        AffinityLock.cpuLayout(VanillaCpuLayout.fromCpuInfo());

        assertEquals(AffinityLock.BASE_AFFINITY, Affinity.getAffinity());
        AffinityLock lock = AffinityLock.acquireLock();
        try {
            assertEquals(1, Affinity.getAffinity().cardinality());

            Affinity.resetToBaseAffinity();
            assertEquals(AffinityLock.BASE_AFFINITY, Affinity.getAffinity());
        } finally {
            lock.release();
        }
    }

    @Test
    void childCanClearInheritedMaskWhileOwnerKeepsItsCpu() throws Exception {
        BitSet base = AffinityLock.BASE_AFFINITY;
        assumeTrue(LockCheck.IS_LINUX && base.cardinality() >= 2);
        int cpu = base.nextSetBit(1);
        try (AffinityLock owner = AffinityLock.acquireLock(new int[]{cpu})) {
            assumeTrue(owner.isBound());
            BitSet pinned = Affinity.getAffinity();
            assertFalse(Affinity.clearInheritedAffinity());
            FutureTask<BitSet> result = new FutureTask<>(() -> {
                assertEquals(pinned, Affinity.getAffinity());
                assertTrue(Affinity.clearInheritedAffinity());
                assertFalse(Affinity.clearInheritedAffinity());
                return Affinity.getAffinity();
            });
            Thread child = new Thread(result);
            child.start();
            child.join();
            BitSet eligible = (BitSet) base.clone();
            eligible.clear(cpu);
            assertEquals(eligible, result.get());
            assertEquals(pinned, Affinity.getAffinity());
            assertFalse(LockCheck.isCpuFree(cpu));
        }
    }

    @Test
    void workerReleasesBothFilesAfterTakingOverAWholeCore() throws Exception {
        assumeTrue(LockCheck.IS_LINUX);
        try (AffinityLock reservation = AffinityLock.acquireCore(false)) {
            int cpu = reservation.cpuId();
            int sibling = reservation.cpuId2();
            assumeTrue(cpu >= 0 && sibling > 0 && !LockCheck.isCpuFree(sibling));
            FutureTask<Void> result = new FutureTask<>(() -> {
                reservation.bind();
                try {
                    assertFalse(Affinity.clearInheritedAffinity());
                    assertFalse(LockCheck.isCpuFree(cpu));
                    assertFalse(LockCheck.isCpuFree(sibling));
                } finally {
                    reservation.release();
                }
                return null;
            });
            Thread worker = new Thread(result);
            worker.start();
            worker.join();
            result.get();
            assertTrue(LockCheck.isCpuFree(cpu));
            assertTrue(LockCheck.isCpuFree(sibling));
        }
    }

    @Test
    void childHoldingOnlyUnboundReservationStillClearsParentInheritedMask() throws Exception {
        BitSet base = AffinityLock.BASE_AFFINITY;
        assumeTrue(LockCheck.IS_LINUX && base.cardinality() >= 3);
        int parentCpu = base.nextSetBit(1);
        assumeTrue(parentCpu > 0);

        try (AffinityLock parentLock = AffinityLock.acquireLock(new int[]{parentCpu})) {
            assumeTrue(parentLock.isBound());
            BitSet parentPinned = Affinity.getAffinity();
            assertEquals(1, parentPinned.cardinality());

            int[] childReservedCpu = {-1};
            FutureTask<BitSet> task = new FutureTask<>(() -> {
                assertEquals(parentPinned, Affinity.getAffinity());
                try (AffinityLock unboundReservation = AffinityLock.acquireLock(false)) {
                    assumeTrue(unboundReservation != null && unboundReservation.isAllocated());
                    assertFalse(unboundReservation.isBound());
                    childReservedCpu[0] = unboundReservation.cpuId();
                    assertTrue(Affinity.clearInheritedAffinity(),
                            "Unbound reservation (bind=false) must not strand child on parent's dedicated CPU");
                    return Affinity.getAffinity();
                }
            });
            Thread child = new Thread(task, "affinity-unbound-reservation-child");
            child.start();
            child.join(5_000);

            BitSet observed = task.get();
            assertFalse(observed.get(parentCpu), "Child must vacate parent's reserved CPU " + parentCpu);
            assertFalse(observed.get(childReservedCpu[0]),
                    "Child must exclude unbound reserved CPU " + childReservedCpu[0]);
        }
    }
}
