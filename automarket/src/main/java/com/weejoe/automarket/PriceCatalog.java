package com.weejoe.automarket;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

final class PriceCatalog {
    private final Map<Material, Double> buy = new EnumMap<>(Material.class);
    private final Map<Material, Double> sell = new EnumMap<>(Material.class);

    static PriceCatalog load(JavaPlugin plugin) {
        PriceCatalog catalog = new PriceCatalog();
        try (InputStream stream = plugin.getResource("prices.json")) {
            if (stream == null) { plugin.getLogger().warning("Bundled prices.json missing; using legacy prices."); return catalog; }
            JsonObject root = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            int loaded = 0;
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                if (!entry.getValue().isJsonObject()) continue;
                Material material = Material.matchMaterial(entry.getKey().toUpperCase(Locale.ROOT));
                if (material == null || material.isLegacy() || material.isAir()) continue;
                JsonObject values = entry.getValue().getAsJsonObject();
                double b = number(values, "unit_buy"), s = number(values, "unit_sell");
                if (b > 0) catalog.buy.put(material, b);
                if (s > 0) catalog.sell.put(material, s);
                if (b > 0 || s > 0) loaded++;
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
    double buyPrice(Material material) { return buy.getOrDefault(material, 0.0); }
    double sellPrice(Material material) { return sell.getOrDefault(material, 0.0); }
}
