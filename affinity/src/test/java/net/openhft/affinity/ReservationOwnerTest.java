/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.VanillaCpuLayout;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.util.concurrent.FutureTask;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.LINUX)
class ReservationOwnerTest extends BaseAffinityTest {
    @BeforeAll
    static void loadBackend() { Affinity.getAffinityImpl(); }

    private LockInventory inventory() throws IOException {
        return new LockInventory(VanillaCpuLayout.fromCpuInfo("i3.cpuinfo")) {
            @Override protected AffinityLock newLock(int cpu, int sibling, boolean base, boolean reservable) {
                return new AffinityLock(cpu, sibling, false, cpu >= 0, this);
            }
        };
    }

    @Test void wholeCoreHasOneSnapshotAndReleaseClearsIt() throws Exception {
        LockInventory inventory = inventory();
        AffinityLock lock = inventory.acquireCore(false, AffinityLock.ANY_CPU, AffinityStrategies.ANY);
        try {
            ReservationOwner owner = lock.reservationOwner().get();
            assertSame(owner, inventory.currentThreadReservation().get());
            assertTrue(lock.cpuId2() > 0);
            assertSame(owner, LockCheck.owner(lock.cpuId2()));
            assertEquals(owner.acquiredAt(), owner.ownerSince());
            FutureTask<Boolean> child = new FutureTask<>(() -> inventory.currentThreadReservation().isPresent());
            new Thread(child).start();
            assertFalse(child.get());
        } finally {
            inventory.release(false);
        }
        assertFalse(lock.reservationOwner().isPresent());
        assertFalse(inventory.currentThreadReservation().isPresent());
    }

    @Test void multipleReservationsAreAmbiguous() throws Exception {
        LockInventory inventory = inventory();
        try {
            AffinityLock first = inventory.tryAcquireLock(false, 1);
            AffinityLock second = inventory.tryAcquireLock(false, 2);
            assertNotSame(first.reservationOwner().get(), second.reservationOwner().get());
            assertFalse(inventory.currentThreadReservation().isPresent());
        } finally {
            inventory.release(false);
        }
    }
}
