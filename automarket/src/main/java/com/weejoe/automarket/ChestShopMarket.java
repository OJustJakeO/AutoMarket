package com.weejoe.automarket;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.TileState;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only ChestShop market observer.
 * Uses ChestShop's runtime event classes reflectively so ChestShop remains optional
 * and AutoMarket does not need to bundle or shade ChestShop classes.
 */
final class ChestShopMarket implements Listener {
    private static final Pattern BUY_PRICE = Pattern.compile("(?i)\\bB\\s*[:=]?\\s*([£$€]?\\s*[0-9][0-9,]*(?:\\.[0-9]+)?)");
    private final AutoMarketPlugin plugin;
    private final Map<String, ShopObservation> shops = new HashMap<>();
    private final Map<Material, Map<String, ShopObservation>> shopsByMaterial = new EnumMap<>(Material.class);
    private final Map<Material, Double> medianBuyPriceByMaterial = new EnumMap<>(Material.class);
    private Plugin chestShopPlugin;

    ChestShopMarket(AutoMarketPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        chestShopPlugin = Bukkit.getPluginManager().getPlugin("ChestShop");
        if (chestShopPlugin == null) return;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        registerChestShopEvent("com.Acrobot.ChestShop.Events.ShopCreatedEvent", this::refreshEventSign);
        registerChestShopEvent("com.Acrobot.ChestShop.Events.ShopEditedEvent", this::refreshEventSign);
        registerChestShopEvent("com.Acrobot.ChestShop.Events.ShopDestroyedEvent", this::removeEventSign);
        scanLoadedChunks();
        plugin.getLogger().info("ChestShop market observer enabled; indexing loaded chunks in small batches.");
    }

    private void registerChestShopEvent(String className, java.util.function.Consumer<Event> handler) {
        try {
            Class<?> raw = Class.forName(className, true, chestShopPlugin.getClass().getClassLoader());
            if (!Event.class.isAssignableFrom(raw)) return;
            @SuppressWarnings("unchecked")
            Class<? extends Event> eventClass = (Class<? extends Event>) raw;
            Bukkit.getPluginManager().registerEvent(eventClass, this, EventPriority.MONITOR,
                    (listener, event) -> {
                        if (event instanceof org.bukkit.event.Cancellable cancellable && cancellable.isCancelled()) return;
                        handler.accept(event);
                    }, plugin, true);
        } catch (ClassNotFoundException | LinkageError ex) {
            plugin.getLogger().warning("ChestShop event unavailable: " + className + " (" + ex.getMessage() + ")");
        }
    }

    private void refreshEventSign(Event event) {
        Sign sign = invokeSign(event, "getSign");
        if (sign == null) return;
        Bukkit.getScheduler().runTask(plugin, () -> updateSign(sign.getLocation()).forEach(this::rebuildPriceCache));
    }

    private void removeEventSign(Event event) {
        Sign sign = invokeSign(event, "getSign");
        if (sign != null) {
            ShopObservation removed = removeShop(key(sign.getLocation()));
            if (removed != null) rebuildPriceCache(removed.material);
        }
    }

    private Sign invokeSign(Event event, String methodName) {
        try {
            Object value = event.getClass().getMethod(methodName).invoke(event);
            return value instanceof Sign sign ? sign : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    @org.bukkit.event.EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> scanChunk(event.getChunk()));
    }

    @org.bukkit.event.EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        BlockState state = event.getBlock().getState();
        if (state instanceof Sign sign) {
            ShopObservation removed = removeShop(key(sign.getLocation()));
            if (removed != null) rebuildPriceCache(removed.material);
        }
    }

    void scanLoadedChunks() {
        List<org.bukkit.Chunk> loadedChunks = new ArrayList<>();
        for (World world : Bukkit.getWorlds())
            Collections.addAll(loadedChunks, world.getLoadedChunks());
        scanLoadedChunksBatch(loadedChunks, 0);
    }

    private void scanLoadedChunksBatch(List<org.bukkit.Chunk> chunks, int startIndex) {
        // Keep startup indexing from monopolising a tick on servers with many loaded chunks.
        int endIndex = Math.min(startIndex + 2, chunks.size());
        Set<Material> dirtyMaterials = EnumSet.noneOf(Material.class);
        for (int i = startIndex; i < endIndex; i++) {
            org.bukkit.Chunk chunk = chunks.get(i);
            if (chunk.isLoaded()) scanChunk(chunk, dirtyMaterials);
        }
        dirtyMaterials.forEach(this::rebuildPriceCache);
        if (endIndex < chunks.size()) {
            Bukkit.getScheduler().runTask(plugin, () -> scanLoadedChunksBatch(chunks, endIndex));
        } else {
            plugin.getLogger().info("ChestShop market scan complete: " + shops.size() + " known shops.");
        }
    }

    private void scanChunk(org.bukkit.Chunk chunk) {
        Set<Material> dirtyMaterials = EnumSet.noneOf(Material.class);
        scanChunk(chunk, dirtyMaterials);
        dirtyMaterials.forEach(this::rebuildPriceCache);
    }

    private void scanChunk(org.bukkit.Chunk chunk, Set<Material> dirtyMaterials) {
        for (BlockState state : chunk.getTileEntities()) {
            if (state instanceof Sign sign) {
                Set<Material> changed = updateSign(sign.getLocation());
                if (dirtyMaterials != null) dirtyMaterials.addAll(changed);
            }
        }
    }

    private Set<Material> updateSign(org.bukkit.Location location) {
        Set<Material> dirty = EnumSet.noneOf(Material.class);
        if (location == null || location.getWorld() == null) return dirty;
        String shopKey = key(location);
        ShopObservation previous = removeShop(shopKey);
        if (previous != null) dirty.add(previous.material);
        BlockState state = location.getBlock().getState();
        if (state instanceof Sign sign) {
            ShopObservation observation = parseSign(sign);
            if (observation != null) {
                shops.put(shopKey, observation);
                shopsByMaterial.computeIfAbsent(observation.material, ignored -> new HashMap<>()).put(shopKey, observation);
                dirty.add(observation.material);
            }
        }
        return dirty;
    }

    private ShopObservation parseSign(Sign sign) {
        if (!isValidChestShopSign(sign)) return null;

        int stackAmount;
        String itemLine;
        String priceLine;
        try {
            stackAmount = ((Number) invokeChestShopSignStatic("getQuantity", sign)).intValue();
            itemLine = String.valueOf(invokeChestShopSignStatic("getItem", sign));
            priceLine = String.valueOf(invokeChestShopSignStatic("getPrice", sign));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            // Fall back to the standard four-line ChestShop sign format.
            try {
                stackAmount = Integer.parseInt(clean(sign.getLine(1)));
            } catch (NumberFormatException badAmount) {
                return null;
            }
            itemLine = sign.getLine(3);
            priceLine = sign.getLine(2);
        }
        if (stackAmount <= 0) return null;

        String itemText = clean(itemLine).replace(' ', '_');
        Material material = Material.matchMaterial(itemText);
        if (material == null || !material.isItem() || material.isAir()) return null;

        Matcher matcher = BUY_PRICE.matcher(clean(priceLine));
        if (!matcher.find()) return null;
        String numeric = matcher.group(1).replaceAll("[£$€\\s]", "").replace(",", "");
        double totalPrice;
        try {
            totalPrice = Double.parseDouble(numeric);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (!Double.isFinite(totalPrice) || totalPrice <= 0) return null;

        // ChestShop's B price is the amount a customer pays to buy the listed quantity.
        double perItem = totalPrice / stackAmount;
        if (!Double.isFinite(perItem) || perItem <= 0) return null;
        return new ShopObservation(material, perItem, stackAmount);
    }

    private boolean isValidChestShopSign(Sign sign) {
        try {
            Class<?> api = Class.forName("com.Acrobot.ChestShop.Signs.ChestShopSign", true,
                    chestShopPlugin.getClass().getClassLoader());
            return Boolean.TRUE.equals(api.getMethod("isValid", Sign.class).invoke(null, sign));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            // If the ChestShop API cannot be queried, use conservative sign-line checks.
            String owner = clean(sign.getLine(0));
            return !owner.isEmpty() && BUY_PRICE.matcher(clean(sign.getLine(2))).find();
        }
    }

    private Object invokeChestShopSignStatic(String method, Sign sign) throws ReflectiveOperationException {
        Class<?> api = Class.forName("com.Acrobot.ChestShop.Signs.ChestShopSign", true,
                chestShopPlugin.getClass().getClassLoader());
        Method accessor = api.getMethod(method, Sign.class);
        return accessor.invoke(null, sign);
    }

    private String clean(String line) {
        return org.bukkit.ChatColor.stripColor(line == null ? "" : line).trim();
    }

    private String key(org.bukkit.Location location) {
        return location.getWorld().getUID() + ":" + location.getBlockX() + ":" + location.getBlockY() + ":" + location.getBlockZ();
    }

    int getShopCount() {
        return shops.size();
    }

    int getObservationCount(Material material) {
        Map<String, ShopObservation> observations = shopsByMaterial.get(material);
        return observations == null ? 0 : observations.size();
    }

    Double getMedianBuyPrice(Material material) {
        return getObservationCount(material) < 3 ? null : medianBuyPriceByMaterial.get(material);
    }

    private ShopObservation removeShop(String shopKey) {
        ShopObservation removed = shops.remove(shopKey);
        if (removed != null) {
            Map<String, ShopObservation> byMaterial = shopsByMaterial.get(removed.material);
            if (byMaterial != null) {
                byMaterial.remove(shopKey);
                if (byMaterial.isEmpty()) shopsByMaterial.remove(removed.material);
            }
        }
        return removed;
    }

    private void rebuildPriceCache(Material material) {
        List<Double> observations = new ArrayList<>();
        Map<String, ShopObservation> materialShops = shopsByMaterial.get(material);
        if (materialShops != null) for (ShopObservation shop : materialShops.values()) {
            if (shop.buyPricePerItem > 0 && Double.isFinite(shop.buyPricePerItem))
                observations.add(shop.buyPricePerItem);
        }
        if (observations.isEmpty()) {
            medianBuyPriceByMaterial.remove(material);
            return;
        }
        observations.sort(Double::compareTo);
        int middle = observations.size() / 2;
        double median = observations.size() % 2 == 1
                ? observations.get(middle)
                : (observations.get(middle - 1) + observations.get(middle)) / 2.0;
        medianBuyPriceByMaterial.put(material, median);
    }

    private void rebuildPriceCache() {
        medianBuyPriceByMaterial.clear();
        shopsByMaterial.keySet().forEach(this::rebuildPriceCache);
    }

    double adjustedPrice(Material material, double basePrice, double currentPrice) {
        Double median = getMedianBuyPrice(material);
        if (median == null || basePrice <= 0 || currentPrice <= 0) return currentPrice;

        // Require three independent shop observations and bound the external
        // influence so one unusual or manipulated shop cannot dominate pricing.
        double adjustmentFactor = (median * 0.85) / basePrice;
        adjustmentFactor = Math.max(0.50, Math.min(2.50, adjustmentFactor));
        double result = currentPrice * adjustmentFactor;
        return Double.isFinite(result) && result > 0 ? result : currentPrice;
    }

    private record ShopObservation(Material material, double buyPricePerItem, int stackAmount) { }
}
