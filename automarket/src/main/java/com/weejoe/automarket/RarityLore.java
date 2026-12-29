package com.weejoe.automarket;

import org.bukkit.ChatColor;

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
        String translated = ChatColor.translateAlternateColorCodes('&', line);
        String plain = ChatColor.stripColor(translated);
        if (plain == null) return "";
        String normalized = plain.trim().toUpperCase(Locale.ROOT);
        if (normalized.startsWith("RARITY:")) {
            normalized = normalized.substring("RARITY:".length()).trim();
        }
        return normalized;
    }
}
