package com.weejoe.automarket;

import java.util.List;
import java.util.Locale;

/** Recognises administrator-assigned rarity labels without trusting arbitrary item lore. */
final class RarityLore {
    private RarityLore() {}

    private static final List<String> RARITIES = List.of(
            "COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY"
    );

    static boolean isOnlyRarityLore(List<String> lore) {
        if (lore == null || lore.isEmpty()) return false;
        boolean foundRarity = false;
        for (String line : lore) {
            String normalized = normalize(line);
            if (normalized.isEmpty()) continue;
            if (!RARITIES.contains(normalized)) return false;
            foundRarity = true;
        }
        return foundRarity;
    }

    static boolean isRarityLabel(String line) {
        return RARITIES.contains(normalize(line));
    }

    private static String normalize(String line) {
        if (line == null || line.isBlank()) return "";
        // Remove legacy Bukkit colour/formatting codes without requiring Bukkit at
        // test runtime. This also strips the repeated markers used by hex colours.
        String plain = line.replaceAll("(?i)[&§][0-9A-FK-ORX]", "");
        String normalized = plain.trim().toUpperCase(Locale.ROOT);
        if (normalized.startsWith("RARITY:")) {
            normalized = normalized.substring("RARITY:".length()).trim();
        }
        return normalized;
    }
}
