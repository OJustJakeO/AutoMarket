package com.weejoe.automarket;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads PhoenixCrates reward configuration at runtime. It deliberately uses
 * a conservative item fingerprint (material + custom name + enchantments)
 * rather than a fixed list of crate items or display-name-only matching.
 */
final class PhoenixCratesMarket {
    private static final double MIN_CHANCE_PERCENT = 0.001;
    private static final double COMMON_PRICE = 0.10;
    private static final double RAREST_PRICE = 1_000_000.0;
    private static final Pattern TEXT_PART = Pattern.compile("text\\s*:\\s*\\\"((?:\\\\.|[^\\\"])*)\\\"");
    private static final Pattern ENCHANT = Pattern.compile("\\\"minecraft:([a-z0-9_]+)\\\"\\s*:\\s*(\\d+)");
    private final AutoMarketPlugin plugin;
    private final Map<Fingerprint, Double> prices = new ConcurrentHashMap<>();
    private String lastFileSignature = "";
    private volatile Map<ItemKey, List<PriceCandidate>> fallbackIndex = Map.of();

    PhoenixCratesMarket(AutoMarketPlugin plugin) {
        this.plugin = plugin;
    }

    void refresh() {
        Map<Fingerprint, Double> next = new HashMap<>();
        File crateFolder = new File(Bukkit.getPluginsFolder(), "PhoenixCrates/crates");
        if (!crateFolder.isDirectory()) {
            // Also support installations whose plugin folder uses a different case.
            File plugins = Bukkit.getPluginsFolder();
            File phoenixFolder = Arrays.stream(Objects.requireNonNullElse(plugins.listFiles(), new File[0]))
                    .filter(File::isDirectory).filter(f -> f.getName().equalsIgnoreCase("PhoenixCrates"))
                    .findFirst().orElse(null);
            if (phoenixFolder != null) crateFolder = new File(phoenixFolder, "crates");
        }
        if (!crateFolder.isDirectory()) {
            prices.clear();
            fallbackIndex = Map.of();
            lastFileSignature = "";
            return;
        }

        File[] files = crateFolder.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".yml")
                && !name.toLowerCase(Locale.ROOT).endsWith(".backup.yml"));
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        String signature = Arrays.stream(files)
                .map(file -> file.getName() + ":" + file.lastModified() + ":" + file.length())
                .collect(java.util.stream.Collectors.joining("|"));
        if (signature.equals(lastFileSignature)) return;

        for (File file : files) {
            try {
                YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
                ConfigurationSection rewards = yaml.getConfigurationSection("rewards");
                if (rewards == null) continue;
                double totalWeight = 0.0;
                for (String key : rewards.getKeys(false)) {
                    ConfigurationSection reward = rewards.getConfigurationSection(key);
                    if (reward != null && reward.getBoolean("enabled", true))
                        totalWeight += Math.max(0.0, reward.getDouble("weight", 0.0));
                }
                if (totalWeight <= 0.0) continue;

                ConfigurationSection stored = yaml.getConfigurationSection("internal-storage.items");
                for (String key : rewards.getKeys(false)) {
                    ConfigurationSection reward = rewards.getConfigurationSection(key);
                    if (reward == null || !reward.getBoolean("enabled", true)) continue;
                    double weight = Math.max(0.0, reward.getDouble("weight", 0.0));
                    if (weight <= 0.0) continue;
                    double chancePercent = (weight / totalWeight) * 100.0;
                    double specialPrice = rarityPrice(chancePercent);

                    ConfigurationSection winItems = reward.getConfigurationSection("win-items");
                    if (winItems == null) continue;
                    for (String itemKey : winItems.getKeys(false)) {
                        ConfigurationSection winItem = winItems.getConfigurationSection(itemKey);
                        if (winItem == null) continue;
                        String materialName = winItem.getString("material", "");
                        ItemStack configured = resolveRewardItem(materialName, stored);
                        if (configured == null || configured.getType().isAir()) continue;
                        Fingerprint fingerprint = Fingerprint.from(configured);
                        // Only custom/non-vanilla metadata items receive rarity overrides.
                        if (fingerprint != null) next.merge(fingerprint, specialPrice, Math::max);
                    }
                }
            } catch (Exception ex) {
                plugin.getLogger().warning("Could not read PhoenixCrates file " + file.getName() + ": " + ex.getMessage());
            }
        }
        prices.clear();
        prices.putAll(next);
        Map<ItemKey, List<PriceCandidate>> index = new HashMap<>();
        next.forEach((fingerprint, price) -> index
                .computeIfAbsent(new ItemKey(fingerprint.material(), fingerprint.name(), fingerprint.metaSignature()), ignored -> new ArrayList<>())
                .add(new PriceCandidate(fingerprint.enchants(), price)));
        index.replaceAll((key, candidates) -> List.copyOf(candidates));
        fallbackIndex = Map.copyOf(index);
        lastFileSignature = signature;
        plugin.getLogger().info("PhoenixCrates rarity prices refreshed: " + prices.size() + " item fingerprints.");
    }

    double price(ItemStack item) {
        if (item == null || item.getType().isAir()) return 0.0;
        Fingerprint fingerprint = Fingerprint.from(item);
        if (fingerprint == null) return 0.0;
        Double exact = prices.get(fingerprint);
        if (exact != null) return exact;

        // PhoenixCrates may apply additional enchantments while granting a reward.
        // Accept the configured reward fingerprint when its enchantments are all
        // present at equal or higher levels on the received item.
        List<PriceCandidate> candidates = fallbackIndex.get(new ItemKey(fingerprint.material(), fingerprint.name(), fingerprint.metaSignature()));
        if (candidates == null) return 0.0;
        for (PriceCandidate candidate : candidates) {
            boolean matches = candidate.enchants().entrySet().stream().allMatch(enchant ->
                    fingerprint.enchants().getOrDefault(enchant.getKey(), 0) >= enchant.getValue());
            if (matches) return candidate.price();
        }
        return 0.0;
    }

    private ItemStack resolveRewardItem(String configuredMaterial, ConfigurationSection stored) {
        if (configuredMaterial == null || configuredMaterial.isBlank()) return null;
        if (configuredMaterial.regionMatches(true, 0, "custom:", 0, 7)) {
            String id = configuredMaterial.substring(7);
            if (stored == null) return null;
            Object raw = stored.get(id);
            // Bukkit's YAML loader may already deserialize the stored object into
            // an ItemStack instead of leaving its serialized map.
            if (raw instanceof ItemStack itemStack) return itemStack.clone();
            Map<String, Object> serialized = toMap(raw);
            if (serialized == null) return null;
            ItemStack parsed = deserializeModernItem(serialized);
            if (parsed != null) return parsed;
            // Safe fallback for PhoenixCrates' modern ItemStack YAML format.
            return fromModernItemMap(serialized);
        }
        Material material = Material.matchMaterial(configuredMaterial);
        if (material == null) material = Material.matchMaterial(configuredMaterial.replace(':', '_'));
        return material == null ? null : new ItemStack(material);
    }

    private Map<String, Object> toMap(Object value) {
        if (value instanceof ConfigurationSection section) {
            Map<String, Object> result = new LinkedHashMap<>();
            section.getValues(false).forEach((k, v) -> result.put(k, deepValue(v)));
            return result;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), deepValue(v)));
            return result;
        }
        return null;
    }

    private Object deepValue(Object value) {
        if (value instanceof ConfigurationSection section) return toMap(section);
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), deepValue(v)));
            return result;
        }
        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>();
            for (Object entry : list) result.add(deepValue(entry));
            return result;
        }
        return value;
    }

    private ItemStack deserializeModernItem(Map<String, Object> serialized) {
        try {
            Object unsafe = Bukkit.class.getMethod("getUnsafe").invoke(null);
            return (ItemStack) unsafe.getClass().getMethod("deserializeItem", Map.class).invoke(unsafe, serialized);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private ItemStack fromModernItemMap(Map<String, Object> serialized) {
        String id = String.valueOf(serialized.getOrDefault("id", ""));
        Material material = Material.matchMaterial(id.replace("minecraft:", ""));
        if (material == null) return null;
        ItemStack item = new ItemStack(material);
        Object componentsObject = serialized.get("components");
        if (!(componentsObject instanceof Map<?, ?> components)) return item;
        ItemMeta meta = item.getItemMeta();
        Object customName = components.get("minecraft:custom_name");
        if (customName instanceof String nameData) {
            String plain = plainText(nameData);
            if (!plain.isBlank()) meta.setDisplayName(plain);
        }
        Object enchantData = components.get("minecraft:enchantments");
        if (enchantData instanceof String enchantJson) {
            Matcher matcher = ENCHANT.matcher(enchantJson);
            while (matcher.find()) {
                Enchantment enchantment = Enchantment.getByKey(org.bukkit.NamespacedKey.minecraft(matcher.group(1)));
                if (enchantment != null) {
                    try { meta.addEnchant(enchantment, Integer.parseInt(matcher.group(2)), true); }
                    catch (NumberFormatException ignored) { }
                }
            }
        }
        item.setItemMeta(meta);
        return item;
    }

    private String plainText(String component) {
        Matcher matcher = TEXT_PART.matcher(component);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) result.append(matcher.group(1).replace("\\n", " "));
        return ChatColor.stripColor(result.toString()).trim();
    }

    private double rarityPrice(double chancePercent) {
        double chance = Math.max(MIN_CHANCE_PERCENT, Math.min(100.0, chancePercent));
        double progress = Math.log(100.0 / chance) / Math.log(100.0 / MIN_CHANCE_PERCENT);
        return COMMON_PRICE * Math.pow(RAREST_PRICE / COMMON_PRICE, progress);
    }

    private record ItemKey(Material material, String name, String metaSignature) { }
    private record PriceCandidate(SortedMap<String, Integer> enchants, double price) { }

    private record Fingerprint(Material material, String name, String metaSignature, SortedMap<String, Integer> enchants) {
        static Fingerprint from(ItemStack item) {
            if (item == null || !item.hasItemMeta()) return null;
            ItemMeta meta = item.getItemMeta();
            String name = meta.hasDisplayName() ? ChatColor.stripColor(meta.getDisplayName()).trim() : "";
            SortedMap<String, Integer> enchants = new TreeMap<>();
            meta.getEnchants().forEach((enchantment, level) -> enchants.put(enchantment.getKey().toString(), level));

            // Compare all other ItemMeta (lore, custom model data, PDC, attributes,
            // etc.) after removing enchantments. This permits PhoenixCrates to add
            // enchantments at grant time without letting a renamed vanilla item mimic
            // a configured rare reward.
            ItemMeta signatureMeta = meta.clone();
            for (Enchantment enchantment : new ArrayList<>(signatureMeta.getEnchants().keySet()))
                signatureMeta.removeEnchant(enchantment);
            String metaSignature = new TreeMap<>(signatureMeta.serialize()).toString();

            ItemMeta vanillaMeta = new ItemStack(item.getType()).getItemMeta();
            String vanillaSignature = vanillaMeta == null ? "" : new TreeMap<>(vanillaMeta.serialize()).toString();
            if (enchants.isEmpty() && metaSignature.equals(vanillaSignature)) return null;
            return new Fingerprint(item.getType(), name, metaSignature, enchants);
        }
    }
}
