package com.weejoe.automarket;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RarityLoreTest {
    @Test
    void recognisesPlainAndColourCodedRarityLabels() {
        assertTrue(RarityLore.isRarityLabel("RARE"));
        assertTrue(RarityLore.isRarityLabel("&1R&3A&5R&dE"));
        assertTrue(RarityLore.isRarityLabel("§6LEGENDARY"));
        assertTrue(RarityLore.isRarityLabel("&7Rarity: &5EPIC"));
    }

    @Test
    void onlyAllowsRarityOnlyLore() {
        assertTrue(RarityLore.isOnlyRarityLore(List.of("&1R&3A&5R&dE")));
        assertTrue(RarityLore.isOnlyRarityLore(List.of("", "§6LEGENDARY")));
        assertFalse(RarityLore.isOnlyRarityLore(List.of("RARE", "Limited edition reward")));
        assertFalse(RarityLore.isOnlyRarityLore(List.of("Custom item lore")));
        assertFalse(RarityLore.isOnlyRarityLore(List.of()));
    }
}
