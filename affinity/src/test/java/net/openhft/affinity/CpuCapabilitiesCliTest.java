/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class CpuCapabilitiesCliTest {
    @TempDir Path root;
    private void file(String path, String text) throws Exception {
        Path p = root.resolve(path); Files.createDirectories(p.getParent()); Files.write(p, text.getBytes(StandardCharsets.UTF_8));
    }
    private String run(int expected, String... args) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (PrintStream stream = new PrintStream(output, true, "UTF-8")) {
            assertEquals(expected, CpuCapabilitiesCli.run(args, stream, stream));
        }
        return output.toString("UTF-8");
    }
    @Test void sparseOfflineAndRestrictedMaskWithMaximum() throws Exception {
        file("devices/system/cpu/online", "2,8");
        file("bus/event_source/devices/cpu_core/cpus", "2,8");
        file("bus/event_source/devices/cpu_atom/cpus", "");
        file("devices/system/cpu/cpu8/cpufreq/cpuinfo_max_freq", "4800000");
        String first = run(0, "--allowed", "8-9", "--sysfs-root", root.toString());
        assertTrue(first.contains("8\tPERFORMANCE\tOS_REPORTED"));
        assertTrue(first.contains("\t4800000\t"));
        assertFalse(first.contains("2\tPERFORMANCE")); assertFalse(first.contains("9\t"));
        assertFalse(first.contains("reservation_status"));
        String extra = run(0, "--allowed", "8-9", "--sysfs-root", root.toString(),
                "--lock-dir", root.toString(), "--show-locks");
        assertTrue(extra.contains("frequency_source\treservation_status\towner_pid"));
        assertTrue(extra.contains("\tno-record\tunknown"));
        assertEquals(first, run(0, "--allowed", "8-9", "--sysfs-root", root.toString()));
    }
    @Test void unknownDiagnosticsAndEscapedSources() throws Exception {
        file("devices/system/cpu/online", "8");
        String out = run(3, "--allowed", "8", "--sysfs-root", root.toString());
        assertTrue(out.contains("8\tUNKNOWN\tUNKNOWN"));
        assertTrue(out.contains("diagnostic\t"));
        assertEquals("tab\\tnewline\\nreturn\\rslash\\\\",
                CpuCapabilitiesCli.escape("tab\tnewline\nreturn\rslash\\"));
        assertTrue(out.contains("\tunknown\t"));
    }
    @Test void publicMainReportsIncompleteWithoutWritingFixture() throws Exception {
        file("sentinel", "unchanged");
        Path output = Files.createTempFile("aff10-output", ".txt");
        try {
            Process process = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"), CpuCapabilitiesCli.class.getName(),
                    "--allowed", "8", "--sysfs-root", root.toString()).redirectErrorStream(true)
                    .redirectOutput(output.toFile()).start();
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(3, process.exitValue());
            assertTrue(new String(Files.readAllBytes(output), StandardCharsets.UTF_8).contains("status\tincomplete"));
            assertEquals("unchanged", new String(Files.readAllBytes(root.resolve("sentinel")), StandardCharsets.UTF_8));
            try (java.util.stream.Stream<Path> entries = Files.list(root)) { assertEquals(1, entries.count()); }
        } finally { Files.deleteIfExists(output); }
    }
    @Test void argumentsAndMissingOnlineHaveDifferentStatus() throws Exception {
        assertTrue(run(2, "--allowed", "bad").contains("argument_error"));
        run(2, "--allowed", "8", "--lock-dir", root.toString());
        run(2); run(2, "--allowed", ""); run(2, "--unknown", "8");
        assertTrue(run(3, "--allowed", "8", "--sysfs-root", root.toString()).contains("status\tincomplete"));
        assertTrue(run(0, "--help").contains("Usage:"));
    }

    @Test void allowHomogeneousSucceedsOnlyWhenBothPmuSourcesAreGenuinelyAbsent(@TempDir Path homRoot) throws Exception {
        Files.createDirectories(homRoot.resolve("devices/system/cpu/cpu0/cpufreq"));
        Files.write(homRoot.resolve("devices/system/cpu/online"), "0-3\n".getBytes(StandardCharsets.UTF_8));
        Files.write(homRoot.resolve("devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq"), "5980000\n".getBytes(StandardCharsets.UTF_8));

        // Default remains strict incomplete (exit 3) when PMU files are absent
        String strictOut = run(3, "--allowed", "0-1", "--sysfs-root", homRoot.toString());
        assertTrue(strictOut.contains("status\tincomplete"));

        // Explicit --allow-homogeneous exits 0 with status=homogeneous when both PMU files do not exist
        String homOut = run(0, "--allowed", "0-1", "--sysfs-root", homRoot.toString(), "--allow-homogeneous");
        assertTrue(homOut.contains("status\thomogeneous"));

        String withLocks = run(0, "--show-locks", "--allow-homogeneous", "--lock-dir", homRoot.toString(),
                "--sysfs-root", homRoot.toString(), "--allowed", "0-1");
        assertTrue(withLocks.contains("status\thomogeneous"));
        assertTrue(withLocks.contains("\tno-record\tunknown"));
    }

    @Test void allowHomogeneousRejectsSingleMissingMalformedConflictingUncoveredAndBadFreq(@TempDir Path cases) throws Exception {
        // 1. Single-missing PMU (cpu_core present, cpu_atom absent) -> MUST be incomplete (exit 3)
        Path singleMissing = cases.resolve("single-missing");
        Files.createDirectories(singleMissing.resolve("devices/system/cpu"));
        Files.createDirectories(singleMissing.resolve("bus/event_source/devices/cpu_core"));
        Files.write(singleMissing.resolve("devices/system/cpu/online"), "0-1\n".getBytes(StandardCharsets.UTF_8));
        Files.write(singleMissing.resolve("bus/event_source/devices/cpu_core/cpus"), "0\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(run(3, "--allowed", "0-1", "--sysfs-root", singleMissing.toString(), "--allow-homogeneous")
                .contains("status\tincomplete"));

        // 2. Malformed PMU (cpu_core contains invalid range 3-1) -> MUST be incomplete (exit 3)
        Path malformed = cases.resolve("malformed");
        Files.createDirectories(malformed.resolve("devices/system/cpu"));
        Files.createDirectories(malformed.resolve("bus/event_source/devices/cpu_core"));
        Files.write(malformed.resolve("devices/system/cpu/online"), "0-3\n".getBytes(StandardCharsets.UTF_8));
        Files.write(malformed.resolve("bus/event_source/devices/cpu_core/cpus"), "3-1\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(run(3, "--allowed", "0-1", "--sysfs-root", malformed.toString(), "--allow-homogeneous")
                .contains("status\tincomplete"));

        // 3. Conflicting PMU membership (CPU 0 in both cpu_core and cpu_atom) -> MUST be incomplete (exit 3)
        Path conflicting = cases.resolve("conflicting");
        Files.createDirectories(conflicting.resolve("devices/system/cpu"));
        Files.createDirectories(conflicting.resolve("bus/event_source/devices/cpu_core"));
        Files.createDirectories(conflicting.resolve("bus/event_source/devices/cpu_atom"));
        Files.write(conflicting.resolve("devices/system/cpu/online"), "0\n".getBytes(StandardCharsets.UTF_8));
        Files.write(conflicting.resolve("bus/event_source/devices/cpu_core/cpus"), "0\n".getBytes(StandardCharsets.UTF_8));
        Files.write(conflicting.resolve("bus/event_source/devices/cpu_atom/cpus"), "0\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(run(3, "--allowed", "0", "--sysfs-root", conflicting.toString(), "--allow-homogeneous")
                .contains("status\tincomplete"));

        // 4. Uncovered CPU (both PMU files present & valid, zero diagnostics, but CPU 2 in neither list!) -> MUST be incomplete (exit 3)
        Path uncovered = cases.resolve("uncovered");
        Files.createDirectories(uncovered.resolve("devices/system/cpu"));
        Files.createDirectories(uncovered.resolve("bus/event_source/devices/cpu_core"));
        Files.createDirectories(uncovered.resolve("bus/event_source/devices/cpu_atom"));
        Files.write(uncovered.resolve("devices/system/cpu/online"), "0-2\n".getBytes(StandardCharsets.UTF_8));
        Files.write(uncovered.resolve("bus/event_source/devices/cpu_core/cpus"), "0\n".getBytes(StandardCharsets.UTF_8));
        Files.write(uncovered.resolve("bus/event_source/devices/cpu_atom/cpus"), "1\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(run(3, "--allowed", "0-2", "--sysfs-root", uncovered.toString(), "--allow-homogeneous")
                .contains("status\tincomplete"));

        // 5. Both PMU files absent, but cpufreq file is malformed ("not-a-number") -> MUST be incomplete (exit 3)
        Path badFreq = cases.resolve("bad-freq");
        Files.createDirectories(badFreq.resolve("devices/system/cpu/cpu0/cpufreq"));
        Files.write(badFreq.resolve("devices/system/cpu/online"), "0\n".getBytes(StandardCharsets.UTF_8));
        Files.write(badFreq.resolve("devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq"), "bad\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(run(3, "--allowed", "0", "--sysfs-root", badFreq.toString(), "--allow-homogeneous")
                .contains("status\tincomplete"));
    }

    @Test
    void rejectsDuplicateSysfsRootArgument() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int rc = CpuCapabilitiesCli.run(new String[]{"--allowed", "0", "--sysfs-root", "/tmp", "--sysfs-root", "/sys"},
                new PrintStream(out), new PrintStream(err));
        assertEquals(2, rc);
        assertTrue(err.toString().contains("argument_error"));
    }
}
