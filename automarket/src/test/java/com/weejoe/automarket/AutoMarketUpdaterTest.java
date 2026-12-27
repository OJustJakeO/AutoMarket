package com.weejoe.automarket;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoMarketUpdaterTest {
    @Test
    void comparesNumericVersionSegmentsRatherThanLexicographically() {
        assertTrue(AutoMarketUpdater.compareVersions("0.2.10", "0.2.9") > 0);
        assertTrue(AutoMarketUpdater.compareVersions("0.10.0", "0.9.99") > 0);
        assertTrue(AutoMarketUpdater.compareVersions("0.2.9", "0.2.10") < 0);
    }

    @Test
    void treatsMissingTrailingSegmentsAsZero() {
        assertEquals(0, AutoMarketUpdater.compareVersions("0.2", "0.2.0"));
        assertEquals(0, AutoMarketUpdater.compareVersions("1.4.0", "1.4"));
    }

    @Test
    void acceptsVersionTagsWithLeadingVOnInstalledVersion() {
        assertEquals(0, AutoMarketUpdater.compareVersions("0.2.2", "v0.2.2"));
        assertTrue(AutoMarketUpdater.compareVersions("0.2.3", "v0.2.2") > 0);
    }
}
