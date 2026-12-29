package com.weejoe.automarket;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class NpcShopManager implements Listener {
    private static final String TITLE_PREFIX = ChatColor.DARK_GREEN + "Supply Trader";
    private static final long DEFAULT_INFLATION_WINDOW_MS = 10L * 60L * 1000L;
    private static final double MAX_PERSONAL_MULTIPLIER = 4.0;
    private final AutoMarketPlugin plugin;
    private final Economy economy;
    private final NamespacedKey npcKey;
    private final NamespacedKey materialKey;
    private final Map<UUID, Inventory> menus = new HashMap<>();
    private final Map<UUID, Map<Material, Profile>> profiles = new HashMap<>();
    private final File profileFile;

    private record Profile(double multiplier, long lastBuy, double windowValue, int windowQuantity, long windowStart, int round) {}

    // Keep each trader at or below the 18 available product slots in the shop GUI.
    // All stock is ordinary, unmodified vanilla material and is priced through the existing
    // AutoMarket/Vault pricing path, including the anti-arbitrage minimum sell margin.
    private static final Map<String, List<Material>> STOCK = Map.of(
        "lumber", List.of(
            Material.OAK_LOG, Material.SPRUCE_LOG, Material.BIRCH_LOG, Material.JUNGLE_LOG,
            Material.ACACIA_LOG, Material.DARK_OAK_LOG, Material.MANGROVE_LOG, Material.CHERRY_LOG,
            Material.OAK_SAPLING, Material.SPRUCE_SAPLING, Material.BIRCH_SAPLING, Material.JUNGLE_SAPLING,
            Material.ACACIA_SAPLING, Material.DARK_OAK_SAPLING, Material.MANGROVE_PROPAGULE,
            Material.CHERRY_SAPLING, Material.STICK, Material.CHARCOAL
        ),
        "miner", List.of(
            Material.COBBLESTONE, Material.STONE, Material.COAL, Material.RAW_IRON,
            Material.RAW_COPPER, Material.RAW_GOLD, Material.GRAVEL, Material.TORCH,
            Material.DEEPSLATE, Material.COBBLED_DEEPSLATE, Material.GRANITE, Material.DIORITE,
            Material.ANDESITE, Material.REDSTONE, Material.LAPIS_LAZULI, Material.QUARTZ,
            Material.OBSIDIAN, Material.GLOWSTONE_DUST
        ),
        "farmer", List.of(
            Material.WHEAT, Material.WHEAT_SEEDS, Material.CARROT, Material.POTATO,
            Material.BEETROOT, Material.BEETROOT_SEEDS, Material.SUGAR_CANE, Material.PUMPKIN_SEEDS,
            Material.PUMPKIN, Material.MELON_SLICE, Material.MELON_SEEDS, Material.COCOA_BEANS,
            Material.CACTUS, Material.BAMBOO, Material.SWEET_BERRIES, Material.EGG,
            Material.HAY_BLOCK, Material.BREAD
        ),
        "blacksmith", List.of(
            Material.IRON_INGOT, Material.IRON_NUGGET, Material.COPPER_INGOT, Material.GOLD_INGOT,
            Material.STONE_PICKAXE, Material.IRON_PICKAXE, Material.IRON_AXE, Material.IRON_SWORD,
            Material.SHIELD, Material.SHEARS, Material.FLINT_AND_STEEL, Material.CHAINMAIL_HELMET,
            Material.CHAINMAIL_CHESTPLATE, Material.CHAINMAIL_LEGGINGS, Material.CHAINMAIL_BOOTS,
            Material.ANVIL, Material.IRON_HOE, Material.IRON_SHOVEL
        ),
        "fisherman", List.of(
            Material.FISHING_ROD, Material.COD, Material.SALMON, Material.STRING,
            Material.BUCKET, Material.WATER_BUCKET, Material.PUFFERFISH, Material.TROPICAL_FISH,
            Material.KELP, Material.DRIED_KELP, Material.INK_SAC, Material.GLOW_INK_SAC,
            Material.NAUTILUS_SHELL, Material.PRISMARINE_SHARD, Material.PRISMARINE_CRYSTALS,
            Material.SEAGRASS, Material.LILY_PAD, Material.SPONGE
        )
    );

    public NpcShopManager(AutoMarketPlugin plugin, Economy economy) {
        this.plugin = plugin;
        this.economy = economy;
        npcKey = new NamespacedKey(plugin, "supply_npc");
        materialKey = new NamespacedKey(plugin, "supply_material");
        profileFile = new File(plugin.getDataFolder(), "npc-buying-profiles.yml");
        loadProfiles();
        // Keep the displayed per-item cooldown countdown current while a trader menu is open.
        Bukkit.getScheduler().runTaskTimer(plugin, this::refreshOpenMenus, 20L, 20L);
    }

    public boolean handleCommand(org.bukkit.command.CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.YELLOW + "Usage: /automarket villager <lumber|miner|farmer|blacksmith|fisherman|remove>");
            return true;
        }
        if (!sender.hasPermission("automarket.admin")) {
            sender.sendMessage(ChatColor.RED + "No permission.");
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Run this command in-game.");
            return true;
        }
        String type = args[1].toLowerCase(Locale.ROOT);
        if (type.equals("remove")) {
            Villager nearest = null;
            double bestDistance = 25.0;
            for (Entity entity : player.getNearbyEntities(5, 5, 5)) {
                if (!(entity instanceof Villager villager)
                        || !villager.getPersistentDataContainer().has(npcKey, PersistentDataType.STRING)) continue;
                double distance = villager.getLocation().distanceSquared(player.getLocation());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    nearest = villager;
                }
            }
            if (nearest == null) player.sendMessage(ChatColor.YELLOW + "No AutoMarket supply trader within five blocks.");
            else {
                nearest.remove();
                player.sendMessage(ChatColor.GREEN + "AutoMarket supply trader removed.");
            }
            return true;
        }
        if (!STOCK.containsKey(type)) {
            sender.sendMessage(ChatColor.YELLOW + "Types: lumber, miner, farmer, blacksmith, fisherman, remove");
            return true;
        }
        // Use the player's exact position and view rotation; do not silently report success
        // if Bukkit/Paper rejects the spawn.
        org.bukkit.Location spawnLocation = player.getLocation().clone();
        try {
            Villager villager = player.getWorld().spawn(spawnLocation, Villager.class,
                    CreatureSpawnEvent.SpawnReason.CUSTOM, false, spawned -> {
                spawned.setRotation(spawnLocation.getYaw(), spawnLocation.getPitch());
                spawned.setAI(false);
                spawned.setAware(false);
                spawned.setGravity(false);
                spawned.setInvulnerable(true);
                spawned.setSilent(true);
                spawned.setCollidable(false);
                spawned.setPersistent(true);
                spawned.setProfession(profession(type));
                spawned.setCustomName(ChatColor.GREEN + title(type) + ChatColor.YELLOW + " Supply Trader");
                spawned.setCustomNameVisible(true);
                spawned.getPersistentDataContainer().set(npcKey, PersistentDataType.STRING, type);
            });
            if (villager == null || !villager.isValid() || villager.isDead()) {
                player.sendMessage(ChatColor.RED + "AutoMarket could not create the trader. Check the server console.");
                plugin.getLogger().warning("NPC spawn failed for " + player.getName() + " at "
                        + spawnLocation.getWorld().getName() + " "
                        + spawnLocation.getX() + "," + spawnLocation.getY() + "," + spawnLocation.getZ());
                return true;
            }
            player.sendMessage(ChatColor.GREEN + "Spawned " + title(type) + " supply trader at your exact location, facing your direction.");
            plugin.getLogger().info("Spawned AutoMarket " + type + " trader for " + player.getName()
                    + " at " + spawnLocation.getWorld().getName() + " "
                    + spawnLocation.getX() + "," + spawnLocation.getY() + "," + spawnLocation.getZ()
                    + " yaw=" + spawnLocation.getYaw());
        } catch (RuntimeException ex) {
            player.sendMessage(ChatColor.RED + "AutoMarket failed to spawn the trader. Check the server console.");
            plugin.getLogger().log(java.util.logging.Level.SEVERE,
                    "Failed to spawn AutoMarket " + type + " trader for " + player.getName(), ex);
        }
        return true;
    }

    // WorldGuard may cancel a plugin-created villager in a protected region.
    // Only uncancel the CUSTOM spawn of our own tagged trader after protection plugins
    // have checked it; natural mob spawns and unrelated entities remain protected.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onTaggedTraderSpawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.CUSTOM) return;
        if (!(event.getEntity() instanceof Villager villager)) return;
        if (!villager.getPersistentDataContainer().has(npcKey, PersistentDataType.STRING)) return;
        if (event.isCancelled()) {
            event.setCancelled(false);
            plugin.getLogger().info("Allowed tagged AutoMarket trader spawn in protected region; natural mob spawning remains unchanged.");
        }
    }

    @EventHandler
    public void onNpcClick(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof Villager villager)) return;
        String type = villager.getPersistentDataContainer().get(npcKey, PersistentDataType.STRING);
        if (type == null || !STOCK.containsKey(type)) return;
        event.setCancelled(true);
        if (event.getHand() == org.bukkit.inventory.EquipmentSlot.HAND) {
            if (!event.getPlayer().hasPermission("automarket.use")) {
                event.getPlayer().sendMessage(ChatColor.RED + "You do not have permission to use supply traders.");
                return;
            }
            openShop(event.getPlayer(), type);
        }
    }

    @EventHandler
    public void onNpcDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Villager villager
                && villager.getPersistentDataContainer().has(npcKey, PersistentDataType.STRING)) {
            event.setCancelled(true);
        }
    }

    private void openShop(Player player, String type) {
        String menuTitle = ChatColor.DARK_GRAY + "✦ " + ChatColor.GREEN
                + title(type).toUpperCase(Locale.ROOT) + ChatColor.YELLOW + " SUPPLIES "
                + ChatColor.DARK_GRAY + "✦";
        Inventory inventory = Bukkit.createInventory(player, 36, menuTitle);

        ItemStack topFiller = menuDecoration(Material.GREEN_STAINED_GLASS_PANE, ChatColor.DARK_GREEN + " ");
        ItemStack bottomFiller = menuDecoration(Material.GRAY_STAINED_GLASS_PANE, ChatColor.DARK_GRAY + " ");
        for (int slot = 0; slot < 9; slot++) inventory.setItem(slot, topFiller.clone());
        for (int slot = 27; slot < 36; slot++) inventory.setItem(slot, bottomFiller.clone());

        ItemStack header = menuDecoration(Material.EMERALD, ChatColor.GREEN + "Supply Trader");
        ItemMeta headerMeta = header.getItemMeta();
        headerMeta.setLore(List.of(
                ChatColor.GRAY + "Browse this trader's supplies",
                ChatColor.YELLOW + "Click an item to buy 1",
                ChatColor.AQUA + "Shift-click to buy a stack"
        ));
        header.setItemMeta(headerMeta);
        inventory.setItem(4, header);

        ItemStack footer = menuDecoration(Material.BOOK, ChatColor.GOLD + "Trader Information");
        ItemMeta footerMeta = footer.getItemMeta();
        footerMeta.setLore(List.of(
                ChatColor.GRAY + "Prices are personal to you",
                ChatColor.GRAY + "Buying raises your price temporarily",
                ChatColor.DARK_GRAY + "Prices cool down over time"
        ));
        footer.setItemMeta(footerMeta);
        inventory.setItem(31, footer);

        List<Material> stock = STOCK.get(type);
        int firstSlot = 9 + Math.max(0, (18 - stock.size()) / 2);
        for (int index = 0; index < stock.size(); index++) {
            Material material = stock.get(index);
            ItemStack display = new ItemStack(material);
            ItemMeta meta = display.getItemMeta();
            meta.setDisplayName(ChatColor.YELLOW + pretty(material));
            meta.setLore(itemLore(player, material));
            meta.getPersistentDataContainer().set(materialKey, PersistentDataType.STRING, material.name());
            display.setItemMeta(meta);
            inventory.setItem(firstSlot + index, display);
        }
        menus.put(player.getUniqueId(), inventory);
        player.openInventory(inventory);
    }

    private ItemStack menuDecoration(Material material, String name) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        item.setItemMeta(meta);
        return item;
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory menu = menus.get(player.getUniqueId());
        if (menu == null || event.getView().getTopInventory() != menu) return;
        event.setCancelled(true);
        if (!player.hasPermission("automarket.use")) {
            player.sendMessage(ChatColor.RED + "You do not have permission to use supply traders.");
            player.closeInventory();
            return;
        }
        if (event.getClickedInventory() != menu || event.getCurrentItem() == null
                || !event.getCurrentItem().hasItemMeta()) return;
        String materialName = event.getCurrentItem().getItemMeta()
                .getPersistentDataContainer().get(materialKey, PersistentDataType.STRING);
        if (materialName == null) return;
        Material material = Material.matchMaterial(materialName);
        if (material == null || !menuStockContains(menu, material)) return;
        int quantity = event.isShiftClick() ? Math.min(64, material.getMaxStackSize()) : 1;
        buy(player, material, quantity);
        refreshItemPrice(player, menu, event.getSlot(), material);
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent event) {
        if (menus.get(event.getWhoClicked().getUniqueId()) == event.getView().getTopInventory()) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onMenuClose(InventoryCloseEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        if (menus.get(playerId) == event.getInventory()) menus.remove(playerId);
    }

    private boolean menuStockContains(Inventory menu, Material material) {
        for (ItemStack item : menu.getContents()) {
            if (item == null || !item.hasItemMeta()) continue;
            String name = item.getItemMeta().getPersistentDataContainer().get(materialKey, PersistentDataType.STRING);
            if (material.name().equals(name)) return true;
        }
        return false;
    }

    private void refreshItemPrice(Player player, Inventory menu, int slot, Material material) {
        ItemStack item = menu.getItem(slot);
        if (item == null || !item.hasItemMeta()) return;
        ItemMeta meta = item.getItemMeta();
        meta.setLore(itemLore(player, material));
        item.setItemMeta(meta);
        menu.setItem(slot, item);
    }

    private List<String> itemLore(Player player, Material material) {
        return itemLore(player, material, System.currentTimeMillis());
    }

    private String cooldownText(Profile profile, long now) {
        if (profile.lastBuy() <= 0) return "Ready";
        long elapsed = Math.max(0L, now - profile.lastBuy());
        long remaining = cooldownDuration(profile.round()) - elapsed;
        if (remaining <= 0) return "Ready";
        long totalSeconds = (remaining + 999L) / 1000L;
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }

    private void refreshOpenMenus() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Inventory> entry : menus.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            Inventory menu = entry.getValue();
            if (player == null || !player.isOnline() || player.getOpenInventory().getTopInventory() != menu) continue;
            for (int slot = 0; slot < menu.getSize(); slot++) {
                ItemStack item = menu.getItem(slot);
                if (item == null || !item.hasItemMeta()) continue;
                String materialName = item.getItemMeta().getPersistentDataContainer()
                        .get(materialKey, PersistentDataType.STRING);
                if (materialName == null) continue;
                Material material = Material.matchMaterial(materialName);
                if (material == null) continue;
                ItemMeta meta = item.getItemMeta();
                meta.setLore(itemLore(player, material, now));
                item.setItemMeta(meta);
            }
        }
    }

    private List<String> itemLore(Player player, Material material, long now) {
        return List.of(
            ChatColor.GRAY + "Price: " + economy.format(unitPrice(player.getUniqueId(), material)) + " each",
            ChatColor.GREEN + "Click to buy 1",
            ChatColor.AQUA + "Shift-click to buy up to 64",
            ChatColor.DARK_GRAY + "Cooldown - " + cooldownText(profile(player.getUniqueId(), material), now)
        );
    }

    private void buy(Player player, Material material, int requested) {
        double sellPrice = plugin.currentSellPrice(material);
        if (sellPrice <= 0 || requested <= 0) {
            player.sendMessage(ChatColor.RED + "That item is not available from this trader.");
            return;
        }
        int deliverable = inventoryCapacity(player, material, requested);
        if (deliverable <= 0) {
            player.sendMessage(ChatColor.RED + "Your inventory is full.");
            return;
        }
        double total = unitPrice(player.getUniqueId(), material) * deliverable;
        if (!Double.isFinite(total) || total <= 0) return;
        double charged = total;
        if (!economy.has(player, total)) {
            player.sendMessage(ChatColor.RED + "You need " + economy.format(total) + " to buy " + deliverable + ".");
            return;
        }
        var response = economy.withdrawPlayer(player, total);
        if (response == null || !response.transactionSuccess()) {
            player.sendMessage(ChatColor.RED + "Payment failed; no purchase was made.");
            return;
        }
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(new ItemStack(material, deliverable));
        if (!leftovers.isEmpty()) {
            // Capacity was checked immediately before payment; if another plugin intervened, refund undelivered units.
            int delivered = deliverable;
            for (ItemStack leftover : leftovers.values()) delivered -= leftover.getAmount();
            double refund = total * (deliverable - delivered) / deliverable;
            if (refund > 0) {
                var refundResponse = economy.depositPlayer(player, refund);
                if (refundResponse != null && refundResponse.transactionSuccess()) charged -= refund;
                else plugin.getLogger().severe("NPC shop refund failed for " + player.getUniqueId() + " (" + material + ").");
            }
            deliverable = delivered;
        }
        if (deliverable > 0) {
            increaseProfile(player.getUniqueId(), material, deliverable);
            saveProfiles();
            player.sendMessage(ChatColor.GREEN + "Bought " + deliverable + " " + pretty(material)
                    + " for " + economy.format(charged) + ".");
        }
    }

    private int inventoryCapacity(Player player, Material material, int requested) {
        int capacity = 0;
        int maxStack = material.getMaxStackSize();
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir()) capacity += maxStack;
            else if (stack.getType() == material && stack.getAmount() < maxStack) capacity += maxStack - stack.getAmount();
            if (capacity >= requested) return requested;
        }
        return Math.min(requested, capacity);
    }

    private double unitPrice(UUID playerId, Material material) {
        double sellPrice = plugin.currentSellPrice(material);
        if (sellPrice <= 0) return 0;
        double base = baseUnitPrice(material);
        double configuredMargin = plugin.getConfig().getDouble("npc-shop.minimum-sell-margin", 1.15);
        double minimumMargin = Double.isFinite(configuredMargin) ? Math.max(1.0, Math.min(100.0, configuredMargin)) : 1.15;
        Profile profile = profile(playerId, material);
        double price = Math.max(sellPrice * minimumMargin, base * cooledMultiplier(profile, System.currentTimeMillis()));
        return Double.isFinite(price) && price > 0 ? price : 0.0;
    }

    private void increaseProfile(UUID playerId, Material material, int amount) {
        long now = System.currentTimeMillis();
        Profile old = profile(playerId, material);
        long windowMs = Math.max(60_000L, plugin.getConfig().getLong("npc-shop.inflation.window-seconds", 600L) * 1000L);
        boolean expiredWindow = old.windowStart() <= 0 || now - old.windowStart() >= windowMs;
        double windowValue = expiredWindow ? 0.0 : old.windowValue();
        int windowQuantity = expiredWindow ? 0 : old.windowQuantity();
        long windowStart = expiredWindow ? now : old.windowStart();
        windowValue += Math.max(0.0, baseUnitPrice(material)) * amount;
        windowQuantity += amount;

        double thresholdValue = Math.max(0.01, plugin.getConfig().getDouble("npc-shop.inflation.threshold-value", 64.0));
        int minimumQuantity = Math.max(2, plugin.getConfig().getInt("npc-shop.inflation.minimum-quantity", 2));
        double multiplier = old.multiplier();
        long lastBuy = old.lastBuy();
        int round = old.round();

        // Both thresholds must be met: a single item can never trigger inflation.
        if (windowQuantity >= minimumQuantity && windowValue >= thresholdValue) {
            round = Math.min(5, round + 1);
            multiplier = Math.min(MAX_PERSONAL_MULTIPLIER, 1.0 + (0.50 * round));
            lastBuy = now;
            windowValue = 0.0;
            windowQuantity = 0;
            windowStart = now;
        }
        profiles.computeIfAbsent(playerId, ignored -> new EnumMap<>(Material.class))
            .put(material, new Profile(multiplier, lastBuy, windowValue, windowQuantity, windowStart, round));
    }

    private long cooldownDuration(int round) {
        long minutes = switch (Math.max(1, Math.min(5, round))) {
            case 1 -> 2L;
            case 2 -> 5L;
            case 3 -> 10L;
            case 4 -> 15L;
            default -> 20L;
        };
        return minutes * 60L * 1000L;
    }

    private double baseUnitPrice(Material material) {
        double sellPrice = plugin.currentSellPrice(material);
        if (sellPrice <= 0) return 0.0;
        double catalogueBuy = plugin.currentBuyPrice(material);
        double baseMultiplier = plugin.getConfig().getDouble("npc-shop.base-price-multiplier", 2.0);
        if (!Double.isFinite(baseMultiplier) || baseMultiplier <= 0) baseMultiplier = 2.0;
        double fallbackBase = sellPrice * baseMultiplier;
        if (!Double.isFinite(fallbackBase) || fallbackBase <= 0) fallbackBase = sellPrice * 2.0;
        double defaultBase = catalogueBuy > 0 ? catalogueBuy : fallbackBase;
        double configuredBase = plugin.getConfig().getDouble("npc-shop.prices." + material.name(), defaultBase);
        return configuredBase > 0 && Double.isFinite(configuredBase) ? configuredBase : defaultBase;
    }

    private double cooledMultiplier(Profile profile, long now) {
        if (profile.lastBuy() <= 0) return 1.0;
        long elapsed = Math.max(0L, now - profile.lastBuy());
        long duration = cooldownDuration(profile.round());
        if (elapsed >= duration) return 1.0;
        double fractionRemaining = 1.0 - elapsed / (double) duration;
        return 1.0 + (profile.multiplier() - 1.0) * fractionRemaining;
    }

    private Profile profile(UUID playerId, Material material) {
        return profiles.getOrDefault(playerId, Map.of()).getOrDefault(material, new Profile(1.0, 0L, 0.0, 0, 0L, 0));
    }

    public void saveProfiles() {
        YamlConfiguration yaml = new YamlConfiguration();
        profiles.forEach((uuid, items) -> items.forEach((material, profile) -> {
            String path = uuid + "." + material.name();
            yaml.set(path + ".multiplier", profile.multiplier());
            yaml.set(path + ".last-buy", profile.lastBuy());
            yaml.set(path + ".window-value", profile.windowValue());
            yaml.set(path + ".window-quantity", profile.windowQuantity());
            yaml.set(path + ".window-start", profile.windowStart());
            yaml.set(path + ".round", profile.round());
        }));
        try {
            if (!plugin.getDataFolder().exists()) plugin.getDataFolder().mkdirs();
            yaml.save(profileFile);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save NPC buying profiles: " + ex.getMessage());
        }
    }

    private void loadProfiles() {
        if (!profileFile.exists()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(profileFile);
        for (String uuidText : yaml.getKeys(false)) {
            UUID uuid;
            try { uuid = UUID.fromString(uuidText); } catch (IllegalArgumentException ignored) { continue; }
            var section = yaml.getConfigurationSection(uuidText);
            if (section == null) continue;
            Map<Material, Profile> map = new EnumMap<>(Material.class);
            for (String materialName : section.getKeys(false)) {
                Material material = Material.matchMaterial(materialName);
                if (material == null) continue;
                double multiplier = section.getDouble(materialName + ".multiplier", 1.0);
                if (!Double.isFinite(multiplier) || multiplier < 1.0) multiplier = 1.0;
                long lastBuy = Math.max(0L, section.getLong(materialName + ".last-buy", 0L));
                double windowValue = Math.max(0.0, yaml.getDouble(uuidText + "." + materialName + ".window-value", 0.0));
                int windowQuantity = Math.max(0, yaml.getInt(uuidText + "." + materialName + ".window-quantity", 0));
                long windowStart = Math.max(0L, yaml.getLong(uuidText + "." + materialName + ".window-start", 0L));
                int round = Math.max(0, Math.min(5, yaml.getInt(uuidText + "." + materialName + ".round", 0)));
                map.put(material, new Profile(Math.min(MAX_PERSONAL_MULTIPLIER, multiplier), lastBuy, windowValue, windowQuantity, windowStart, round));
            }
            profiles.put(uuid, map);
        }
    }

    private Villager.Profession profession(String type) {
        return switch (type) {
            case "miner", "blacksmith" -> Villager.Profession.WEAPONSMITH;
            case "farmer" -> Villager.Profession.FARMER;
            case "fisherman" -> Villager.Profession.FISHERMAN;
            default -> Villager.Profession.NONE;
        };
    }

    private String title(String type) {
        return switch (type) {
            case "lumber" -> "Lumberjack";
            case "miner" -> "Miner";
            case "farmer" -> "Farmer";
            case "blacksmith" -> "Blacksmith";
            case "fisherman" -> "Fisherman";
            default -> type;
        };
    }

    private String pretty(Material material) {
        String name = material.name().toLowerCase(Locale.ROOT).replace('_', ' ');
        return name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
    }
}
