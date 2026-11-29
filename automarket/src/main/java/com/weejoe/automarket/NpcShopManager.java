package com.weejoe.automarket;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class NpcShopManager implements Listener {
    private static final String TITLE = ChatColor.DARK_GREEN + "FishyMC Supply Traders";
    private static final long RESET_AFTER_MS = 60L * 60L * 1000L;
    private static final double COOLDOWN_PER_MINUTE = 0.05;
    private static final double MAX_PERSONAL_MULTIPLIER = 4.0;
    private final AutoMarketPlugin plugin;
    private final Economy economy;
    private final NamespacedKey npcKey;
    private final NamespacedKey materialKey;
    private final Map<UUID, Inventory> menus = new HashMap<>();
    private final Map<UUID, Map<Material, Profile>> profiles = new HashMap<>();
    private final File profileFile;

    private record Profile(double multiplier, long lastBuy) {}

    private static final Map<String, List<Material>> STOCK = Map.of(
        "lumber", List.of(Material.OAK_LOG, Material.SPRUCE_LOG, Material.BIRCH_LOG, Material.JUNGLE_LOG,
            Material.ACACIA_LOG, Material.DARK_OAK_LOG, Material.MANGROVE_LOG, Material.CHERRY_LOG,
            Material.OAK_SAPLING, Material.SPRUCE_SAPLING, Material.BIRCH_SAPLING, Material.STICK),
        "miner", List.of(Material.COBBLESTONE, Material.STONE, Material.COAL, Material.RAW_IRON,
            Material.RAW_COPPER, Material.RAW_GOLD, Material.GRAVEL, Material.TORCH),
        "farmer", List.of(Material.WHEAT, Material.WHEAT_SEEDS, Material.CARROT, Material.POTATO,
            Material.BEETROOT, Material.BEETROOT_SEEDS, Material.SUGAR_CANE, Material.PUMPKIN_SEEDS),
        "blacksmith", List.of(Material.IRON_INGOT, Material.IRON_NUGGET, Material.COPPER_INGOT,
            Material.GOLD_INGOT, Material.STONE_PICKAXE, Material.IRON_PICKAXE, Material.IRON_AXE),
        "fisherman", List.of(Material.FISHING_ROD, Material.COD, Material.SALMON,
            Material.STRING, Material.BUCKET, Material.WATER_BUCKET)
    );

    public NpcShopManager(AutoMarketPlugin plugin, Economy economy) {
        this.plugin = plugin;
        this.economy = economy;
        npcKey = new NamespacedKey(plugin, "supply_npc");
        materialKey = new NamespacedKey(plugin, "supply_material");
        profileFile = new File(plugin.getDataFolder(), "npc-buying-profiles.yml");
        loadProfiles();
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
            Entity nearest = null;
            double best = 5.0 * 5.0;
            for (Entity entity : player.getNearbyEntities(5, 5, 5)) {
                if (!(entity instanceof Villager) || !entity.getPersistentDataContainer().has(npcKey, PersistentDataType.STRING)) continue;
                double distance = entity.getLocation().distanceSquared(player.getLocation());
                if (distance < best) { best = distance; nearest = entity; }
            }
            if (nearest == null) player.sendMessage(ChatColor.YELLOW + "No AutoMarket supply villager nearby.");
            else { nearest.remove(); player.sendMessage(ChatColor.GREEN + "Supply villager removed."); }
            return true;
        }
        if (!STOCK.containsKey(type)) {
            sender.sendMessage(ChatColor.YELLOW + "Types: lumber, miner, farmer, blacksmith, fisherman, remove");
            return true;
        }
        Villager villager = player.getWorld().spawn(player.getLocation(), Villager.class);
        villager.setAI(false);
        villager.setGravity(false);
        villager.setInvulnerable(true);
        villager.setSilent(true);
        villager.setCollidable(false);
        villager.setPersistent(true);
        villager.setProfession(profession(type));
        villager.setCustomName(ChatColor.GREEN + title(type) + ChatColor.YELLOW + " Supply Trader");
        villager.setCustomNameVisible(true);
        villager.getPersistentDataContainer().set(npcKey, PersistentDataType.STRING, type);
        player.sendMessage(ChatColor.GREEN + "Spawned a static " + title(type) + " supply trader.");
        return true;
    }

    @EventHandler public void onNpcClick(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof Villager villager)) return;
        String type = villager.getPersistentDataContainer().get(npcKey, PersistentDataType.STRING);
        if (type == null) return;
        event.setCancelled(true);
        if (event.getHand() == org.bukkit.inventory.EquipmentSlot.HAND) openShop(event.getPlayer(), type);
    }

    @EventHandler public void onNpcDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Villager villager
                && villager.getPersistentDataContainer().has(npcKey, PersistentDataType.STRING)) event.setCancelled(true);
    }

    private void openShop(Player player, String type) {
        Inventory inventory = Bukkit.createInventory(player, 27, TITLE + ChatColor.GRAY + " - " + title(type));
        List<Material> stock = STOCK.getOrDefault(type, List.of());
        for (int i = 0; i < Math.min(stock.size(), 27); i++) {
            Material material = stock.get(i);
            ItemStack display = new ItemStack(material);
            ItemMeta meta = display.getItemMeta();
            meta.setDisplayName(ChatColor.YELLOW + pretty(material));
            double unit = unitPrice(player.getUniqueId(), material);
            meta.setLore(List.of(ChatColor.GRAY + "Price: " + economy.format(unit) + " each",
                ChatColor.GREEN + "Click to buy 1",
                ChatColor.AQUA + "Shift-click to buy a stack",
                ChatColor.DARK_GRAY + "Your price cools down after buying"));
            meta.getPersistentDataContainer().set(materialKey, PersistentDataType.STRING, material.name());
            display.setItemMeta(meta);
            inventory.setItem(i, display);
        }
        menus.put(player.getUniqueId(), inventory);
        player.openInventory(inventory);
    }

    @EventHandler public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory menu = menus.get(player.getUniqueId());
        if (menu == null || event.getView().getTopInventory() != menu) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != menu || event.getCurrentItem() == null || !event.getCurrentItem().hasItemMeta()) return;
        String materialName = event.getCurrentItem().getItemMeta().getPersistentDataContainer().get(materialKey, PersistentDataType.STRING);
        if (materialName == null) return;
        Material material = Material.matchMaterial(materialName);
        if (material == null) return;
        int quantity = event.isShiftClick() ? Math.min(64, material.getMaxStackSize()) : 1;
        buy(player, material, quantity);
        // Refresh the displayed personalized price without changing the open menu.
        ItemStack refreshed = event.getCurrentItem().clone();
        ItemMeta meta = refreshed.getItemMeta();
        meta.setLore(List.of(ChatColor.GRAY + "Price: " + economy.format(unitPrice(player.getUniqueId(), material)) + " each",
            ChatColor.GREEN + "Click to buy 1", ChatColor.AQUA + "Shift-click to buy a stack",
            ChatColor.DARK_GRAY + "Your price cools down after buying"));
        refreshed.setItemMeta(meta);
        menu.setItem(event.getSlot(), refreshed);
    }

    private void buy(Player player, Material material, int quantity) {
        if (quantity < 1 || plugin.currentSellPrice(material) <= 0) return;
        double total = unitPrice(player.getUniqueId(), material) * quantity;
        if (!Double.isFinite(total) || total <= 0) return;
        if (!economy.has(player, total)) {
            player.sendMessage(ChatColor.RED + "You need " + economy.format(total) + " to buy that.");
            return;
        }
        var response = economy.withdrawPlayer(player, total);
        if (response == null || !response.transactionSuccess()) {
            player.sendMessage(ChatColor.RED + "Payment failed; no purchase was made.");
            return;
        }
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(new ItemStack(material, quantity));
        int delivered = quantity;
        for (ItemStack item : leftover.values()) delivered -= item.getAmount();
        double refund = total * (quantity - delivered) / quantity;
        if (refund > 0) economy.depositPlayer(player, refund);
        double charged = total - refund;
        if (delivered > 0) {
            increaseProfile(player.getUniqueId(), material, delivered);
            saveProfiles();
        }
        player.sendMessage(ChatColor.GREEN + "Bought " + delivered + " " + pretty(material) + " for " + economy.format(charged) + ".");
    }

    private double unitPrice(UUID playerId, Material material) {
        double sellPrice = plugin.currentSellPrice(material);
        if (sellPrice <= 0) return 0;
        double normal = sellPrice * 2.0;
        Profile profile = profile(playerId, material);
        double personal = cooledMultiplier(profile, System.currentTimeMillis());
        return Math.max(sellPrice * 1.15, normal * personal);
    }

    private void increaseProfile(UUID playerId, Material material, int amount) {
        Profile old = profile(playerId, material);
        double cooled = cooledMultiplier(old, System.currentTimeMillis());
        double added = Math.log1p(amount) * 0.12;
        profiles.computeIfAbsent(playerId, ignored -> new EnumMap<>(Material.class))
            .put(material, new Profile(Math.min(MAX_PERSONAL_MULTIPLIER, cooled + added), System.currentTimeMillis()));
    }

    private double cooledMultiplier(Profile profile, long now) {
        long elapsed = Math.max(0L, now - profile.lastBuy());
        if (elapsed >= RESET_AFTER_MS) return 1.0;
        double minutes = elapsed / 60000.0;
        return Math.max(1.0, profile.multiplier() - minutes * COOLDOWN_PER_MINUTE);
    }

    private Profile profile(UUID playerId, Material material) {
        return profiles.getOrDefault(playerId, Map.of()).getOrDefault(material, new Profile(1.0, 0L));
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
                long lastBuy = section.getLong(materialName + ".last-buy", 0L);
                map.put(material, new Profile(Math.max(1.0, Math.min(MAX_PERSONAL_MULTIPLIER, multiplier)), lastBuy));
            }
            profiles.put(uuid, map);
        }
    }

    private void saveProfiles() {
        YamlConfiguration yaml = new YamlConfiguration();
        profiles.forEach((uuid, items) -> items.forEach((material, profile) -> {
            String path = uuid + "." + material.name();
            yaml.set(path + ".multiplier", profile.multiplier());
            yaml.set(path + ".last-buy", profile.lastBuy());
        }));
        try { yaml.save(profileFile); }
        catch (IOException ex) { plugin.getLogger().warning("Could not save NPC buying profiles: " + ex.getMessage()); }
    }

    private Villager.Profession profession(String type) {
        return switch (type) {
            case "lumber" -> Villager.Profession.NONE;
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
        return material.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
