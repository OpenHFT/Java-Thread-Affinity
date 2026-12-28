/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.testimpl.TestFileLockBasedLockChecker;
import net.openhft.chronicle.testframework.process.JavaProcessBuilder;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.StandardOpenOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static java.lang.String.format;
import static net.openhft.affinity.LockCheck.IS_LINUX;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

class MultiProcessAffinityTest extends BaseAffinityTest {

    private static final Logger LOGGER = LoggerFactory.getLogger(MultiProcessAffinityTest.class);

    @BeforeEach
    void setUp() {
        assumeTrue(IS_LINUX);
    }

    @Test
    void shouldNotAcquireLockOnCoresLockedByOtherProcesses() throws InterruptedException {
        // run the separate affinity locker
        final Process affinityLockerProcess = JavaProcessBuilder.create(AffinityLockerProcess.class)
                .withJvmArguments("-Djava.io.tmpdir=" + folder.getAbsolutePath())
                .withProgramArguments("last").start();
        try {
            int lastCpuId = AffinityLock.resolveLastMinusCpu(1);

            // wait for the CPU to be locked
            long endTime = System.currentTimeMillis() + 5_000;
            while (LockCheck.isCpuFree(lastCpuId)) {
                //noinspection BusyWait
                Thread.sleep(100);
                if (System.currentTimeMillis() > endTime) {
                    LOGGER.info("Timed out waiting for the lock to be acquired: isAlive={}, exitCode={}",
                            affinityLockerProcess.isAlive(), affinityLockerProcess.isAlive() ? "N/A" : affinityLockerProcess.exitValue());
                    JavaProcessBuilder.printProcessOutput("AffinityLockerProcess", affinityLockerProcess);
                    fail("Timed out waiting for the sub-process to acquire the lock");
                }
            }

            try (AffinityLock lock = AffinityLock.acquireLock("last")) {
                assertNotEquals(lastCpuId, lock.cpuId());
            }
        } finally {
            affinityLockerProcess.destroy();
            waitForProcessToEnd(5, "Affinity locker process", affinityLockerProcess, false);
        }
    }

    @Test
    void lockFileFollowsTheNativeThreadThatBindsAReservation() throws Exception {
        int cpu = AffinityLock.BASE_AFFINITY.nextSetBit(1);
        assumeTrue(cpu > 0 && cpu < Long.SIZE - 1);
        Path dir = folder.toPath();
        Process peer = JavaProcessBuilder.create(OwnerHandoff.class)
                .withJvmArguments("-Djava.io.tmpdir=" + folder,
                        "-Daffinity.reserved=" + BigInteger.ONE.shiftLeft(cpu).toString(16))
                .withProgramArguments(dir.toString(), Integer.toString(cpu)).start();
        try {
            List<String> reservation = checkOwner(dir, cpu, "reserved");
            assertEquals(reservation.get(3).substring("acquiredAt=".length()),
                    reservation.get(4).substring("ownerSince=".length()));
            Files.createFile(dir.resolve("bind"));
            List<String> bound = checkOwner(dir, cpu, "bound");
            assertNotEquals(reservation.get(2), bound.get(2));
            assertEquals(reservation.get(1), bound.get(1));
            assertEquals(reservation.get(3), bound.get(3));
            assertTrue(java.time.Instant.parse(bound.get(4).substring("ownerSince=".length()))
                    .isAfter(java.time.Instant.parse(reservation.get(4).substring("ownerSince=".length()))));
            try (AffinityLock contender = AffinityLock.acquireLock(new int[]{cpu})) {
                assertFalse(contender.isBound());
            }
            Files.createFile(dir.resolve("release"));
            waitForProcessToEnd(10, "owner handoff", peer);
            try (AffinityLock contender = AffinityLock.acquireLock(new int[]{cpu})) {
                assertEquals(cpu, contender.cpuId());
                assertTrue(contender.isBound());
            }
        } finally {
            peer.destroyForcibly();
            peer.waitFor(10, TimeUnit.SECONDS);
        }
    }

    private static List<String> checkOwner(Path dir, int cpu, String phase) throws Exception {
        awaitFile(dir.resolve(phase));
        List<String> owner = Files.readAllLines(dir.resolve("cpu-" + cpu + ".lock"));
        List<String> expected = Files.readAllLines(dir.resolve(phase + ".owner"));
        assertEquals(expected.get(0), owner.get(0));
        assertFalse(owner.get(1).isEmpty());
        assertEquals("tid=" + expected.get(1), owner.get(2));
        assertEquals(Integer.parseInt(owner.get(0)), LockCheck.getProcessForCpu(cpu));
        assertTrue(new File("/proc/" + expected.get(0) + "/task/" + expected.get(1)).isDirectory());
        assertEquals("acquiredAt=" + expected.get(2), owner.get(3));
        assertEquals("ownerSince=" + expected.get(3), owner.get(4));
        return owner;
    }

    private static void awaitFile(Path path) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!Files.exists(path)) {
            if (System.nanoTime() >= deadline)
                throw new IOException("Timed out waiting for " + path);
            Thread.sleep(10);
        }
    }

    static class OwnerHandoff {
        public static void main(String[] args) throws Exception {
            Path dir = new File(args[0]).toPath();
            try (AffinityLock lock = AffinityLock.acquireLock(false)) {
                assertEquals(Integer.parseInt(args[1]), lock.cpuId());
                publishOwner(dir, "reserved", lock);
                awaitFile(dir.resolve("bind"));
                FutureTask<Void> transfer = new FutureTask<>(() -> {
                    Thread.currentThread().interrupt();
                    lock.bind();
                    assertTrue(Thread.interrupted());
                    try {
                        publishOwner(dir, "bound", lock);
                        awaitFile(dir.resolve("release"));
                    } finally {
                        lock.release();
                    }
                    return null;
                });
                new Thread(transfer, "bound-worker").start();
                transfer.get(15, TimeUnit.SECONDS);
            }
        }

        private static void publishOwner(Path dir, String phase, AffinityLock lock) throws IOException {
            ReservationOwner owner = lock.reservationOwner().get();
            assertSame(owner, AffinityLock.currentThreadReservation().get());
            assertEquals(lock.cpuId(), owner.cpuId());
            assertEquals(LockCheck.getPID(), owner.processId());
            assertEquals(Affinity.getThreadId(), owner.nativeThreadId());
            Files.write(dir.resolve(phase + ".owner"), java.util.Arrays.asList(
                    Long.toString(owner.processId()), Integer.toString(owner.nativeThreadId()),
                    owner.acquiredAt().toString(), owner.ownerSince().toString()));
            Files.createFile(dir.resolve(phase));
        }
    }

    @Test
    void shouldAllocateCoresCorrectlyUnderContention() throws InterruptedException {
        final int numberOfLockers = Math.max(2, Math.min(12, Runtime.getRuntime().availableProcessors())) / 2;
        List<DrainedProcess> lockers = new ArrayList<>();
        LOGGER.info("Running test with {} locker processes", numberOfLockers);
        for (int i = 0; i < numberOfLockers; i++) {
            lockers.add(DrainedProcess.start(JavaProcessBuilder.create(RepeatedAffinityLocker.class)
                    .withJvmArguments("-Djava.io.tmpdir=" + folder.getAbsolutePath())
                    .withProgramArguments("last", "30", "2").start()));
        }
        for (int i = 0; i < numberOfLockers; i++) {
            waitForProcessToEnd(20, "Locking process", lockers.get(i));
        }
    }

    @Test
    void shouldAllocateCoresCorrectlyUnderContentionWithFailures() throws InterruptedException {
        final int numberOfLockers = Math.max(2, Math.min(12, Runtime.getRuntime().availableProcessors())) / 2;
        List<DrainedProcess> lockers = new ArrayList<>();
        LOGGER.info("Running test with {} locker processes", numberOfLockers);
        DrainedProcess lockFileDropper = DrainedProcess.start(JavaProcessBuilder.create(LockFileDropper.class).start());
        for (int i = 0; i < numberOfLockers; i++) {
            lockers.add(DrainedProcess.start(JavaProcessBuilder.create(RepeatedAffinityLocker.class)
                    .withJvmArguments("-Djava.io.tmpdir=" + folder.getAbsolutePath())
                    .withProgramArguments("last", "30", "2").start()));
        }
        for (int i = 0; i < numberOfLockers; i++) {
            waitForProcessToEnd(20, "Locking process", lockers.get(i));
        }
        lockFileDropper.process.destroy();
        waitForProcessToEnd(5, "Lock file droppper", lockFileDropper);
    }

    @Test
    void shouldBeAbleToAcquireLockLeftByOtherProcess() throws InterruptedException {
        final DrainedProcess process = DrainedProcess.start(JavaProcessBuilder.create(AffinityLockerThatDoesNotReleaseProcess.class)
                .withJvmArguments("-Djava.io.tmpdir=" + folder.getAbsolutePath())
                .withProgramArguments("last").start());
        waitForProcessToEnd(5, "Locking process", process);
        // We should be able to acquire the lock despite the other process not explicitly releasing it
        try (final AffinityLock acquired = AffinityLock.acquireLock("last")) {
            assertEquals(AffinityLock.resolveLastMinusCpu(1), acquired.cpuId());
        }
    }

    private void waitForProcessToEnd(int timeToWaitSeconds, String processDescription, Process process) throws InterruptedException {
        waitForProcessToEnd(timeToWaitSeconds, processDescription, DrainedProcess.start(process), true);
    }

    private void waitForProcessToEnd(int timeToWaitSeconds, String processDescription, Process process, boolean checkExitCode) throws InterruptedException {
        waitForProcessToEnd(timeToWaitSeconds, processDescription, DrainedProcess.start(process), checkExitCode);
    }

    private void waitForProcessToEnd(int timeToWaitSeconds, String processDescription, DrainedProcess drained) throws InterruptedException {
        waitForProcessToEnd(timeToWaitSeconds, processDescription, drained, true);
    }

    private void waitForProcessToEnd(int timeToWaitSeconds, String processDescription, DrainedProcess drained, boolean checkExitCode) throws InterruptedException {
        if (!drained.process.waitFor(timeToWaitSeconds, TimeUnit.SECONDS)) {
            drained.logOutput(processDescription);
            fail(processDescription + " didn't end in time");
        }
        if (checkExitCode && drained.process.exitValue() != 0) {
            drained.logOutput(processDescription);
            fail(processDescription + " failed, see output above (exit value " + drained.process.exitValue() + ")");
        }
    }

    private static final class DrainedProcess {
        final Process process;
        final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        final Thread outThread;
        final Thread errThread;

        private DrainedProcess(Process process) {
            this.process = process;
            this.outThread = startDrain(process.getInputStream(), stdout, "mp-affinity-stdout");
            this.errThread = startDrain(process.getErrorStream(), stderr, "mp-affinity-stderr");
        }

        static DrainedProcess start(Process process) {
            return new DrainedProcess(process);
        }

        private static Thread startDrain(InputStream in, ByteArrayOutputStream out, String name) {
            Thread t = new Thread(() -> {
                byte[] buf = new byte[4096];
                try {
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        synchronized (out) {
                            out.write(buf, 0, n);
                        }
                    }
                } catch (IOException ignored) {
                }
            }, name);
            t.setDaemon(true);
            t.start();
            return t;
        }

        void logOutput(String processName) throws InterruptedException {
            outThread.join(1_000);
            errThread.join(1_000);
            String outStr;
            String errStr;
            synchronized (stdout) {
                outStr = new String(stdout.toByteArray(), StandardCharsets.UTF_8);
            }
            synchronized (stderr) {
                errStr = new String(stderr.toByteArray(), StandardCharsets.UTF_8);
            }
            LOGGER.info("\n Output for {}\n stdout:\n{} stderr:\n{}", processName, outStr, errStr);
        }
    }

    /**
     * Repeatedly acquires and releases a lock on the specified core
     */
    static class RepeatedAffinityLocker implements Callable<Void> {

        private static final Logger LOGGER = LoggerFactory.getLogger(RepeatedAffinityLocker.class);
        private static final long PID = LockCheck.getPID();
        private final int iterations;
        private final String cpuIdToLock;

        RepeatedAffinityLocker(String cpuIdToLock, int iterations) {
            this.iterations = iterations;
            this.cpuIdToLock = cpuIdToLock;
        }

        public static void main(String[] args) throws InterruptedException, ExecutionException {
            String cpuIdToLock = args[0];
            int iterations = Integer.parseInt(args[1]);
            int threads = Integer.parseInt(args[2]);

            LOGGER.info("Acquiring lock with {} threads, {} iterations", threads, iterations);
            ExecutorService executorService = Executors.newFixedThreadPool(threads);
            final List<Future<Void>> futures = executorService.invokeAll(IntStream.range(0, threads)
                    .mapToObj(tid -> new RepeatedAffinityLocker(cpuIdToLock, iterations))
                    .collect(Collectors.toList()));
            for (Future<Void> future : futures) {
                future.get();
            }
            executorService.shutdown();
            if (!executorService.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Executor service didn't shut down");
            }
        }

        @Override
        public Void call() throws Exception {
            for (int i = 0; i < iterations; i++) {
                LOGGER.info("******* Starting iteration {} at {}", i, LocalDateTime.now());
                try (final AffinityLock affinityLock = AffinityLock.acquireLock(cpuIdToLock)) {
                    if (affinityLock.isAllocated()) {
                        assertLockFileContainsMyPid(affinityLock);
                        Thread.sleep(ThreadLocalRandom.current().nextInt(50));
                        assertLockFileContainsMyPid(affinityLock);
                    } else {
                        LOGGER.info("Couldn't get a lock");
                    }
                }
            }
            return null;
        }

        private void assertLockFileContainsMyPid(AffinityLock affinityLock) throws IOException {
            int lockPID = LockCheck.getProcessForCpu(affinityLock.cpuId());
            if (lockPID != PID) {
                throw new IllegalStateException(format("PID in lock file is not mine (lockPID=%d, myPID=%d)", lockPID, PID));
            }
        }
    }

    /**
     * Acquires a lock on the specified CPU, holds it until interrupted
     */
    static class AffinityLockerProcess {

        private static final Logger LOGGER = LoggerFactory.getLogger(AffinityLockerProcess.class);

        public static void main(String[] args) {
            String cpuIdToLock = args[0];

            try (final AffinityLock affinityLock = AffinityLock.acquireLock(cpuIdToLock)) {
                LOGGER.info("Got affinity lock {} at {}, CPU={}", affinityLock, LocalDateTime.now(), affinityLock.cpuId());
                Thread.sleep(Integer.MAX_VALUE);
                LOGGER.error("Woke from sleep? this should never happen");
            } catch (InterruptedException e) {
                // expected, just end
                LOGGER.info("Interrupted at {} lock is released", LocalDateTime.now());
            }
        }
    }

    /**
     * Acquires a lock then ends
     */
    static class AffinityLockerThatDoesNotReleaseProcess {
        private static final Logger LOGGER = LoggerFactory.getLogger(AffinityLockerThatDoesNotReleaseProcess.class);

        public static void main(String[] args) {
            String cpuIdToLock = args[0];

            final AffinityLock affinityLock = AffinityLock.acquireLock(cpuIdToLock);
            LOGGER.info("Got affinity lock {} at {}, CPU={}", affinityLock, LocalDateTime.now(), affinityLock.cpuId());
        }
    }

    /**
     * Simulate failing processes by repeatedly dropping lock files
     * with PIDs of non-existent processes
     */
    static class LockFileDropper {

        public static void main(String[] args) throws InterruptedException, IOException {
            while (Thread.currentThread().isInterrupted()) {
                for (int cpu = 0; cpu < AffinityLock.PROCESSORS; cpu++) {
                    try {
                        File lockFile = toFile(cpu);
                        try (final FileChannel fc = FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                            final long maxValue = Long.MAX_VALUE; // a PID that never exists
                            ByteBuffer buffer = ByteBuffer.wrap((maxValue + "\n").getBytes(StandardCharsets.UTF_8));
                            while (buffer.hasRemaining()) {
                                //noinspection ResultOfMethodCallIgnored
                                fc.write(buffer);
                            }
                        }
                    } catch (FileAlreadyExistsException e) {
                        LOGGER.info("Failed, trying again");
                    }
                    //noinspection BusyWait
                    Thread.sleep(ThreadLocalRandom.current().nextInt(50));
                }
            }
        }

        @NotNull
        static File toFile(int id) {
            return new TestFileLockBasedLockChecker().doToFile(id);
        }
    }
}
