/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity.impl;

import java.util.BitSet;

/*
 * Created by andre on 20/06/15.
 */
public final class Utilities {
    public static final boolean ISLINUX = "Linux".equals(System.getProperty("os.name"));
    static final boolean IS64BIT = is64Bit0();

    private Utilities() {
        throw new InstantiationError("Must not instantiate this class");
    }

    /**
     * Creates a hexadecimal representation of the bit set, most significant bit first,
     * as used for a CPU mask: bit {@code n} is CPU {@code n}. Every 64-bit word below the
     * highest one is padded with leading zeros to 16 digits, so the result is unambiguous
     * for masks that reach CPU 64 or above. An empty bit set gives an empty string.
     *
     * @param set the bit set to convert
     * @return the hexadecimal string representation
     */
    public static String toHexString(final BitSet set) {
        return toString(set, 4);
    }

    /**
     * Creates a binary representation of the bit set, most significant bit first.
     * Every 64-bit word below the highest one is padded with leading zeros to 64 digits.
     * An empty bit set gives an empty string.
     *
     * @param set the bit set to convert
     * @return the binary string representation
     */
    public static String toBinaryString(BitSet set) {
        return toString(set, 1);
    }

    private static String toString(BitSet set, int bitsPerDigit) {
        final long[] longs = set.toLongArray();
        final int digitsPerWord = 64 / bitsPerDigit;
        final StringBuilder sb = new StringBuilder(longs.length * digitsPerWord);
        for (int i = longs.length - 1; i >= 0; i--) {
            String word = bitsPerDigit == 4 ? Long.toHexString(longs[i]) : Long.toBinaryString(longs[i]);
            if (i < longs.length - 1) {
                for (int pad = word.length(); pad < digitsPerWord; pad++) {
                    sb.append('0');
                }
            }
            sb.append(word);
        }
        return sb.toString();
    }

    public static boolean is64Bit() {
        return IS64BIT;
    }

    private static boolean is64Bit0() {
        String systemProp;
        systemProp = System.getProperty("com.ibm.vm.bitmode");
        if (systemProp != null) {
            return "64".equals(systemProp);
        }
        systemProp = System.getProperty("sun.arch.data.model");
        if (systemProp != null) {
            return "64".equals(systemProp);
        }
        systemProp = System.getProperty("java.vm.version");
        return systemProp != null && systemProp.contains("_64");
    }

    /**
     * Returns the current process id. Uses {@code ProcessHandle} when running
     * on Java&nbsp;9 or later and falls back to parsing
     * {@code RuntimeMXBean#getName()} on earlier versions.
     *
     * @return the process id or {@code -1} if it cannot be determined
     */
    public static int currentProcessId() {
        try {
            // Java 9+ provides ProcessHandle which has a pid() method.
            Class<?> phClass = Class.forName("java.lang.ProcessHandle");
            Object current = phClass.getMethod("current").invoke(null);
            long pid = (Long) phClass.getMethod("pid").invoke(current);
            return (int) pid;
        } catch (Throwable ignored) {
            // ignore and fallback to the pre-Java 9 approach
        }

        try {
            String name = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
            return Integer.parseInt(name.split("@")[0]);
        } catch (Throwable e) {
            return -1;
        }
    }
}
