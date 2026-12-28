/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Point-in-time observations from a separate Linux process sharing the writer's lock directory. */
final class LinuxLockReport {
    static final String COLUMNS = "\treservation_status\towner_pid\towner_native_tid\tacquired_at\towner_since"
            + "\treservation_age_ms\towner_tenure_ms";
    private static final String UNKNOWN = "unknown";
    private final Path directory;
    private final Path proc;

    LinuxLockReport(Path directory, Path proc) {
        this.directory = directory;
        this.proc = proc;
    }

    String columns(int cpu) {
        Path path = directory.resolve("cpu-" + cpu + ".lock");
        try {
            // The absence of the path can be observed on filesystems without Unix attributes.
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
                return empty(Files.isDirectory(directory) ? "no-record" : UNKNOWN);
            String identity = fileIdentity(path);
            String self = Files.readSymbolicLink(proc.resolve("self")).toString();
            // A procfs mounted in an ancestor PID namespace can give different PID numbers.
            boolean localView;
            try (java.util.stream.Stream<String> status = Files.lines(proc.resolve("self/status"))) {
                localView = status.anyMatch(line -> line.startsWith("NSpid:")
                        && line.substring(6).trim().equals(self));
            }
            if (!localView)
                return empty(UNKNOWN);
            String namespace = Files.readSymbolicLink(proc.resolve("self/ns/pid")).toString();
            String before = kernelOwner(identity);
            // Closing another descriptor for our own POSIX lock could release it.
            if (self.equals(before) || UNKNOWN.equals(before))
                return empty(UNKNOWN);
            byte[] first = content(path);
            byte[] second = content(path);
            if (!Arrays.equals(first, second) || !identity.equals(fileIdentity(path))
                    || !before.equals(kernelOwner(identity)))
                return empty(UNKNOWN);
            String row = record(first, before, namespace, Instant.now());
            if (row.startsWith("\tstale\t")) {
                String pid = new String(first, StandardCharsets.UTF_8).split("\\r?\\n", 2)[0];
                if (!Files.notExists(proc.resolve(pid)))
                    return empty(UNKNOWN);
            }
            return row;
        } catch (IOException | RuntimeException unavailable) {
            return empty(UNKNOWN);
        }
    }

    static String fileIdentity(Path path) throws IOException {
        Map<String, Object> attrs = Files.readAttributes(path, "unix:dev,ino,isRegularFile", LinkOption.NOFOLLOW_LINKS);
        if (!Boolean.TRUE.equals(attrs.get("isRegularFile")))
            throw new IOException("not a regular lock file");
        long dev = (Long) attrs.get("dev");
        long major = ((dev >>> 8) & 0xfffL) | ((dev >>> 32) & 0xfffff000L);
        long minor = (dev & 0xffL) | ((dev >>> 12) & 0xffffff00L);
        return Long.toHexString(major) + ":" + Long.toHexString(minor) + ":" + Long.toUnsignedString((Long) attrs.get("ino"));
    }

    private String kernelOwner(String identity) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(proc.resolve("locks"), StandardCharsets.US_ASCII)) {
            String owner = "";
            for (String line; (line = reader.readLine()) != null;) {
                String[] fields = line.trim().split("\\s+");
                if (fields.length < 8 || "->".equals(fields[1]))
                    continue;
                String key = fields[5].replaceFirst("^0+(?=[0-9a-f])", "")
                        .replaceFirst(":0+(?=[0-9a-f])", ":");
                if (!identity.equals(key))
                    continue;
                if (!owner.isEmpty() || !"POSIX".equals(fields[1]) || !"WRITE".equals(fields[3])
                        || !"0".equals(fields[6]) || !"EOF".equals(fields[7]))
                    return UNKNOWN;
                owner = fields[4];
            }
            return owner;
        }
    }

    private static byte[] content(Path path) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(1024);
        try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
                // Bound a diagnostic read even if the file is being replaced.
            }
        }
        if (!buffer.hasRemaining())
            throw new IOException("oversized lock record");
        return Arrays.copyOf(buffer.array(), buffer.position());
    }

    static String record(byte[] bytes, String kernelPid, String namespace, Instant now) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        String[] lines = text.split("\\r?\\n");
        if (lines.length < 2 || !lines[0].matches("[1-9][0-9]*"))
            return empty(UNKNOWN);
        String pid = lines[0];
        Instant acquired;
        Instant since = null;
        String tid = UNKNOWN;
        if (lines.length == 2) {
            SimpleDateFormat date = new SimpleDateFormat("yyyy.MM.dd 'at' HH:mm:ss z", Locale.ENGLISH);
            date.setLenient(false);
            ParsePosition pos = new ParsePosition(0);
            Date parsed = date.parse(lines[1], pos);
            if (parsed == null || pos.getIndex() != lines[1].length() || !pid.equals(kernelPid))
                return empty(UNKNOWN);
            acquired = parsed.toInstant();
        } else {
            Map<String, String> fields = new HashMap<>();
            for (int i = 2; i < lines.length; i++) {
                int equals = lines[i].indexOf('=');
                if (equals <= 0 || fields.put(lines[i].substring(0, equals), lines[i].substring(equals + 1)) != null)
                    return empty(UNKNOWN);
            }
            if (!text.endsWith("\n") || !namespace.equals(fields.get("pidNamespace")))
                return empty(UNKNOWN);
            tid = fields.get("tid");
            if (tid == null || !(UNKNOWN.equals(tid) || tid.matches("[1-9][0-9]*")))
                return empty(UNKNOWN);
            try {
                acquired = Instant.parse(fields.get("acquiredAt"));
                since = Instant.parse(fields.get("ownerSince"));
            } catch (RuntimeException malformed) {
                return empty(UNKNOWN);
            }
            if (kernelPid.isEmpty())
                return empty("stale");
            if (!pid.equals(kernelPid))
                return empty(UNKNOWN);
        }
        return "\theld\t" + pid + "\t" + tid + "\t" + acquired + "\t" + (since == null ? UNKNOWN : since)
                + "\t" + age(acquired, now) + "\t" + age(since, now);
    }

    private static String age(Instant start, Instant now) {
        if (start == null || start.isAfter(now))
            return UNKNOWN;
        try {
            return Long.toString(Duration.between(start, now).toMillis());
        } catch (ArithmeticException overflow) {
            return UNKNOWN;
        }
    }

    private static String empty(String state) {
        return "\t" + state + "\tunknown\tunknown\tunknown\tunknown\tunknown\tunknown";
    }
}
