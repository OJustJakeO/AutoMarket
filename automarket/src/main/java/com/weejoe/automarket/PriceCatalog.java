package com.weejoe.automarket;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

final class PriceCatalog {
    private final Map<String, Double> buy = new java.util.HashMap<>();
    private final Map<String, Double> sell = new java.util.HashMap<>();
    private final Map<String, Double> stackBuy = new java.util.HashMap<>();
    private final Map<String, Double> stackSell = new java.util.HashMap<>();

    static PriceCatalog load(JavaPlugin plugin) {
        PriceCatalog catalog = new PriceCatalog();
        try (InputStream stream = plugin.getResource("prices.json")) {
            if (stream == null) { plugin.getLogger().warning("Bundled prices.json missing; ordinary items will be protected from sale."); return catalog; }
            JsonObject root = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            int loaded = 0;
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                String key = entry.getKey().toLowerCase(Locale.ROOT);
                JsonObject values = entry.getValue().getAsJsonObject();
                double b = number(values, "unit_buy"), s = number(values, "unit_sell");
                double sb = number(values, "stack_buy"), ss = number(values, "stack_sell");
                if (b > 0) catalog.buy.put(key, b);
                if (s > 0) catalog.sell.put(key, s);
                if (sb > 0) catalog.stackBuy.put(key, sb);
                if (ss > 0) catalog.stackSell.put(key, ss);
                if (b > 0 || s > 0 || sb > 0 || ss > 0) loaded++;
            }
            plugin.getLogger().info("Loaded " + loaded + " item prices from prices.json.");
        } catch (Exception ex) {
            plugin.getLogger().severe("Could not load prices.json: " + ex.getMessage());
        }
        return catalog;
    }

    private static double number(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return 0;
        double result = value.getAsDouble();
        return Double.isFinite(result) && result > 0 ? result : 0;
    }
    private static String materialKey(Material material) {
        return material.name().toLowerCase(Locale.ROOT);
    }
    double buyPrice(Material material) { return buy.getOrDefault(materialKey(material), 0.0); }
    double sellPrice(Material material) { return sell.getOrDefault(materialKey(material), 0.0); }
    double stackBuyPrice(Material material) { return stackBuy.getOrDefault(materialKey(material), 0.0); }
    double stackSellPrice(Material material) { return stackSell.getOrDefault(materialKey(material), 0.0); }

    /**
     * Prices an item from the JSON catalogue only: material unit_sell plus the
     * matching enchanted-book unit_sell for every enchantment level.
     * Returns zero if any required catalogue entry is absent.
     */
    double itemSellPrice(ItemStack item) {
        if (item == null || item.getType().isAir()) return 0.0;
        double total = sellPrice(item.getType());
        if (total <= 0.0) return 0.0;
        if (item.hasItemMeta()) {
            for (Map.Entry<Enchantment, Integer> enchant : item.getEnchantments().entrySet()) {
                String key = "enchanted_book_" + enchant.getKey().getKey().getKey().toLowerCase(Locale.ROOT)
                        + "_" + enchant.getValue();
                double enchantPrice = sell.getOrDefault(key, 0.0);
                if (enchantPrice <= 0.0) return 0.0;
                total += enchantPrice;
            }
        }
        return Double.isFinite(total) ? total : 0.0;
    }
}
