/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import net.openhft.affinity.impl.VanillaCpuLayout;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CpuInfoProcessorBlockTest {
    private static VanillaCpuLayout layout(String input) throws IOException {
        return VanillaCpuLayout.fromCpuInfo(new ByteArrayInputStream(input.getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void countsOnlyProcessorBlocksInANumberedLayout() throws IOException {
        String input = "board: header\n\ncore id: 7\nprocessor: 0\n\n\n"
                + "processor: 1\ncore id: 7\n\nFeatures: machine\n\nHardware: board\n";
        VanillaCpuLayout cpus = layout(input);
        assertEquals(2, cpus.cpus());
        assertEquals(7, cpus.coreId(0));
        assertEquals(7, cpus.coreId(1));
        assertEquals(0, cpus.threadId(0));
        assertEquals(1, cpus.threadId(1));
    }

    @Test
    void includesANumberedFinalProcessorWithoutABlankLine() throws IOException {
        VanillaCpuLayout cpus = layout("processor: 0\n\nprocessor: 1");
        assertEquals(2, cpus.cpus());
        assertEquals(0, cpus.coreId(0));
        assertEquals(1, cpus.coreId(1));
    }

    @Test
    void preservesUnnumberedLayoutWithAnExplicitCore() throws IOException {
        VanillaCpuLayout cpus = layout("core id: 9\n\ncore id: 10\n\n");
        assertEquals(2, cpus.cpus());
        assertEquals(9, cpus.coreId(0));
        assertEquals(10, cpus.coreId(1));
    }
}
