/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class LinuxLockReportTest {
    private static final String NS = "pid:[33]";
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:10Z");
    private static final String RECORD = "42\n2026.11.30 at 12:00:00 UTC\ntid=43\nacquiredAt=2026-11-30T12:00:00Z\n"
            + "ownerSince=2026-11-30T12:00:03Z\npidNamespace=" + NS + "\n";
    @TempDir Path temp;

    private String row(String text, String pid, Instant now) {
        return LinuxLockReport.record(text.getBytes(StandardCharsets.UTF_8), pid, NS, now);
    }

    @Test void independentDurationsAndLegacyPrecision() {
        assertEquals("\theld\t42\t43\t2026-11-30T12:00:00Z\t2026-11-30T12:00:03Z\t10000\t7000", row(RECORD, "42", NOW));
        assertTrue(row(RECORD, "42", NOW.minusSeconds(8)).endsWith("\t2000\tunknown"));
        assertTrue(row("42\n2026.11.30 at 12:00:00 UTC", "42", NOW).endsWith("\tunknown\t10000\tunknown"));
    }

    @Test void conflictingAndPartialRecords() {
        assertTrue(row(RECORD, "417", NOW).startsWith("\tunknown\t"));
        assertTrue(row(RECORD.replace(NS, "pid:[44]"), "42", NOW).startsWith("\tunknown\t"));
        assertTrue(row(RECORD + "tid=95\n", "42", NOW).startsWith("\tunknown\t"));
        assertTrue(row(RECORD.trim(), "42", NOW).startsWith("\tunknown\t"));
        assertTrue(row("42\n2026.02.31 at 12:00:00 UTC", "42", NOW).startsWith("\tunknown\t"));
    }

    @Test void missingRecordCanBeObservedWithoutUnixFileAttributes() throws Exception {
        URI zip = URI.create("jar:" + temp.resolve("locks.zip").toUri());
        try (FileSystem fs = FileSystems.newFileSystem(zip, Collections.singletonMap("create", "true"))) {
            Path root = fs.getPath("/");
            LinuxLockReport report = new LinuxLockReport(root, root);
            assertTrue(report.columns(8).startsWith("\tno-record\t"));
            Files.write(root.resolve("cpu-8.lock"), RECORD.getBytes(StandardCharsets.UTF_8));
            assertTrue(report.columns(8).startsWith("\tunknown\t"));
        }
    }

    @Test @EnabledOnOs(OS.LINUX) void observesAnExternalHolderWithoutReleasingItsLock() throws Exception {
        Path proc = Paths.get("/proc");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isReadable(proc.resolve("locks"))
                && Files.readAllLines(proc.resolve("self/status")).stream().anyMatch(line ->
                line.startsWith("NSpid:") && line.trim().split("\\s+").length == 2));
        Process holder = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Holder.class.getName(), temp.toString())
                .inheritIO().redirectInput(ProcessBuilder.Redirect.PIPE).start();
        Path ready = temp.resolve("ready");
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(ready) && holder.isAlive() && System.nanoTime() < deadline)
                Thread.sleep(10);
            assertTrue(Files.exists(ready));
            String pid = Files.readAllLines(ready).get(0);
            LinuxLockReport report = new LinuxLockReport(temp, proc);
            assertTrue(report.columns(8).startsWith("\theld\t" + pid + "\tunknown\t"));
            try (FileChannel contender = FileChannel.open(temp.resolve("cpu-8.lock"), StandardOpenOption.WRITE)) {
                assertNull(contender.tryLock());
            }
            holder.getOutputStream().close();
            assertTrue(holder.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, holder.exitValue());
            assertTrue(report.columns(8).startsWith("\tstale\t"));
            assertTrue(Files.exists(temp.resolve("cpu-8.lock")));
        } finally {
            holder.destroyForcibly();
            holder.waitFor(5, TimeUnit.SECONDS);
        }
    }

    public static class Holder {
        public static void main(String[] args) throws Exception {
            Path dir = Paths.get(args[0]);
            String pid = Files.readSymbolicLink(Paths.get("/proc/self")).toString();
            String ns = Files.readSymbolicLink(Paths.get("/proc/self/ns/pid")).toString();
            Path lockFile = dir.resolve("cpu-8.lock");
            Files.write(lockFile, RECORD.replace("42\n", pid + "\n").replace("tid=43", "tid=unknown")
                    .replace(NS, ns).getBytes(StandardCharsets.UTF_8));
            try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE);
                 FileLock lock = channel.lock()) {
                if (!lock.isValid()) throw new AssertionError();
                Files.write(dir.resolve("ready"), pid.getBytes(StandardCharsets.US_ASCII));
                System.in.read();
            }
        }
    }

    @Test @EnabledOnOs(OS.LINUX) void correlatesKernelDeviceInodeAndNamespaceWithoutModifyingFile() throws Exception {
        Path proc = Files.createDirectory(temp.resolve("proc"));
        Path self = Files.createDirectories(proc.resolve("99/ns"));
        Files.createSymbolicLink(proc.resolve("self"), proc.getFileSystem().getPath("99"));
        Files.createSymbolicLink(self.resolve("pid"), proc.getFileSystem().getPath(NS));
        Files.write(proc.resolve("99/status"), "NSpid:\t99\n".getBytes(StandardCharsets.UTF_8));
        Path file = temp.resolve("cpu-8.lock");
        LinuxLockReport report = new LinuxLockReport(temp, proc);
        assertTrue(report.columns(8).startsWith("\tno-record\t"));
        Files.write(file, RECORD.getBytes(StandardCharsets.UTF_8));
        assertTrue(report.columns(8).startsWith("\tunknown\t")); // unavailable kernel lock table
        String[] key = LinuxLockReport.fileIdentity(file).split(":");
        String kernel = "6: POSIX ADVISORY WRITE 42 0" + key[0] + ":0" + key[1] + ":" + key[2] + " 0 EOF\n";
        Files.write(proc.resolve("locks"), kernel.getBytes(StandardCharsets.US_ASCII));
        assertTrue(report.columns(8).startsWith("\theld\t42\t43\t"));
        Files.write(proc.resolve("locks"), kernel.replace("WRITE 42", "WRITE 99").getBytes(StandardCharsets.US_ASCII));
        assertTrue(report.columns(8).startsWith("\tunknown\t")); // observer's own descriptor must stay closed
        Files.write(proc.resolve("locks"), new byte[0]);
        assertTrue(report.columns(8).startsWith("\tstale\t"));
        Files.createDirectory(proc.resolve("42"));
        assertTrue(report.columns(8).startsWith("\tunknown\t"));
        assertEquals(RECORD, new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
    }
}
