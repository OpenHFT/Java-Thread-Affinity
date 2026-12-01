/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity.impl;

import net.openhft.affinity.impl.LinuxHelper.cpu_set_t;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CpuSetMembershipTest {
    private final cpu_set_t set = new cpu_set_t();

    @Test
    void settingAnInvalidCpuPreservesTheSet() {
        for (int cpu : new int[]{-1, cpu_set_t.__CPU_SETSIZE}) {
            assertThrows(IllegalArgumentException.class, () -> cpu_set_t.__CPU_SET(cpu, set));
            assertFalse(cpu_set_t.__CPU_ISSET(cpu_set_t.__NCPUBITS - 1, set));
        }
    }

    @Test
    void clearingAnInvalidCpuPreservesTheSet() {
        cpu_set_t.__CPU_SET(cpu_set_t.__NCPUBITS - 1, set);
        for (int cpu : new int[]{-1, cpu_set_t.__CPU_SETSIZE}) {
            assertThrows(IllegalArgumentException.class, () -> cpu_set_t.__CPU_CLR(cpu, set));
            assertTrue(cpu_set_t.__CPU_ISSET(cpu_set_t.__NCPUBITS - 1, set));
        }
    }

    @Test
    void invalidMembershipDoesNotReadANeighbouringBit() {
        cpu_set_t.__CPU_SET(cpu_set_t.__NCPUBITS - 1, set);
        for (int cpu : new int[]{-1, cpu_set_t.__CPU_SETSIZE})
            assertThrows(IllegalArgumentException.class, () -> cpu_set_t.__CPU_ISSET(cpu, set));
    }

    @Test
    void membershipRetainsWordBoundariesAndTheLastCpu() {
        int[] ids = {0, cpu_set_t.__NCPUBITS - 1, cpu_set_t.__NCPUBITS, cpu_set_t.__CPU_SETSIZE - 1};
        for (int id : ids)
            cpu_set_t.__CPU_SET(id, set);
        for (int id : ids) {
            assertTrue(cpu_set_t.__CPU_ISSET(id, set));
            cpu_set_t.__CPU_CLR(id, set);
            assertFalse(cpu_set_t.__CPU_ISSET(id, set));
        }
    }
}
