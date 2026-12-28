/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.Utilities;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.BitSet;

/**
 * Resolves relative CPU selection order ({@code acquireLockLastMinus} / {@code "last-N"})
 * keeping CPU {@code 0} reserved and preferring higher-performance (P-core) CPUs before
 * efficiency (E-core) CPUs on hybrid topologies. On uniform topologies this reduces to
 * reverse CPU order {@code PROCESSORS - 1 .. 1}.
 */
final class CpuSelectionOrder {

    private static final Path DEFAULT_SYSFS_DEVICES = Paths.get("/sys/devices");

    private final int processors;
    private final int[] orderedCpus;

    private CpuSelectionOrder(int processors, int[] orderedCpus) {
        this.processors = processors;
        this.orderedCpus = orderedCpus;
    }

    static CpuSelectionOrder detect(int processors) {
        if (Utilities.ISLINUX)
            return fromSysfs(DEFAULT_SYSFS_DEVICES, processors);
        return uniform(processors);
    }

    static CpuSelectionOrder uniform(int processors) {
        int[] tiers = new int[Math.max(0, processors)];
        return fromTiers(processors, tiers);
    }

    static CpuSelectionOrder fromSysfs(Path sysfsDevicesRoot, int processors) {
        if (processors <= 1)
            return new CpuSelectionOrder(Math.max(0, processors), new int[0]);

        // 1. Intel hybrid x86 topology (/sys/devices/cpu_core/cpus & /sys/devices/cpu_atom/cpus)
        BitSet coreCpus = readCpuList(sysfsDevicesRoot.resolve("cpu_core").resolve("cpus"));
        BitSet atomCpus = readCpuList(sysfsDevicesRoot.resolve("cpu_atom").resolve("cpus"));
        if (coreCpus != null && atomCpus != null) {
            int[] tiers = new int[processors];
            boolean hasCore = false;
            boolean hasAtom = false;
            for (int cpu = 0; cpu < processors; cpu++) {
                if (coreCpus.get(cpu)) {
                    tiers[cpu] = 2;
                    hasCore = true;
                } else if (atomCpus.get(cpu)) {
                    tiers[cpu] = 1;
                    hasAtom = true;
                }
            }
            if (hasCore && hasAtom)
                return fromTiers(processors, tiers);
        }

        // 2. ARM / Linux per-CPU capacity (/sys/devices/system/cpu/cpuN/cpu_capacity)
        int[] capacities = readPerCpuIntMetric(sysfsDevicesRoot, processors, "cpu_capacity");
        if (capacities != null && hasDistinctValues(capacities))
            return fromTiers(processors, capacities);

        // 3. Fallback Linux per-CPU max frequency (/sys/devices/system/cpu/cpuN/cpufreq/cpuinfo_max_freq)
        int[] maxFreqs = readPerCpuIntMetric(sysfsDevicesRoot, processors, "cpufreq/cpuinfo_max_freq");
        if (maxFreqs != null && hasDistinctValues(maxFreqs))
            return fromTiers(processors, maxFreqs);

        return uniform(processors);
    }

    static CpuSelectionOrder fromTiers(int processors, int[] tiers) {
        if (processors <= 1)
            return new CpuSelectionOrder(Math.max(0, processors), new int[0]);
        if (tiers.length < processors)
            throw new IllegalArgumentException("tiers length " + tiers.length + " < processors " + processors);

        Integer[] selectable = new Integer[processors - 1];
        for (int cpu = 1; cpu < processors; cpu++)
            selectable[cpu - 1] = cpu;

        Arrays.sort(selectable, (a, b) -> {
            int cmp = Integer.compare(tiers[b], tiers[a]);
            return cmp != 0 ? cmp : Integer.compare(b, a);
        });

        int[] ordered = new int[selectable.length];
        for (int i = 0; i < selectable.length; i++)
            ordered[i] = selectable[i];
        return new CpuSelectionOrder(processors, ordered);
    }

    /**
     * Resolve a 1-based offset from the end ({@code 1 .. processors - 1}).
     *
     * @param n one-based offset (1 picks the last performance/power CPU)
     * @return the selected CPU ID in {@code 1 .. processors - 1}, or {@code -1} if out of range
     */
    int resolveLastMinus(int n) {
        if (n < 1 || n > orderedCpus.length)
            return -1;
        return orderedCpus[n - 1];
    }

    int processors() {
        return processors;
    }

    int[] orderedCpus() {
        return orderedCpus.clone();
    }

    static BitSet parseCpuList(String text) {
        BitSet bits = new BitSet();
        String trimmed = text.trim();
        if (trimmed.isEmpty())
            return bits;
        for (String part : trimmed.split(",")) {
            String token = part.trim();
            if (token.isEmpty())
                continue;
            int dash = token.indexOf('-');
            if (dash < 0) {
                int cpu = Integer.parseInt(token);
                if (cpu >= 0)
                    bits.set(cpu);
            } else {
                int start = Integer.parseInt(token.substring(0, dash).trim());
                int end = Integer.parseInt(token.substring(dash + 1).trim());
                if (start >= 0 && end >= start)
                    bits.set(start, end + 1);
            }
        }
        return bits;
    }

    private static BitSet readCpuList(Path path) {
        if (!Files.isRegularFile(path))
            return null;
        try {
            String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            BitSet bits = parseCpuList(content);
            return bits.isEmpty() ? null : bits;
        } catch (IOException | NumberFormatException e) {
            return null;
        }
    }

    private static int[] readPerCpuIntMetric(Path sysfsDevicesRoot, int processors, String relativeMetricPath) {
        Path cpuRoot = sysfsDevicesRoot.resolve("system").resolve("cpu");
        int[] values = new int[processors];
        for (int cpu = 0; cpu < processors; cpu++) {
            Path metric = cpuRoot.resolve("cpu" + cpu).resolve(relativeMetricPath);
            if (!Files.isRegularFile(metric))
                return null;
            try {
                String content = new String(Files.readAllBytes(metric), StandardCharsets.UTF_8).trim();
                values[cpu] = Integer.parseInt(content);
            } catch (IOException | NumberFormatException e) {
                return null;
            }
        }
        return values;
    }

    private static boolean hasDistinctValues(int[] values) {
        if (values.length <= 1)
            return false;
        int first = values[0];
        for (int i = 1; i < values.length; i++) {
            if (values[i] != first)
                return true;
        }
        return false;
    }
}
