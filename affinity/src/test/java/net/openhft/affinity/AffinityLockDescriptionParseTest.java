/*
 * Copyright 2013-2025 chronicle.software; SPDX-License-Identifier: Apache-2.0
 */
package net.openhft.affinity;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Malformed descriptions name the input in an {@link IllegalArgumentException}; none of these cases binds a thread.
 */
class AffinityLockDescriptionParseTest extends BaseAffinityTest {

    private static IllegalArgumentException assertCannotParse(String desc) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> AffinityLock.acquireLock(desc));
        // NumberFormatException is an IllegalArgumentException too, so check the type and message exactly
        assertEquals(IllegalArgumentException.class, e.getClass(), "for '" + desc + "': " + e);
        assertEquals("Cannot parse '" + desc.trim().toLowerCase(Locale.ROOT) + "'", e.getMessage());
        return e;
    }

    @Test
    void csvWithNonNumericEntryIsRejectedWithTheDescription() {
        assertTrue(assertCannotParse("csv:1,2,x").getCause() instanceof NumberFormatException);
        assertCannotParse("CSV:1,x");
        assertCannotParse(" csv:1,x ");
    }

    @Test
    void csvWithEmptyEntryIsRejectedWithTheDescription() {
        assertCannotParse("csv:1,,2");
    }

    @Test
    void csvWithNoEntriesIsRejected() {
        assertCannotParse("csv:");
        assertCannotParse("csv:,");
        assertCannotParse("csv: , ");
    }

    @Test
    void trailingCommasAfterAnIdAreIgnored() {
        // This ID is outside the inventory, so parsing it cannot bind the caller.
        for (String suffix : new String[]{"", ",", ",,"}) {
            try (AffinityLock lock = AffinityLock.acquireLock("csv:" + Integer.MAX_VALUE + suffix)) {
                assertFalse(lock.isAllocated());
            }
        }
    }

    @Test
    void surroundingWhitespaceIsIgnoredLikeInsideCsv() {
        for (String desc : new String[]{" none", "none ", "\tNONE\n"}) {
            try (AffinityLock lock = AffinityLock.acquireLock(desc)) {
                assertFalse(lock.isAllocated(), desc);
                assertFalse(lock.isBound(), desc);
            }
        }
    }

    @Test
    void otherMalformedDescriptionsStillNameTheInputControl() {
        assertCannotParse("lastx");
        assertCannotParse("anyone");
    }
}
