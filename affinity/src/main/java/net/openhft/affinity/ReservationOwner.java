/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import java.time.Instant;

/** Immutable owner of a logical CPU reservation. Times use the system wall clock. */
public final class ReservationOwner {
    private final int cpuId;
    private final long processId;
    private final int nativeThreadId;
    private final Instant acquiredAt;
    private final Instant ownerSince;

    private ReservationOwner(int cpuId, long processId, Instant acquiredAt, Instant ownerSince) {
        this.cpuId = cpuId;
        this.processId = processId;
        this.nativeThreadId = readThreadId();
        this.acquiredAt = acquiredAt;
        this.ownerSince = ownerSince;
    }

    /** Creates the initial observation used by a lock checker. */
    public static ReservationOwner acquired(int cpuId) {
        Instant now = Instant.now();
        return new ReservationOwner(cpuId, LockCheck.getPID(), now, now);
    }

    /** Observes the calling thread taking over this reservation. */
    public ReservationOwner handoff() {
        return new ReservationOwner(cpuId, processId, acquiredAt, Instant.now());
    }

    private static int readThreadId() {
        try {
            return Affinity.getThreadId();
        } catch (RuntimeException | LinkageError unavailable) {
            return -1;
        }
    }

    /** Primary logical CPU, also for a whole-core reservation. */
    public int cpuId() { return cpuId; }
    public long processId() { return processId; }
    /** Native thread ID in the owning process's PID namespace, or -1 if unavailable. */
    public int nativeThreadId() { return nativeThreadId; }
    public Instant acquiredAt() { return acquiredAt; }
    public Instant ownerSince() { return ownerSince; }
}
