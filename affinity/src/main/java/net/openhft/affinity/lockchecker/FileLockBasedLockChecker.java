/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity.lockchecker;

import net.openhft.affinity.ReservationOwner;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.NoSuchFileException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Date;

import static java.nio.file.StandardOpenOption.*;
import static net.openhft.affinity.impl.VanillaCpuLayout.MAX_CPUS_SUPPORTED;

public class FileLockBasedLockChecker implements LockChecker {

    private static final int MAX_META_BYTES = 512;
    private static final int MAX_LOCK_RETRIES = 5;
    private static final ThreadLocal<SimpleDateFormat> dfTL = ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy.MM" + ".dd 'at' HH:mm:ss z"));
    private static final Logger LOGGER = LoggerFactory.getLogger(FileLockBasedLockChecker.class);
    private static final FileLockBasedLockChecker instance = new FileLockBasedLockChecker();
    private final OwnerRecord[] locks = new OwnerRecord[MAX_CPUS_SUPPORTED];

    protected FileLockBasedLockChecker() {
        //nothing
    }

    public static LockChecker getInstance() {
        return instance;
    }

    @Override
    public synchronized boolean isLockFree(int id) {
        // check if this process already has the lock
        if (locks[id] != null) {
            return false;
        }

        // check if another process has the lock
        File lockFile = toFile(id);
        try (final FileChannel channel = FileChannel.open(lockFile.toPath(), READ)) {
            // if we can acquire a shared lock, nobody has an exclusive lock
            try (final FileLock fileLock = channel.tryLock(0, Long.MAX_VALUE, true)) {
                if (fileLock != null && fileLock.isValid()) {
                    if (!lockFile.delete()) { // try and clean up the orphaned lock file
                        LOGGER.debug("Couldn't delete orphaned lock file {}", lockFile);
                    }
                    return true;
                } else {
                    // another process has an exclusive lock
                    return false;
                }
            } catch (OverlappingFileLockException e) {
                // someone else (in the same JVM) has an exclusive lock
                /*
                 * This shouldn't happen under normal circumstances, we have the singleton
                 * {@link #locks} array to prevent overlapping locks from the same JVM, but
                 * it can occur when there are multiple classloaders in the JVM
                 */
                return false;
            }
        } catch (NoSuchFileException e) {
            // no lock file exists, nobody has the lock
            return true;
        } catch (IOException e) {
            LOGGER.warn("An unexpected error occurred checking if the lock was free, assuming it's not", e);
            return false;
        }
    }

    @Override
    public synchronized boolean obtainLock(int id, int id2, String metaInfo) throws IOException {
        int attempt = 0;
        while (attempt < MAX_LOCK_RETRIES) {
            OwnerRecord first = null;
            boolean acquired = false;
            try {
                first = tryAcquireLockOnFile(id, metaInfo, null);
                if (first == null)
                    return false;
                if (id2 > 0) {
                    OwnerRecord second = tryAcquireLockOnFile(id2, metaInfo, first.owner);
                    if (second == null)
                        return false;
                    locks[id2] = second;
                }
                locks[id] = first;
                acquired = true;
                return true;
            } catch (ConcurrentLockFileDeletionException e) {
                attempt++;
            } finally {
                // Ownership transfers only when the complete pair was acquired.
                if (!acquired && first != null)
                    closeQuietly(first.lock, first.channel);
            }
        }
        LOGGER.warn("Exceeded maximum retries for locking CPU {}, {}, failing acquire", id, id2);
        return false;
    }

    /**
     * Attempts to acquire an exclusive lock on the core lock file.
     * <p>
     * It will fail if another process already has an exclusive lock on the file.
     *
     * @param id       The CPU ID to acquire
     * @param metaInfo The meta-info to write to the file upon successful acquisition
     * @return The {@link LockReference} if the lock was successfully acquired, null otherwise
     * @throws IOException                         If an IOException occurs creating or writing to the file
     * @throws ConcurrentLockFileDeletionException If another process deleted the file between us opening it and locking it
     */
    private OwnerRecord tryAcquireLockOnFile(int id, String metaInfo, ReservationOwner owner) throws IOException, ConcurrentLockFileDeletionException {
        File lockFile = toFile(id);
        RandomAccessFile file = new RandomAccessFile(lockFile, "rws");
        boolean acquired = false;
        try {
            FileLock lock = file.getChannel().tryLock();
            if (lock == null)
                return null;
            if (!lockFile.exists())
                throw new ConcurrentLockFileDeletionException();
            OwnerRecord record = new OwnerRecord(file, lock);
            record.writeOwner(metaInfo, owner == null ? ReservationOwner.acquired(id) : owner);
            acquired = true;
            return record;
        } catch (OverlappingFileLockException e) {
            return null;
        } finally {
            if (!acquired)
                closeQuietly(file);
        }
    }

    @Override
    public synchronized void updateOwner(int id, int id2, String metaInfo) throws IOException {
        if (locks[id] == null)
            return;
        ReservationOwner owner = locks[id].owner.handoff();
        locks[id].writeOwner(metaInfo, owner);
        if (id2 > 0 && locks[id2] != null)
            locks[id2].writeOwner(metaInfo, owner);
    }

    @Override
    public synchronized ReservationOwner owner(int id) {
        return locks[id] == null ? null : locks[id].owner;
    }

    private static final class OwnerRecord extends LockReference {
        private final RandomAccessFile file;
        private ReservationOwner owner;

        OwnerRecord(RandomAccessFile file, FileLock lock) {
            super(file.getChannel(), lock);
            this.file = file;
        }

        void writeOwner(String metaInfo, ReservationOwner next) throws IOException {
            this.owner = next;
            String tid = next.nativeThreadId() > 0 ? Long.toString(next.nativeThreadId()) : "unknown";
            byte[] content = (metaInfo + "\n" + dfTL.get().format(Date.from(next.acquiredAt())) +
                    "\ntid=" + tid + "\nacquiredAt=" + next.acquiredAt() + "\nownerSince=" + next.ownerSince() +
                    "\npidNamespace=" + PidNamespace.VALUE + "\n").getBytes(StandardCharsets.UTF_8);
            // Use the same descriptor. Interruptible channel I/O here could close the held lock.
            file.seek(0);
            file.write(content);
            file.setLength(content.length);
        }
    }

    private static final class PidNamespace {
        static final String VALUE = read();
        static String read() {
            try {
                return Files.readSymbolicLink(Paths.get("/proc/self/ns/pid")).toString();
            } catch (IOException | RuntimeException unavailable) {
                return "unknown";
            }
        }
    }

    private static int prefixLength(byte[] encoded, int available) {
        if (available <= MAX_META_BYTES)
            return available;
        int end = MAX_META_BYTES;
        while (end > 0 && (encoded[end] & 0xc0) == 0x80)
            end--;
        return end;
    }

    @Override
    public synchronized boolean releaseLock(int id) {
        if (locks[id] != null) {
            final File lockFile = toFile(id);
            if (!lockFile.delete()) {
                LOGGER.warn("Couldn't delete lock file on release: {}", lockFile);
            }
            closeQuietly(locks[id].lock, locks[id].channel);
            locks[id] = null;
            return true;
        }
        return false;
    }

    private void closeQuietly(AutoCloseable... closeables) {
        for (AutoCloseable closeable : closeables) {
            try {
                if (closeable != null) {
                    closeable.close();
                }
            } catch (Exception e) {
                LOGGER.warn("Error closing {}", closeable.getClass().getName(), e);
            }
        }
    }

    @Override
    public synchronized String getMetaInfo(int id) throws IOException {
        final File file = toFile(id);

        OwnerRecord lr = locks[id];
        if (lr != null) {
            // Use the same non-interruptible descriptor when the lock is held.
            lr.file.seek(0);
            return readMetaInfo(file, lr.file::read);
        } else {
            try (FileChannel fc = FileChannel.open(file.toPath(), READ)) {
                return readMetaInfo(file, (buf, off, len) -> fc.read(ByteBuffer.wrap(buf, off, len), off));
            } catch (NoSuchFileException e) {
                return null;
            }
        }
    }

    private interface ByteReader {
        int read(byte[] buf, int pos, int len) throws IOException;
    }

    /**
     * Reads the first line of the lock file, which holds the meta info written by {@link OwnerRecord#writeOwner}.
     * Metadata is limited to 512 UTF-8 bytes. A file without a newline (e.g. truncated, or written by another tool) yields
     * its bounded prefix, and a trailing carriage return (a {@code %n} written on Windows) is removed.
     *
     * @return the meta info, or {@code null} if the lock file is empty
     */
    private static String readMetaInfo(File lockFile, ByteReader reader) throws IOException {
        byte[] bytes = new byte[MAX_META_BYTES + 1];
        int pos = 0;
        int lineEnd = -1;
        while (pos < bytes.length) {
            int len = reader.read(bytes, pos, bytes.length - pos);
            if (len < 1)
                break;
            for (int i = pos; i < pos + len; i++) {
                if (bytes[i] == '\n') {
                    lineEnd = i;
                    break;
                }
            }
            pos += len;
            if (lineEnd >= 0)
                break;
        }
        int end = lineEnd >= 0 ? lineEnd : prefixLength(bytes, pos);
        if (end > 0 && bytes[end - 1] == '\r')
            end--;
        if (pos == 0) {
            LOGGER.warn("Empty lock file {}", lockFile.getAbsolutePath());
            return null;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    @NotNull
    protected File toFile(int id) {
        assert id >= 0;
        return new File(tmpDir(), "cpu-" + id + ".lock");
    }

    private File tmpDir() {
        final File tempDir = new File(System.getProperty("java.io.tmpdir"));

        if (!tempDir.exists())
            tempDir.mkdirs();

        return tempDir;
    }

    /**
     * Thrown when another process deleted the lock file between us opening the file and acquiring the lock
     */
    static class ConcurrentLockFileDeletionException extends Exception {
        private static final long serialVersionUID = 0L;
    }
}
