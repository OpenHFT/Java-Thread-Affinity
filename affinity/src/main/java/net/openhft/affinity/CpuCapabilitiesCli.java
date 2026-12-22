/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Set;

/** Read-only tab-separated observations. Requires an explicit caller-supplied CPU envelope. */
public final class CpuCapabilitiesCli {
    private static final String USAGE = "--allowed IDS [--sysfs-root PATH] [--allow-homogeneous] [--show-locks [--lock-dir PATH]]";

    private CpuCapabilitiesCli() { }
    public static void main(String[] args) { System.exit(run(args, System.out, System.err)); }

    static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            if (args.length == 1 && "--help".equals(args[0])) {
                out.println("Usage: CpuCapabilitiesCli " + USAGE);
                return 0;
            }
            BitSet allowed = null;
            Path root = Paths.get("/sys");
            Path lockDir = null;
            Set<String> options = new HashSet<>();
            for (int i = 0; i < args.length; i++) {
                String option = args[i];
                if (!options.add(option))
                    throw new IllegalArgumentException("repeated option " + option);
                if ("--show-locks".equals(option) || "--allow-homogeneous".equals(option))
                    continue;
                if (i + 1 >= args.length || args[i + 1].startsWith("--"))
                    throw new IllegalArgumentException("expected " + USAGE);
                String value = args[++i];
                switch (option) {
                    case "--allowed": allowed = CpuIdList.parse(value); break;
                    case "--sysfs-root": root = Paths.get(value); break;
                    case "--lock-dir": lockDir = Paths.get(value); break;
                    default: throw new IllegalArgumentException("unknown option " + option);
                }
            }
            if (allowed == null || allowed.isEmpty())
                throw new IllegalArgumentException("supply a non-empty --allowed envelope");
            boolean allowHomogeneous = options.contains("--allow-homogeneous");
            boolean showLocks = options.contains("--show-locks");
            if (lockDir != null && !showLocks)
                throw new IllegalArgumentException("--lock-dir requires --show-locks");
            LinuxLockReport locks = showLocks ? new LinuxLockReport(lockDir == null
                    ? Paths.get(System.getProperty("java.io.tmpdir")) : lockDir, Paths.get("/proc")) : null;
            CpuCapabilitySnapshot snapshot = LinuxCpuCapabilities.read(root, allowed);
            out.println("allowed_source\tcaller_supplied");
            out.println("allowed_ids\t" + allowed);
            out.println("cpu\tclass\tconfidence\tclass_source\tmaximum_khz\tfrequency_source"
                    + (showLocks ? LinuxLockReport.COLUMNS : ""));
            for (CpuCapability cpu : snapshot.cpus().values()) {
                out.println(cpu.cpuId() + "\t" + cpu.coreType() + "\t" + cpu.confidence() + "\t"
                        + escape(cpu.source()) + "\t"
                        + (cpu.maximumFrequencyKhz().isPresent() ? cpu.maximumFrequencyKhz().getAsLong() : "unknown")
                        + "\t" + escape(cpu.frequencySource())
                        + (showLocks ? locks.columns(cpu.cpuId()) : ""));
            }
            for (String diagnostic : snapshot.diagnostics()) err.println("diagnostic\t" + escape(diagnostic));
            boolean homogeneousFallback = allowHomogeneous && !snapshot.cpus().isEmpty() && snapshot.bothPmuListsAbsent();
            boolean incomplete = snapshot.cpus().isEmpty()
                    || (!homogeneousFallback && (!snapshot.diagnostics().isEmpty()
                    || snapshot.cpus().values().stream().anyMatch(c -> c.coreType() == CpuCapability.CoreType.UNKNOWN)));
            String status = incomplete ? "incomplete" : (homogeneousFallback ? "homogeneous" : "observed");
            out.println("status\t" + status);
            return incomplete ? 3 : 0;
        } catch (IllegalArgumentException invalid) {
            err.println("argument_error\t" + escape(invalid.getMessage()));
            return 2;
        }
    }

    static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "\\r").replace("\n", "\\n");
    }
}
