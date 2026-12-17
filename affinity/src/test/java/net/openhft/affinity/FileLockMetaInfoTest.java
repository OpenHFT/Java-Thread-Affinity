/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.lockchecker.FileLockBasedLockChecker;
import net.openhft.affinity.lockchecker.LockChecker;
import net.openhft.affinity.testimpl.TestFileLockBasedLockChecker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static net.openhft.affinity.LockCheck.IS_LINUX;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The reader uses the first line, bounded to 512 bytes and a complete UTF-8 prefix.
 * The writer can store a longer line.
 */
class FileLockMetaInfoTest extends BaseAffinityTest {

    private static final int EMPTY_PID = Integer.MIN_VALUE;

    private final TestFileLockBasedLockChecker lockChecker = new TestFileLockBasedLockChecker();

    @BeforeEach
    void before() {
        assumeTrue(IS_LINUX);
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder(s.length() * n);
        for (int i = 0; i < n; i++)
            sb.append(s);
        return sb.toString();
    }

    private void writeLockFile(int cpu, String content) throws IOException {
        File file = lockChecker.doToFile(cpu);
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void readerBoundsAnExistingLongUtf8Line() throws IOException {
        String prefix = repeat("a", 511);
        String value = prefix + "\u20ac" + "tail";
        writeLockFile(7, value);
        assertEquals(prefix, lockChecker.getMetaInfo(7));
    }

    @Test
    void pidWithoutNewlineIsParsed() throws IOException {
        writeLockFile(3, "1234");
        assertEquals(1234, LockCheck.getProcessForCpu(3));
    }

    @Test
    void garbageWithoutNewlineGivesEmptyPid() throws IOException {
        writeLockFile(4, "abc");
        assertEquals(EMPTY_PID, LockCheck.getProcessForCpu(4));
    }

    @Test
    void firstLineLongerThanSixtyFourBytesGivesEmptyPid() throws IOException {
        writeLockFile(5, repeat("x", 70) + "\n2026.01.01 at 00:00:00 UTC");
        assertEquals(EMPTY_PID, LockCheck.getProcessForCpu(5));
    }

    @Test
    void crLfLineEndingIsStripped() throws IOException {
        writeLockFile(6, "1234\r\n2026.01.01 at 00:00:00 UTC");
        assertEquals(1234, LockCheck.getProcessForCpu(6));
    }

    @Test
    void wellFormedLockFileStillParsed() throws IOException {
        writeLockFile(7, "1234\n2026.01.01 at 00:00:00 UTC");
        assertEquals(1234, LockCheck.getProcessForCpu(7));
    }

    private static void assertRoundTrip(String metaInfo) throws IOException {
        LockChecker lc = FileLockBasedLockChecker.getInstance();
        int cpu = 0;
        assertTrue(lc.obtainLock(cpu, 0, metaInfo));
        try {
            assertEquals(metaInfo, lc.getMetaInfo(cpu));
        } finally {
            lc.releaseLock(cpu);
        }
    }

    @Test
    void firstLineEndsAtOrBeyondTheByteLimit() throws IOException {
        String limit = repeat("x", 512);
        writeLockFile(7, limit + "\nfollowing");
        assertEquals(limit, lockChecker.getMetaInfo(7));
        writeLockFile(7, limit + "y\nfollowing");
        assertEquals(limit, lockChecker.getMetaInfo(7));
    }

    @Test
    void writerRetainsTheFullLineAndReaderReturnsItsPrefix() throws IOException {
        String value = repeat("x", 600);
        assertTrue(lockChecker.obtainLock(7, 0, value));
        try {
            byte[] content = java.nio.file.Files.readAllBytes(lockChecker.doToFile(7).toPath());
            assertTrue(new String(content, StandardCharsets.UTF_8).startsWith(value + "\n"));
            assertEquals(value.substring(0, 512), lockChecker.getMetaInfo(7));
        } finally {
            lockChecker.releaseLock(7);
        }
    }

    @Test
    void shortMetaInfoRoundTrips() throws IOException {
        assertRoundTrip("12345");
        assertRoundTrip(repeat("x", 63));
    }

    @Test
    void sixtyFourByteMetaInfoRoundTrips() throws IOException {
        assertRoundTrip(repeat("x", 64));
    }

    @Test
    void longMetaInfoRoundTrips() throws IOException {
        assertRoundTrip(repeat("x", 70));
        assertRoundTrip(repeat("y", 500));
    }

    @Test
    void multiByteMetaInfoRoundTrips() throws IOException {
        assertRoundTrip(repeat("\u00e9", 32));
        assertRoundTrip(repeat("\u00e9", 33));
    }
}
