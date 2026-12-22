/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.BitSet;

/** Read-only tab-separated observations. Requires an explicit caller-supplied CPU envelope. */
public final class CpuCapabilitiesCli {
    private CpuCapabilitiesCli() { }
    public static void main(String[] args) { System.exit(run(args, System.out, System.err)); }

    static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            if (args.length == 1 && "--help".equals(args[0])) {
                out.println("Usage: CpuCapabilitiesCli --allowed IDS [--sysfs-root PATH] [--allow-homogeneous]");
                return 0;
            }
            String allowedArg = null;
            Path root = Paths.get("/sys");
            boolean sysfsRootSet = false;
            boolean allowHomogeneous = false;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--allowed":
                        if (++i >= args.length || allowedArg != null)
                            throw new IllegalArgumentException("expected single --allowed IDS");
                        allowedArg = args[i];
                        break;
                    case "--sysfs-root":
                        if (++i >= args.length || sysfsRootSet)
                            throw new IllegalArgumentException("expected single --sysfs-root PATH");
                        root = Paths.get(args[i]);
                        sysfsRootSet = true;
                        break;
                    case "--allow-homogeneous":
                        allowHomogeneous = true;
                        break;
                    default:
                        throw new IllegalArgumentException("expected --allowed IDS [--sysfs-root PATH] [--allow-homogeneous]");
                }
            }
            if (allowedArg == null)
                throw new IllegalArgumentException("expected --allowed IDS [--sysfs-root PATH] [--allow-homogeneous]");
            BitSet allowed = CpuIdList.parse(allowedArg);
            if (allowed.isEmpty()) throw new IllegalArgumentException("empty allowed envelope");
            CpuCapabilitySnapshot snapshot = LinuxCpuCapabilities.read(root, allowed);
            out.println("allowed_source\tcaller_supplied");
            out.println("allowed_ids\t" + allowed);
            out.println("cpu\tclass\tconfidence\tclass_source\tmaximum_khz\tfrequency_source");
            for (CpuCapability cpu : snapshot.cpus().values()) {
                out.println(cpu.cpuId() + "\t" + cpu.coreType() + "\t" + cpu.confidence() + "\t"
                        + escape(cpu.source()) + "\t"
                        + (cpu.maximumFrequencyKhz().isPresent() ? cpu.maximumFrequencyKhz().getAsLong() : "unknown")
                        + "\t" + escape(cpu.frequencySource()));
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
