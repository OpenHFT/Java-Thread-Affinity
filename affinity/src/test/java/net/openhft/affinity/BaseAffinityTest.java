/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.VanillaCpuLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;

public class BaseAffinityTest {

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    File folder;
    private String originalTmpDir;

    @BeforeEach
    void setTmpDirectory() {
        // Load the process-wide JNA library outside the per-test lock directory.
        Affinity.getAffinity();
        originalTmpDir = System.getProperty("java.io.tmpdir");
        System.setProperty("java.io.tmpdir", folder.getAbsolutePath());
    }

    @AfterEach
    void afterEachBaseAffinityTest() {
        restoreTmpDirectoryAndReleaseAllLocks();
        baseAffinity();
    }

    public void restoreTmpDirectoryAndReleaseAllLocks() {
        // Release across all supported synthetic layout CPU IDs (not just host AffinityLock.PROCESSORS)
        for (int i = 0; i < VanillaCpuLayout.MAX_CPUS_SUPPORTED; i++) {
            LockCheck.releaseLock(i);
        }
        System.setProperty("java.io.tmpdir", originalTmpDir);
    }

    public void baseAffinity() {
        BitSet affinity = Affinity.getAffinity();
        Affinity.resetToBaseAffinity();
        assertEquals(AffinityLock.BASE_AFFINITY, affinity);
    }
}
