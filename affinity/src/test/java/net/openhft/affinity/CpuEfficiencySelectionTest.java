/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.NoCpuLayout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies hybrid P-core / E-core CPU selection ordering and {@link LockInventory}
 * non-fallthrough for CPU 0 and out-of-range specific requests.
 */
class CpuEfficiencySelectionTest {

    @TempDir
    Path tempSysfs;

    @Test
    void uniformTopologyFallsBackToReverseOrderExcludingCpuZero() {
        CpuSelectionOrder order = CpuSelectionOrder.fromSysfs(tempSysfs, 8);
        assertArrayEquals(new int[]{7, 6, 5, 4, 3, 2, 1}, order.orderedCpus());
        assertEquals(7, order.resolveLastMinus(1));
        assertEquals(1, order.resolveLastMinus(7));
        assertEquals(-1, order.resolveLastMinus(8));
        assertEquals(-1, order.resolveLastMinus(0));
        assertEquals(-1, order.resolveLastMinus(-1));
    }

    @Test
    void intelHybridTopologyPicksLastPerformanceCoreFirstThenEfficiencyCores() throws IOException {
        writeFile(tempSysfs.resolve("cpu_core/cpus"), "0-3\n");
        writeFile(tempSysfs.resolve("cpu_atom/cpus"), "4-7\n");

        CpuSelectionOrder order = CpuSelectionOrder.fromSysfs(tempSysfs, 8);
        assertArrayEquals(new int[]{3, 2, 1, 7, 6, 5, 4}, order.orderedCpus());
        assertEquals(3, order.resolveLastMinus(1));
        assertEquals(2, order.resolveLastMinus(2));
        assertEquals(1, order.resolveLastMinus(3));
        assertEquals(7, order.resolveLastMinus(4));
        assertEquals(4, order.resolveLastMinus(7));
        assertEquals(-1, order.resolveLastMinus(8));
    }

    @Test
    void armBigLittleCapacityTopologyPicksHighCapacityCpusFirst() throws IOException {
        for (int cpu = 0; cpu < 4; cpu++)
            writeFile(tempSysfs.resolve("system/cpu/cpu" + cpu + "/cpu_capacity"), "512\n");
        for (int cpu = 4; cpu < 8; cpu++)
            writeFile(tempSysfs.resolve("system/cpu/cpu" + cpu + "/cpu_capacity"), "1024\n");

        CpuSelectionOrder order = CpuSelectionOrder.fromSysfs(tempSysfs, 8);
        assertArrayEquals(new int[]{7, 6, 5, 4, 3, 2, 1}, order.orderedCpus());
        assertEquals(7, order.resolveLastMinus(1));
        assertEquals(-1, order.resolveLastMinus(8));
    }

    @Test
    void maxFrequencyFallbackPrefersHigherFrequencyCoresFirst() throws IOException {
        for (int cpu = 0; cpu < 2; cpu++)
            writeFile(tempSysfs.resolve("system/cpu/cpu" + cpu + "/cpufreq/cpuinfo_max_freq"), "4800000\n");
        for (int cpu = 2; cpu < 6; cpu++)
            writeFile(tempSysfs.resolve("system/cpu/cpu" + cpu + "/cpufreq/cpuinfo_max_freq"), "3200000\n");

        CpuSelectionOrder order = CpuSelectionOrder.fromSysfs(tempSysfs, 6);
        assertArrayEquals(new int[]{1, 5, 4, 3, 2}, order.orderedCpus());
        assertEquals(1, order.resolveLastMinus(1));
        assertEquals(5, order.resolveLastMinus(2));
        assertEquals(-1, order.resolveLastMinus(6));
    }

    @Test
    void lockInventoryRejectsCpuZeroAndOutOfRangeWithoutFallingThrough() {
        LockInventory inventory = new LockInventory(new NoCpuLayout(4));
        try (AffinityLock zeroLock = inventory.acquireLock(false, 0, AffinityStrategies.ANY)) {
            assertFalse(zeroLock.isAllocated(), "CPU 0 must not fall through to allocate another CPU");
        }
        try (AffinityLock equalLengthLock = inventory.acquireLock(false, 4, AffinityStrategies.ANY)) {
            assertFalse(equalLengthLock.isAllocated(), "cpuId == length must not throw or allocate");
        }
        try (AffinityLock negativeLock = inventory.acquireLock(false, -2, AffinityStrategies.ANY)) {
            assertFalse(negativeLock.isAllocated(), "negative non-ANY cpuId must return noLock");
        }
        assertNull(inventory.tryAcquireLock(false, -1));
        assertNull(inventory.tryAcquireLock(false, 4));
    }

    private static void writeFile(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }
}
