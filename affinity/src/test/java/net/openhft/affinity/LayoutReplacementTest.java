/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.NoCpuLayout;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LayoutReplacementTest extends BaseAffinityTest {
    @Test
    void accessorFailurePreservesTheInstalledLayoutAndLocks() {
        CpuLayout original = new NoCpuLayout(4);
        LockInventory inventory = new LockInventory(original);
        String before = inventory.dumpLocks();
        IllegalStateException failure = new IllegalStateException("pair lookup failed");
        CpuLayout incomplete = new NoCpuLayout(2) {
            @Override public int pair(int cpu) {
                if (cpu == 1)
                    throw failure;
                return super.pair(cpu);
            }
        };
        assertSame(failure, assertThrows(IllegalStateException.class, () -> inventory.set(incomplete)));
        assertSame(original, inventory.getCpuLayout());
        assertEquals(before, inventory.dumpLocks());
        CpuLayout replacement = new NoCpuLayout(3);
        inventory.set(replacement);
        assertSame(replacement, inventory.getCpuLayout());
        assertEquals(3, inventory.dumpLocks().split("\n").length);
    }

    @Test
    void invalidThreadIdPreservesTheInstalledLayoutAndLocks() {
        CpuLayout original = new NoCpuLayout(4);
        LockInventory inventory = new LockInventory(original);
        String before = inventory.dumpLocks();
        for (int bad : new int[]{-1, 1}) {
            CpuLayout incomplete = new NoCpuLayout(2) {
                @Override public int threadId(int cpu) {
                    return cpu == 1 ? bad : 0;
                }
            };
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> inventory.set(incomplete));
            assertEquals("cpu 1 has threadId " + bad + " but threadsPerCore is 1", failure.getMessage());
            assertSame(original, inventory.getCpuLayout());
            assertEquals(before, inventory.dumpLocks());
        }
    }
}
