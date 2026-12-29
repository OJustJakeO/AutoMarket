package com.weejoe.automarket;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.block.ShulkerBox;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

public final class AutoMarketPlugin extends JavaPlugin implements Listener, TabCompleter {
    private static final int SELL_SLOT = 48, CANCEL_SLOT = 50;
    private static final int MARKET_MIN_SLOTS = 45;
    private static final double MIN_MULTIPLIER = 0.10, MAX_MULTIPLIER = 2.50;
    private static final long RECOVERY_INTERVAL_TICKS = 20L * 60L * 5L;
    private static final double RECOVERY_STEP = 0.015;
    private PriceCatalog priceCatalog;
    private Economy economy;
    private DiscordWebhook discord;
    private AutoMarketDiscordBot discordBot;
    private PhoenixCratesMarket phoenixMarket;
    private ChestShopMarket chestShopMarket;
    private NamespacedKey controlKey, chestKey, hologramKey;
    private final Map<UUID, Inventory> sessions = new HashMap<>();
    private final Set<UUID> processing = new HashSet<>();
    private final Map<Material, Double> market = new EnumMap<>(Material.class);
    private Location marketChest;
    private boolean chestLocationUnresolved;
    private boolean marketLoaded;
    private boolean chestLoaded;
    private org.bukkit.scheduler.BukkitTask marketSaveTask;
    private final List<UUID> hologramIds = new ArrayList<>();
    private boolean marketFrozen;
    private NpcShopManager npcShop;
    private final Object transactionWriteLock = new Object();
    private static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter.ofPattern("dd MMM HH:mm").withZone(ZoneId.systemDefault());

    @Override public void onEnable() {
        saveDefaultConfig();
        priceCatalog = PriceCatalog.load(this);
        getConfig().addDefault("discord.enabled", false);
        getConfig().addDefault("discord.webhook-url", "");
        getConfig().addDefault("discord.price-alert-percent", 5.0);
        getConfig().addDefault("discord.bot.enabled", false);
        getConfig().addDefault("discord.bot.token", "");
        getConfig().addDefault("discord.bot.guild-id", "");
        getConfig().addDefault("discord.bot.big-sales-channel-id", "1391099980546052156");
        getConfig().addDefault("discord.bot.logs-channel-id", "1576243513035726919");
        getConfig().addDefault("discord.bot.big-sale-threshold", 100000.0);
        getConfig().addDefault("market.min-multiplier", MIN_MULTIPLIER);
        getConfig().addDefault("market.max-multiplier", MAX_MULTIPLIER);
        getConfig().addDefault("market.frozen", false);
        getConfig().addDefault("npc-shop.base-price-multiplier", 2.0);
        getConfig().addDefault("npc-shop.minimum-sell-margin", 1.15);
        Map<String, Double> npcPrices = Map.ofEntries(
            Map.entry("OAK_LOG", 2.0), Map.entry("SPRUCE_LOG", 2.0), Map.entry("BIRCH_LOG", 2.0),
            Map.entry("JUNGLE_LOG", 2.0), Map.entry("ACACIA_LOG", 2.0), Map.entry("DARK_OAK_LOG", 2.0),
            Map.entry("MANGROVE_LOG", 2.0), Map.entry("CHERRY_LOG", 2.0), Map.entry("OAK_SAPLING", 1.0),
            Map.entry("SPRUCE_SAPLING", 1.0), Map.entry("BIRCH_SAPLING", 1.0), Map.entry("STICK", 0.15),
            Map.entry("COBBLESTONE", 0.5), Map.entry("STONE", 0.8), Map.entry("COAL", 3.0),
            Map.entry("RAW_IRON", 7.0), Map.entry("RAW_COPPER", 2.0), Map.entry("RAW_GOLD", 10.0),
            Map.entry("GRAVEL", 0.3), Map.entry("TORCH", 0.5), Map.entry("WHEAT", 1.0),
            Map.entry("WHEAT_SEEDS", 0.25), Map.entry("CARROT", 1.0), Map.entry("POTATO", 1.0),
            Map.entry("BEETROOT", 0.8), Map.entry("BEETROOT_SEEDS", 0.25), Map.entry("SUGAR_CANE", 1.2),
            Map.entry("PUMPKIN_SEEDS", 0.25), Map.entry("IRON_INGOT", 12.0), Map.entry("IRON_NUGGET", 1.3),
            Map.entry("COPPER_INGOT", 3.0), Map.entry("GOLD_INGOT", 20.0), Map.entry("STONE_PICKAXE", 4.0),
            Map.entry("IRON_PICKAXE", 24.0), Map.entry("IRON_AXE", 20.0), Map.entry("FISHING_ROD", 8.0),
            Map.entry("COD", 3.0), Map.entry("SALMON", 4.0), Map.entry("STRING", 1.5),
            Map.entry("BUCKET", 6.0), Map.entry("WATER_BUCKET", 7.0)
        );
        npcPrices.forEach((material, price) -> getConfig().addDefault("npc-shop.prices." + material, price));
        getConfig().options().copyDefaults(true);
        saveConfig();
        if (getConfig().getBoolean("updater.enabled", true)) {
            new AutoMarketUpdater(this).checkForUpdates();
        }
        discord = new DiscordWebhook(this);
        controlKey = new NamespacedKey(this, "control");
        chestKey = new NamespacedKey(this, "market_chest");
        hologramKey = new NamespacedKey(this, "market_hologram");
        if (!setupEconomy()) {
            getLogger().severe("Vault economy provider not found. AutoMarket disabled.");
            Bukkit.getPluginManager().disablePlugin(this); return;
        }
        loadMarket(); loadChest();
        marketFrozen = getConfig().getBoolean("market.frozen", false);
        Bukkit.getPluginManager().registerEvents(this, this);
        if (getCommand("automarket") != null) getCommand("automarket").setTabCompleter(this);
        npcShop = new NpcShopManager(this, economy);
        Bukkit.getPluginManager().registerEvents(npcShop, this);
        if (Bukkit.getPluginManager().getPlugin("PhoenixCrates") != null) {
            phoenixMarket = new PhoenixCratesMarket(this);
            phoenixMarket.refresh();
            // Refresh crate reward fingerprints every five minutes; /automarket reload refreshes immediately.
            Bukkit.getScheduler().runTaskTimer(this, phoenixMarket::refresh, 20L * 60L * 5L, 20L * 60L * 5L);
        }
        if (Bukkit.getPluginManager().getPlugin("ChestShop") != null) {
            chestShopMarket = new ChestShopMarket(this);
            chestShopMarket.start();
            // Initial loaded-chunk scan plus chunk-load and ChestShop events keep the index current.
            // Avoid periodic full-world scans on the main thread.
        }
        if (marketChest != null) recreateHologram();
        Bukkit.getScheduler().runTaskTimer(this, this::recoverPrices, RECOVERY_INTERVAL_TICKS, RECOVERY_INTERVAL_TICKS);
        if (getConfig().getBoolean("discord.bot.enabled", false)) {
            String token = getConfig().getString("discord.bot.token", "").trim();
            String guildId = getConfig().getString("discord.bot.guild-id", "").trim();
            if (token.isEmpty() || guildId.isEmpty()) {
                getLogger().severe("Discord bot is enabled but discord.bot.token or discord.bot.guild-id is missing. Bot not started.");
            } else {
                discordBot = new AutoMarketDiscordBot(this, token, guildId);
                discordBot.start();
            }
        }
        getLogger().info("AutoMarket enabled. /automarket; admin: /automarket givechest");
        discord.send("Plugin started", "Version: " + getDescription().getVersion() + "\nStatus: Online");
    }

    @Override public void onDisable() {
        for (Map.Entry<UUID, Inventory> e : new HashMap<>(sessions).entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null) returnContents(p, e.getValue());
        }
        sessions.clear();
        if (discord != null) discord.shutdown();
        if (discordBot != null) discordBot.shutdown();
        if (marketSaveTask != null) marketSaveTask.cancel();
        marketSaveTask = null;
        if (marketLoaded) saveMarketNow();
        if (npcShop != null) npcShop.saveProfiles();
        if (chestLoaded) saveChest();
        removeHologram();
    }

    File getPluginJarFile() { return getFile(); }

    private boolean setupEconomy() {
        if (Bukkit.getPluginManager().getPlugin("Vault") == null) return false;
        RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
        if (rsp == null) return false; economy = rsp.getProvider(); return economy != null;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("villager")) return npcShop != null && npcShop.handleCommand(sender, args);
        if (args.length > 0 && args[0].equalsIgnoreCase("webhook")) {
            if (!sender.hasPermission("automarket.admin")) { sender.sendMessage(ChatColor.RED + "No permission."); return true; }
            if (args.length > 1 && args[1].equalsIgnoreCase("test")) {
                if (!getConfig().getBoolean("discord.enabled", false)) {
                    sender.sendMessage(ChatColor.RED + "Set discord.enabled: true in plugins/AutoMarket/config.yml first.");
                    return true;
                }
                if (!discord.configured()) { sender.sendMessage(ChatColor.RED + "Set discord.webhook-url in plugins/AutoMarket/config.yml first."); return true; }
                discord.send("Webhook test", "Discord notifications are connected.");
                sender.sendMessage(ChatColor.GREEN + "Webhook test queued. Check your Discord channel."); return true;
            }
            sender.sendMessage(ChatColor.YELLOW + "Usage: /automarket webhook test"); return true;
        }
        if (args.length > 0 && (args[0].equalsIgnoreCase("givechest") || args[0].equalsIgnoreCase("sellchest"))) {
            if (!sender.hasPermission("automarket.admin")) { sender.sendMessage(ChatColor.RED + "No permission."); return true; }
            if (!(sender instanceof Player p)) { sender.sendMessage("Run this command in-game."); return true; }
            ItemStack chest = new ItemStack(Material.CHEST);
            ItemMeta meta = chest.getItemMeta(); meta.setDisplayName(ChatColor.GREEN + "Spawn Sell Chest");
            meta.setLore(List.of(ChatColor.GRAY + "Place at spawn to create the AutoMarket", ChatColor.GRAY + "selling chest and floating label."));
            meta.getPersistentDataContainer().set(chestKey, PersistentDataType.BYTE, (byte) 1); chest.setItemMeta(meta);
            giveOrDrop(p, chest); p.sendMessage(ChatColor.GREEN + "AutoMarket selling chest given."); return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("price")) {
            if (args.length < 2) { sender.sendMessage("Usage: /automarket price <material>"); return true; }
            Material m = Material.matchMaterial(args[1]); if (m == null) { sender.sendMessage(ChatColor.RED + "Unknown material."); return true; }
            double baseline = basePrice(m);
            if (baseline <= 0) { sender.sendMessage(ChatColor.RED + m.name() + " is not ordinarily sellable."); return true; }
            double multiplier = market.getOrDefault(m, 1.0);
            double current = price(m);
            sender.sendMessage(ChatColor.GOLD + "AutoMarket price breakdown: " + ChatColor.WHITE + m.name());
            sender.sendMessage(ChatColor.GRAY + "Baseline: " + economy.format(baseline));
            sender.sendMessage(ChatColor.GRAY + "Market multiplier: " + String.format(Locale.US, "%.3f", multiplier) + "x");
            if (chestShopMarket != null) {
                int shops = chestShopMarket.getObservationCount(m);
                Double median = chestShopMarket.getMedianBuyPrice(m);
                sender.sendMessage(ChatColor.GRAY + "ChestShop shops: " + shops + (median == null ? " (not enough shops)" : " | median buy price: " + economy.format(median)));
            }
            sender.sendMessage(ChatColor.GREEN + "Final sell price: " + economy.format(current) + " each.");
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("history")) {
            if (!(sender instanceof Player p)) { sender.sendMessage("Players only."); return true; }
            showHistory(p); return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("set")) {
            if (!sender.hasPermission("automarket.admin")) { sender.sendMessage(ChatColor.RED + "No permission."); return true; }
            if (args.length < 3) { sender.sendMessage(ChatColor.YELLOW + "Usage: /automarket set <material> <multiplier>"); return true; }
            Material material = Material.matchMaterial(args[1]);
            double multiplier;
            try { multiplier = Double.parseDouble(args[2]); } catch (NumberFormatException ex) { sender.sendMessage(ChatColor.RED + "Multiplier must be a number."); return true; }
            if (material == null || basePrice(material) <= 0 || !Double.isFinite(multiplier) || multiplier <= 0) { sender.sendMessage(ChatColor.RED + "Use a sellable material and a positive finite multiplier."); return true; }
            double applied = Math.max(minMultiplier(), Math.min(maxMultiplier(), multiplier));
            double old = price(material); market.put(material, applied); saveMarket();
            sender.sendMessage(ChatColor.GREEN + material.name() + " multiplier set to " + String.format(Locale.US, "%.3f", applied) + " (" + economy.format(old) + " → " + economy.format(price(material)) + ").");
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("freeze")) {
            if (!sender.hasPermission("automarket.admin")) { sender.sendMessage(ChatColor.RED + "No permission."); return true; }
            marketFrozen = !marketFrozen; getConfig().set("market.frozen", marketFrozen); saveConfig();
            sender.sendMessage(ChatColor.YELLOW + "Market price movement " + (marketFrozen ? "frozen" : "resumed") + "."); return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("market")) {
            sender.sendMessage(ChatColor.GREEN + "AutoMarket prices recover gradually and respond to global sales.");
            if (chestShopMarket != null) sender.sendMessage(ChatColor.GRAY + "ChestShop prices observed: " + chestShopMarket.getShopCount());
            market.entrySet().stream().sorted(Map.Entry.comparingByValue()).limit(10).forEach(e -> sender.sendMessage(ChatColor.GRAY + e.getKey().name() + ": " + economy.format(price(e.getKey())))); return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("reset")) {
            if (!sender.hasPermission("automarket.admin")) { sender.sendMessage(ChatColor.RED + "No permission."); return true; }
            market.clear(); saveMarket(); sender.sendMessage(ChatColor.GREEN + "Market prices reset."); return true;
        }
        if (args.length > 0 && (args[0].equalsIgnoreCase("reload") || args[0].equalsIgnoreCase("reloadconfig"))) {
            if (!sender.hasPermission("automarket.admin")) { sender.sendMessage(ChatColor.RED + "No permission."); return true; }
            saveMarketNow(); reloadConfig(); priceCatalog = PriceCatalog.load(this); marketFrozen = getConfig().getBoolean("market.frozen", false); loadMarket(); loadChest(); if (phoenixMarket != null) phoenixMarket.refresh(); if (marketChest != null) recreateHologram(); sender.sendMessage(ChatColor.GREEN + "AutoMarket config and market data reloaded."); return true;
        }
        if (!(sender instanceof Player p)) { sender.sendMessage("Players only."); return true; }
        openSellMenu(p); return true;
    }


    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!command.getName().equalsIgnoreCase("automarket")) return Collections.emptyList();
        boolean admin = sender.hasPermission("automarket.admin");
        if (args.length == 1) {
            List<String> commands = new ArrayList<>(List.of("history", "market", "price"));
            if (admin) commands.addAll(List.of("sellchest", "givechest", "villager", "set", "freeze", "reset", "reload", "reloadconfig", "webhook"));
            return matching(commands, args[0]);
        }
        String root = args[0].toLowerCase(Locale.ROOT);
        if (root.equals("villager") && admin) {
            if (args.length == 2) return matching(List.of("lumber", "miner", "farmer", "blacksmith", "fisherman", "remove"), args[1]);
            return Collections.emptyList();
        }
        if ((root.equals("price") && args.length == 2) || (root.equals("set") && admin && args.length == 2)) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return Arrays.stream(Material.values())
                .filter(material -> !material.isLegacy() && material != Material.AIR)
                .filter(material -> root.equals("price") || basePrice(material) > 0)
                .map(Material::name)
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                .sorted()
                .limit(100)
                .toList();
        }
        if (root.equals("set") && admin && args.length == 3) return matching(List.of("0.1", "0.5", "1.0", "1.5", "2.0", "2.5"), args[2]);
        if (root.equals("webhook") && admin && args.length == 2) return matching(List.of("test"), args[1]);
        return Collections.emptyList();
    }

    private List<String> matching(Collection<String> options, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.toLowerCase(Locale.ROOT).startsWith(lower)).sorted().toList();
    }

    private void openSellMenu(Player player) {
        Inventory previous = sessions.remove(player.getUniqueId());
        if (previous != null) returnContents(player, previous);
        Inventory inv = Bukkit.createInventory(player, 54, ChatColor.DARK_PURPLE + "✦ " + ChatColor.LIGHT_PURPLE + "AUTO MARKET " + ChatColor.DARK_PURPLE + "✦");
        ItemStack filler = new ItemStack(Material.PURPLE_STAINED_GLASS);
        ItemMeta fillerMeta = filler.getItemMeta();
        fillerMeta.setDisplayName(ChatColor.DARK_PURPLE + " ");
        filler.setItemMeta(fillerMeta);
        for (int slot = 45; slot < 54; slot++) inv.setItem(slot, filler.clone());
        inv.setItem(SELL_SLOT, button(Material.EMERALD_BLOCK, ChatColor.GREEN + "✦ SELL ITEMS ✦", "sell"));
        inv.setItem(CANCEL_SLOT, button(Material.BARRIER, ChatColor.RED + "✖ CANCEL & RETURN", "cancel"));
        sessions.put(player.getUniqueId(), inv);
        player.openInventory(inv);
        refreshSellButton(inv);
    }

    private ItemStack button(Material material, String name, String action) {
        ItemStack item = new ItemStack(material); ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name); meta.getPersistentDataContainer().set(controlKey, PersistentDataType.STRING, action);
        item.setItemMeta(meta); return item;
    }

    private void collectPreviewItems(ItemStack item, Map<Material, Integer> ordinaryQuantities,
                                      double[] customTotal, int depth) {
        if (item == null || item.getType().isAir()) return;
        if (isSellContainer(item)) {
            if (depth >= 8) return;
            for (ItemStack content : containerContents(item))
                collectPreviewItems(content, ordinaryQuantities, customTotal, depth + 1);
            return;
        }
        double cratePrice = cratePrice(item);
        if (!sellable(item, cratePrice)) return;
        if (cratePrice > 0.0) customTotal[0] += cratePrice * item.getAmount();
        else ordinaryQuantities.merge(item.getType(), item.getAmount(), Integer::sum);
    }

    private void refreshSellButton(Inventory inv) {
        final double[] totalHolder = {0.0};
        Map<Material, Integer> ordinaryQuantities = new EnumMap<>(Material.class);
        for (int i = 0; i < MARKET_MIN_SLOTS; i++) {
            ItemStack item = inv.getItem(i);
            if (item != null && !item.getType().isAir())
                collectPreviewItems(item, ordinaryQuantities, totalHolder, 0);
        }
        ordinaryQuantities.forEach((material, amount) -> totalHolder[0] += bulkSaleValue(price(material), amount));
        double total = totalHolder[0];
        ItemStack b = button(Material.EMERALD_BLOCK, ChatColor.GREEN + "✦ SELL ITEMS ✦", "sell");
        ItemMeta meta = b.getItemMeta();
        meta.setLore(List.of(
                ChatColor.GOLD + "Estimated payout",
                ChatColor.WHITE + economy.format(total),
                ChatColor.GRAY + " ",
                ChatColor.GRAY + "Dynamic market prices",
                ChatColor.GRAY + "Bulk sales affect supply"
        ));
        b.setItemMeta(meta);
        inv.setItem(SELL_SLOT, b);
    }

    @EventHandler
    public void onAdminJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!getConfig().getBoolean("branding.admin-join-notice", true)
                || (!player.isOp() && !player.hasPermission("automarket.admin"))) {
            return;
        }

        String message = getConfig().getString(
                "branding.admin-join-message",
                "&6AutoMarket &7loaded &8• &eMade by FishCrazy004 &8• &7Any issues? Contact &bjust_jake &7on Discord"
        );
        message = message.replace("{plugin}", getDescription().getName())
                .replace("{version}", getDescription().getVersion());
        player.sendMessage(ChatColor.translateAlternateColorCodes('&', message));
        if (player.isOp()) {
            notifyPendingUpdate(player);
        }
    }

    private void notifyPendingUpdate(Player player) {
        Path noticeFile = getDataFolder().toPath().resolve("pending-update-notice.txt");
        if (!Files.isRegularFile(noticeFile)) return;
        try {
            String downloadedVersion = Files.readString(noticeFile, StandardCharsets.UTF_8).trim();
            Files.delete(noticeFile);
            if (downloadedVersion.isEmpty()) downloadedVersion = "a newer version";
            String updateMessage = getConfig().getString(
                    "updater.admin-notify-message",
                    "&a[AutoMarket] &fA new release ({version}) has been downloaded and is ready to install on the next server restart."
            );
            updateMessage = updateMessage.replace("{version}", downloadedVersion)
                    .replace("{installed}", getDescription().getVersion());
            player.sendMessage(ChatColor.translateAlternateColorCodes('&', updateMessage));
        } catch (IOException exception) {
            getLogger().warning("Could not read or clear the pending update notice: " + exception.getMessage());
        }
    }

    @EventHandler public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory(); if (!sessions.containsValue(top)) return;
        if (e.getClickedInventory() == top) {
            int slot = e.getRawSlot();
            if (slot >= 45 || e.getClick().isKeyboardClick() || e.getClick().isCreativeAction()) { e.setCancelled(true); }
            if (slot == SELL_SLOT || slot == CANCEL_SLOT) {
                e.setCancelled(true); ItemStack clicked = e.getCurrentItem(); if (clicked == null || !clicked.hasItemMeta()) return;
                String action = clicked.getItemMeta().getPersistentDataContainer().get(controlKey, PersistentDataType.STRING);
                if (e.getWhoClicked() instanceof Player p) {
                    if ("sell".equals(action)) sell(p, top);
                    if ("cancel".equals(action)) { returnContents(p, top); sessions.remove(p.getUniqueId()); p.closeInventory(); p.sendMessage(ChatColor.YELLOW + "Sale cancelled; items returned."); }
                }
            }
        } else if (e.getClickedInventory() != null && e.isShiftClick()) {
            // Vanilla shift-click targets the bottom inventory for this custom menu.
            // Handle it ourselves so items enter only the 45 sell slots, never the control row.
            e.setCancelled(true);
            if (e.getWhoClicked() instanceof Player player) {
                moveShiftClickedItem(e.getClickedInventory(), e.getSlot(), top);
            }
        }
        Bukkit.getScheduler().runTask(this, () -> { if (sessions.containsValue(top)) refreshSellButton(top); });
    }

    private void moveShiftClickedItem(Inventory source, int sourceSlot, Inventory target) {
        ItemStack sourceItem = source.getItem(sourceSlot);
        if (sourceItem == null || sourceItem.getType().isAir()) return;

        ItemStack remaining = sourceItem.clone();
        int originalAmount = remaining.getAmount();

        // First merge with similar stacks in the player-facing sell slots.
        for (int slot = 0; slot < MARKET_MIN_SLOTS && remaining.getAmount() > 0; slot++) {
            ItemStack existing = target.getItem(slot);
            if (existing == null || existing.getType().isAir() || !existing.isSimilar(remaining)) continue;
            int max = Math.min(existing.getMaxStackSize(), target.getMaxStackSize());
            int space = max - existing.getAmount();
            if (space <= 0) continue;
            int moved = Math.min(space, remaining.getAmount());
            existing.setAmount(existing.getAmount() + moved);
            remaining.setAmount(remaining.getAmount() - moved);
        }

        // Then use empty sell slots, splitting stacks when necessary.
        for (int slot = 0; slot < MARKET_MIN_SLOTS && remaining.getAmount() > 0; slot++) {
            ItemStack existing = target.getItem(slot);
            if (existing != null && !existing.getType().isAir()) continue;
            int max = Math.min(remaining.getMaxStackSize(), target.getMaxStackSize());
            int moved = Math.min(max, remaining.getAmount());
            ItemStack placed = remaining.clone();
            placed.setAmount(moved);
            target.setItem(slot, placed);
            remaining.setAmount(remaining.getAmount() - moved);
        }

        int movedAmount = originalAmount - remaining.getAmount();
        if (movedAmount <= 0) return;
        source.setItem(sourceSlot, remaining.getAmount() <= 0 ? null : remaining);
    }

    @EventHandler public void onDrag(InventoryDragEvent e) {
        Inventory top = e.getView().getTopInventory(); if (!sessions.containsValue(top)) return;
        for (int raw : e.getRawSlots()) if (raw >= 45 && raw < 54) { e.setCancelled(true); return; }
    }

    private boolean isSellContainer(ItemStack item) {
        if (item == null || item.getType().isAir()) return false;
        Material m = item.getType();
        // Paper exposes the uncoloured base shulker as SHULKER_BOX;
        // coloured variants use names such as WHITE_SHULKER_BOX.
        return m == Material.BUNDLE || m == Material.SHULKER_BOX
                || m.name().endsWith("_SHULKER_BOX");
    }

    private List<ItemStack> containerContents(ItemStack container) {
        List<ItemStack> contents = new ArrayList<>();
        if (container == null || !container.hasItemMeta()) return contents;
        ItemMeta meta = container.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta) {
            for (ItemStack item : bundleMeta.getItems())
                if (item != null && !item.getType().isAir()) contents.add(item.clone());
        } else if (meta instanceof BlockStateMeta blockMeta && blockMeta.getBlockState() instanceof ShulkerBox shulker) {
            for (ItemStack item : shulker.getInventory().getContents())
                if (item != null && !item.getType().isAir()) contents.add(item.clone());
        }
        return contents;
    }

    private ItemStack withContainerContents(ItemStack container, List<ItemStack> contents) {
        if (container == null || !container.hasItemMeta()) return container;
        ItemMeta meta = container.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta) {
            bundleMeta.setItems(contents);
            container.setItemMeta(bundleMeta);
        } else if (meta instanceof BlockStateMeta blockMeta && blockMeta.getBlockState() instanceof ShulkerBox shulker) {
            shulker.getInventory().clear();
            ItemStack[] contentsArray = new ItemStack[shulker.getInventory().getSize()];
            for (int i = 0; i < Math.min(contents.size(), contentsArray.length); i++)
                contentsArray[i] = contents.get(i).clone();
            shulker.getInventory().setContents(contentsArray);
            blockMeta.setBlockState(shulker);
            container.setItemMeta(blockMeta);
        }
        return container;
    }

    private void addSaleItem(ItemStack item, Map<Material, Integer> quantities, boolean cratePriced) {
        if (!cratePriced) quantities.merge(item.getType(), item.getAmount(), Integer::sum);
    }

    /**
     * Recursively sells eligible leaf items inside shulkers and bundles.
     * Containers themselves are never priced; they are rebuilt with any
     * unsold contents and returned intact. A depth limit protects against
     * malformed/plugin-created recursive container metadata.
     *
     * @return null when the item was sold, otherwise the item to return.
     */
    private ItemStack processSaleItem(ItemStack item, Map<Material, Integer> quantities,
                                      Set<Material> soldMaterials, List<ItemStack> unmatchedCustom,
                                      double[] customPayout, int depth) {
        if (item == null || item.getType().isAir()) return null;
        if (isSellContainer(item)) {
            if (depth >= 8) return item.clone();
            List<ItemStack> remaining = new ArrayList<>();
            for (ItemStack content : containerContents(item)) {
                ItemStack returned = processSaleItem(content, quantities, soldMaterials,
                        unmatchedCustom, customPayout, depth + 1);
                if (returned != null) remaining.add(returned);
            }
            return withContainerContents(item.clone(), remaining);
        }

        double cratePrice = cratePrice(item);
        if (!sellable(item, cratePrice)) {
            if (item.hasItemMeta() && (item.getItemMeta().hasDisplayName() || item.getItemMeta().hasEnchants()))
                unmatchedCustom.add(item.clone());
            return item.clone();
        }

        soldMaterials.add(item.getType());
        addSaleItem(item, quantities, cratePrice > 0.0);
        if (cratePrice > 0.0) customPayout[0] += cratePrice * item.getAmount();
        return null;
    }

    private double cratePrice(ItemStack item) {
        return phoenixMarket == null ? 0.0 : phoenixMarket.price(item);
    }

    private boolean sellable(ItemStack item) {
        return sellable(item, cratePrice(item));
    }

    private boolean sellable(ItemStack item, double cratePrice) {
        Material material = item.getType();
        // Prevent container-content duplication and custom metadata price exploits.
        if (isSellContainer(item)) return false;
        // An exact configured PhoenixCrates reward may be sellable even when its
        // material is excluded from ordinary trading (for example, a rare Elytra).
        if (cratePrice > 0.0) return true;
        if (basePrice(material) <= 0) return false;
        if (item.hasItemMeta()) {
            ItemMeta meta = item.getItemMeta();
            // Vanilla enchanted equipment remains ordinary market stock. Enchantments
            // alone do not make an item a PhoenixCrates/custom reward; custom names,
            // lore and persistent data still require an exact configured reward match.
            // Admin-assigned rarity-only lore is trusted metadata. Colour codes are
            // stripped before matching, so labels such as &1R&3A&5R&dE remain readable.
            // Any additional descriptive/custom lore still blocks ordinary selling.
            if (meta.hasDisplayName()
                    || (meta.hasLore() && !RarityLore.isOnlyRarityLore(meta.getLore()))
                    || meta.getPersistentDataContainer().getKeys().size() > 0) return false;
        }
        return true;
    }

    private void sell(Player p, Inventory inv) {
        UUID id = p.getUniqueId(); if (!processing.add(id)) return;
        try {
            Map<Material, Integer> quantities = new EnumMap<>(Material.class);
            Set<Material> soldMaterials = EnumSet.noneOf(Material.class);
            List<ItemStack> unsold = new ArrayList<>();
            List<ItemStack> unmatchedCustom = new ArrayList<>();
            double[] customPayout = {0.0};
            // Compute every price before applying any market change: preview and sale use one snapshot.
            for (int slot = 0; slot < MARKET_MIN_SLOTS; slot++) {
                ItemStack item = inv.getItem(slot);
                if (item == null || item.getType().isAir()) continue;
                ItemStack returned = processSaleItem(item, quantities, soldMaterials,
                        unmatchedCustom, customPayout, 0);
                if (returned != null) unsold.add(returned);
            }
            double payout = customPayout[0];
            // All ordinary items of the same material share one tier calculation,
            // regardless of how many stacks or containers the player used.
            for (Map.Entry<Material, Integer> entry : quantities.entrySet())
                payout += bulkSaleValue(price(entry.getKey()), entry.getValue());
            if (!Double.isFinite(payout) || payout <= 0) {
                p.sendMessage(ChatColor.YELLOW + "Nothing sellable in the chest menu.");
                if (phoenixMarket != null) {
                    for (ItemStack item : unmatchedCustom) {
                        String label = item.getItemMeta().hasDisplayName()
                                ? item.getItemMeta().getDisplayName() : item.getType().name();
                        discord.sendRateLimited("Crate/custom item not matched",
                                "Item: " + ChatColor.stripColor(label) + "\nMaterial: " + item.getType().name()
                                        + "\nPreview: £0. Item returned; reward fingerprint did not match.",
                                "crate-mismatch-" + item.getType().name(), 600000L);
                    }
                }
                return;
            }
            var response = economy.depositPlayer(p, payout);
            if (response == null || !response.transactionSuccess()) { p.sendMessage(ChatColor.RED + "Payment failed; your items have been kept."); discord.sendRateLimited("Economy payment failed", "Sale payout was rejected by the economy provider. Items were kept.", "economy-payment-failed", 60000L); return; }
            for (int slot = 0; slot < MARKET_MIN_SLOTS; slot++) inv.setItem(slot, null);
            unsold.forEach(it -> giveOrDrop(p, it));
            recordTransaction(p, payout, quantities);
            // Public in-game shout-outs are only for a single item type whose combined
            // value reaches the configured headline threshold. Mixed-item sales stay quiet.
            if (quantities.size() == 1 && soldMaterials.equals(quantities.keySet())) {
                Map.Entry<Material, Integer> headlineItem = quantities.entrySet().iterator().next();
                double itemValue = bulkSaleValue(price(headlineItem.getKey()), headlineItem.getValue());
                double announcementThreshold = getConfig().getDouble("announcements.single-item-threshold", 10000.0);
                if (Double.isFinite(itemValue) && itemValue >= announcementThreshold) {
                    Bukkit.broadcastMessage(ChatColor.DARK_PURPLE + "" + ChatColor.BOLD + "✦ AUTO MARKET "
                            + ChatColor.GOLD + "✦ " + ChatColor.LIGHT_PURPLE + p.getName()
                            + ChatColor.WHITE + " sold " + ChatColor.AQUA + headlineItem.getValue() + "x "
                            + ChatColor.GOLD + headlineItem.getKey().name()
                            + ChatColor.WHITE + " for " + ChatColor.GREEN + ChatColor.BOLD + formatCurrency(itemValue)
                            + ChatColor.DARK_PURPLE + ChatColor.BOLD + " ✦");
                }
            }
            if (discordBot != null) discordBot.publishSale(p.getName(), payout, quantities);
            if (!quantities.isEmpty()) {
                quantities.forEach(this::applySupplyPressure);
                saveMarket();
            }
            refreshSellButton(inv);
            p.sendMessage(ChatColor.GREEN + "Sold items for " + economy.format(payout) + ChatColor.GRAY + ". Unsellable items returned.");

        } finally { processing.remove(id); }
    }

    private void recordTransaction(Player player, double payout, Map<Material, Integer> quantities) {
        StringBuilder items = new StringBuilder();
        quantities.forEach((material, amount) -> {
            if (items.length() > 0) items.append(',');
            items.append(material.name()).append(':').append(amount);
        });
        String line = System.currentTimeMillis() + "|" + player.getUniqueId() + "|" + player.getName().replace("|", "") + "|"
                + String.format(Locale.US, "%.2f", payout) + "|" + items + System.lineSeparator();
        Path file = new File(getDataFolder(), "transaction-history.log").toPath();
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            synchronized (transactionWriteLock) {
                try {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    // Keep the history bounded so it cannot grow indefinitely on a busy server.
                    if (Files.size(file) > 2L * 1024L * 1024L) {
                        List<String> rows = Files.readAllLines(file, StandardCharsets.UTF_8);
                        int first = Math.max(0, rows.size() - 10000);
                        Files.write(file, rows.subList(first, rows.size()), StandardCharsets.UTF_8);
                    }
                } catch (IOException ex) {
                    getLogger().warning("Could not write transaction history: " + ex.getMessage());
                }
            }
        });
    }

    private void showHistory(Player player) {
        UUID uuid = player.getUniqueId();
        Path file = new File(getDataFolder(), "transaction-history.log").toPath();
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            List<String> recent = new ArrayList<>();
            if (Files.exists(file)) {
                try (var lines = Files.lines(file, StandardCharsets.UTF_8)) {
                    lines.forEach(line -> {
                        String[] fields = line.split("\\|", 5);
                        if (fields.length >= 4 && fields[1].equals(uuid.toString())) {
                            recent.add(line);
                            if (recent.size() > 10) recent.remove(0);
                        }
                    });
                } catch (IOException ex) {
                    getLogger().warning("Could not read transaction history: " + ex.getMessage());
                }
            }
            Bukkit.getScheduler().runTask(this, () -> {
                player.sendMessage(ChatColor.LIGHT_PURPLE + "✦ Your recent AutoMarket sales ✦");
                if (recent.isEmpty()) { player.sendMessage(ChatColor.GRAY + "No recorded sales yet."); return; }
                for (String line : recent) {
                    String[] fields = line.split("\\|", 5);
                    try {
                        String when = HISTORY_TIME.format(Instant.ofEpochMilli(Long.parseLong(fields[0])));
                        player.sendMessage(ChatColor.GRAY + when + ChatColor.WHITE + "  " + economy.format(Double.parseDouble(fields[3]))
                                + ChatColor.DARK_GRAY + "  " + (fields.length >= 5 ? fields[4].replace(',', ' ') : ""));
                    } catch (RuntimeException ex) {
                        getLogger().fine("Skipping malformed transaction history row.");
                    }
                }
            });
        });
    }

    private void returnContents(Player p, Inventory inv) {
        for (int slot = 0; slot < MARKET_MIN_SLOTS; slot++) { ItemStack it = inv.getItem(slot); if (it != null && !it.getType().isAir()) giveOrDrop(p, it.clone()); inv.setItem(slot, null); }
    }
    private void giveOrDrop(Player p, ItemStack it) { Map<Integer, ItemStack> left = p.getInventory().addItem(it); left.values().forEach(x -> p.getWorld().dropItemNaturally(p.getLocation(), x)); }
    @EventHandler public void onClose(InventoryCloseEvent e) {
        Inventory inv = e.getInventory();
        if (!(e.getPlayer() instanceof Player p) || sessions.get(p.getUniqueId()) != inv) return;
        sessions.remove(p.getUniqueId());
        returnContents(p, inv);
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        ItemStack hand = e.getItemInHand(); if (!hand.hasItemMeta() || !hand.getItemMeta().getPersistentDataContainer().has(chestKey, PersistentDataType.BYTE)) return;
        if (!e.getPlayer().hasPermission("automarket.admin")) { e.setCancelled(true); e.getPlayer().sendMessage(ChatColor.RED + "Only an AutoMarket admin can place this chest."); return; }
        if (chestLocationUnresolved) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(ChatColor.RED + "The saved AutoMarket chest world is not loaded yet.");
            return;
        }
        if (marketChest != null) { e.setCancelled(true); e.getPlayer().sendMessage(ChatColor.RED + "There is already an AutoMarket selling chest. Break it first."); return; }
        if (e.getBlockPlaced().getType() != Material.CHEST) { e.setCancelled(true); return; }
        Block placed = e.getBlockPlaced();
        if (placed.getRelative(1, 0, 0).getType() == Material.CHEST
                || placed.getRelative(-1, 0, 0).getType() == Material.CHEST
                || placed.getRelative(0, 0, 1).getType() == Material.CHEST
                || placed.getRelative(0, 0, -1).getType() == Material.CHEST) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(ChatColor.RED + "The AutoMarket selling chest must be a single chest, not a double chest.");
            return;
        }
        Location placedLocation = placed.getLocation();
        marketChest = placedLocation;
        chestLocationUnresolved = false;
        Bukkit.getScheduler().runTask(this, () -> {
            if (e.isCancelled() || placedLocation.getBlock().getType() != Material.CHEST) {
                if (marketChest != null && marketChest.equals(placedLocation)) {
                    marketChest = null;
                    saveChest();
                }
                return;
            }
            if (marketChest != null && marketChest.equals(placedLocation)) {
                saveChest();
                recreateHologram();
                e.getPlayer().sendMessage(ChatColor.GREEN + "Spawn Sell chest placed. Hologram created.");
            }
        });
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK
                || e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null || marketChest == null) return;
        if (e.getClickedBlock().getLocation().equals(marketChest) && e.getClickedBlock().getType() == Material.CHEST) { e.setCancelled(true); if (e.getPlayer().hasPermission("automarket.use")) openSellMenu(e.getPlayer()); }
    }

    @EventHandler public void onMarketWorldLoad(org.bukkit.event.world.WorldLoadEvent e) {
        if (!chestLocationUnresolved) return;
        String savedWorld = getConfig().getString("market-chest.world");
        if (savedWorld != null && savedWorld.equalsIgnoreCase(e.getWorld().getName())) {
            loadChest();
            if (marketChest != null) recreateHologram();
        }
    }

    @EventHandler public void onMarketChunkLoad(org.bukkit.event.world.ChunkLoadEvent e) {
        if (marketChest == null || e.getWorld() != marketChest.getWorld()) return;
        if (e.getChunk().getX() == (marketChest.getBlockX() >> 4)
                && e.getChunk().getZ() == (marketChest.getBlockZ() >> 4))
            Bukkit.getScheduler().runTask(this, this::recreateHologram);
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplosion(org.bukkit.event.block.BlockExplodeEvent e) {
        if (marketChest != null) e.blockList().removeIf(block -> block.getLocation().equals(marketChest));
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplosion(org.bukkit.event.entity.EntityExplodeEvent e) {
        if (marketChest != null) e.blockList().removeIf(block -> block.getLocation().equals(marketChest));
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (marketChest == null || !e.getBlock().getLocation().equals(marketChest)) return;
        if (!e.getPlayer().hasPermission("automarket.admin")) { e.setCancelled(true); e.getPlayer().sendMessage(ChatColor.RED + "Only an AutoMarket admin can move the selling chest."); return; }
        e.setDropItems(false); e.setExpToDrop(0);
        Location brokenLocation = e.getBlock().getLocation();
        Bukkit.getScheduler().runTask(this, () -> {
            // Another protection plugin may cancel the break after this handler runs.
            // Only unregister/drop the custom chest if the block was actually removed.
            if (e.isCancelled() || brokenLocation.getBlock().getType() == Material.CHEST
                    || marketChest == null || !marketChest.equals(brokenLocation)) return;
            ItemStack item = new ItemStack(Material.CHEST);
            ItemMeta meta = item.getItemMeta();
            meta.setDisplayName(ChatColor.GREEN + "Spawn Sell Chest");
            meta.setLore(List.of(ChatColor.GRAY + "Place to recreate the spawn market."));
            meta.getPersistentDataContainer().set(chestKey, PersistentDataType.BYTE, (byte) 1);
            item.setItemMeta(meta);
            brokenLocation.getWorld().dropItemNaturally(brokenLocation, item);
            marketChest = null;
            chestLocationUnresolved = false;
            saveChest();
            removeHologram();
        });
    }

    /**
     * Estimated baseline value for ordinary vanilla items. Values represent effort
     * and scarcity, not player demand; the global market multiplier handles demand.
     */
    private double basePrice(Material m) {
        if (!m.isItem() || m.isAir()) return 0;
        String n = m.name();

        // Items that should never enter the player sell market.
        if (n.contains("SPAWN_EGG") || n.equals("COMMAND_BLOCK") || n.equals("CHAIN_COMMAND_BLOCK")
                || n.equals("REPEATING_COMMAND_BLOCK") || n.equals("BARRIER") || n.equals("BEDROCK")
                || n.contains("END_PORTAL") || n.equals("STRUCTURE_BLOCK") || n.equals("STRUCTURE_VOID")
                || n.equals("JIGSAW") || n.equals("KNOWLEDGE_BOOK")) return 0;

        double catalogueSell = priceCatalog == null ? 0.0 : priceCatalog.sellPrice(m);
        if (catalogueSell > 0.0) return catalogueSell;

        // Extremely scarce exploration and boss rewards.
        if (n.equals("DRAGON_EGG")) return 5000.0;
        if (n.equals("ELYTRA")) return 1200.0;
        if (n.equals("NETHER_STAR")) return 650.0;
        if (n.equals("TRIDENT")) return 450.0;
        if (n.equals("BEACON")) return 500.0;
        if (n.equals("TOTEM_OF_UNDYING")) return 300.0;
        if (n.equals("ENCHANTED_GOLDEN_APPLE")) return 250.0;
        if (n.equals("HEART_OF_THE_SEA")) return 100.0;
        if (n.equals("WITHER_SKELETON_SKULL")) return 90.0;
        if (n.equals("SHULKER_SHELL")) return 25.0;
        if (n.equals("NAUTILUS_SHELL")) return 8.0;

        // Netherite progression: processed materials and finished gear have distinct values.
        if (n.equals("NETHERITE_SCRAP")) return 40.0;
        if (n.equals("NETHERITE_INGOT")) return 250.0;
        if (n.equals("NETHERITE_BLOCK")) return 2250.0;
        if (n.equals("NETHERITE_UPGRADE_SMITHING_TEMPLATE")) return 150.0;
        if (n.equals("NETHERITE_SWORD") || n.equals("NETHERITE_AXE")) return 350.0;
        if (n.equals("NETHERITE_PICKAXE")) return 375.0;
        if (n.equals("NETHERITE_SHOVEL") || n.equals("NETHERITE_HOE")) return 250.0;
        if (n.equals("NETHERITE_HELMET")) return 350.0;
        if (n.equals("NETHERITE_CHESTPLATE")) return 450.0;
        if (n.equals("NETHERITE_LEGGINGS")) return 400.0;
        if (n.equals("NETHERITE_BOOTS")) return 300.0;
        if (n.equals("ANCIENT_DEBRIS")) return 100.0;
        if (n.equals("OBSIDIAN") || n.equals("CRYING_OBSIDIAN")) return 4.0;

        // Ores and refined resources.
        if (n.equals("DIAMOND_ORE") || n.equals("DEEPSLATE_DIAMOND_ORE")) return 65.0;
        if (n.equals("DIAMOND_BLOCK")) return 450.0;
        if (n.equals("DIAMOND")) return 50.0;
        if (n.startsWith("DIAMOND_")) return 55.0;
        if (n.equals("EMERALD_ORE") || n.equals("DEEPSLATE_EMERALD_ORE")) return 30.0;
        if (n.equals("EMERALD_BLOCK")) return 180.0;
        if (n.equals("EMERALD")) return 20.0;
        if (n.contains("GOLD_ORE")) return 12.0;
        if (n.equals("GOLD_BLOCK")) return 90.0;
        if (n.equals("GOLD_INGOT")) return 10.0;
        if (n.equals("RAW_GOLD")) return 8.0;
        if (n.equals("GOLD_NUGGET")) return 1.0;
        if (n.contains("IRON_ORE")) return 7.0;
        if (n.equals("IRON_BLOCK")) return 63.0;
        if (n.equals("IRON_INGOT")) return 8.0;
        if (n.equals("RAW_IRON")) return 6.0;
        if (n.equals("IRON_NUGGET")) return 0.8;
        if (n.contains("COPPER_ORE")) return 2.5;
        if (n.equals("COPPER_BLOCK")) return 22.5;
        if (n.equals("COPPER_INGOT")) return 2.5;
        if (n.equals("RAW_COPPER")) return 2.0;
        if (n.contains("REDSTONE") || n.contains("LAPIS") || n.contains("AMETHYST")) return 2.0;
        if (n.equals("GLOWSTONE") || n.equals("GLOWSTONE_DUST")) return 2.5;
        if (n.equals("END_STONE")) return 1.0;
        if (n.equals("BLACKSTONE") || n.equals("BASALT") || n.equals("SMOOTH_BASALT")) return 0.5;
        if (n.equals("SANDSTONE") || n.equals("CUT_SANDSTONE") || n.equals("CHISELED_SANDSTONE")
                || n.equals("RED_SANDSTONE") || n.equals("CUT_RED_SANDSTONE")
                || n.equals("CHISELED_RED_SANDSTONE")) return 0.3;

        // Easy-to-farm and easy-to-craft goods stay deliberately cheap.
        if (n.contains("CANDLE")) return 0.15;
        if (n.equals("STICK")) return 0.03;
        if (n.equals("TORCH") || n.equals("PAPER") || n.equals("BOWL")) return 0.08;
        if (n.contains("PLANKS") || n.endsWith("_LOG") || n.endsWith("_WOOD") || n.endsWith("_STEM") || n.endsWith("_HYPHAE")) return 0.8;
        // Explicit common blocks only: broad "STONE" matching incorrectly caught
        // Redstone, Glowstone, End Stone, Blackstone and Sandstone variants.
        if (Set.of("STONE", "COBBLESTONE", "MOSSY_COBBLESTONE", "GRANITE", "DIORITE",
                "ANDESITE", "DEEPSLATE", "COBBLED_DEEPSLATE", "TUFF", "CALCITE",
                "DIRT", "COARSE_DIRT", "ROOTED_DIRT", "GRASS_BLOCK", "PODZOL", "MYCELIUM",
                "SAND", "RED_SAND", "GRAVEL", "NETHERRACK").contains(n)) return 0.12;
        if (m.isEdible()) return 0.5 + (m.getMaxStackSize() <= 16 ? 1.0 : 0.2);

        // Ordinary tools and one-off utility items have a modest floor.
        if (m.getMaxStackSize() == 1) return 1.5;
        return 0.25;
    }
    private double minMultiplier() {
        double configured = getConfig().getDouble("market.min-multiplier", MIN_MULTIPLIER);
        return Double.isFinite(configured) && configured > 0 ? Math.max(0.01, configured) : MIN_MULTIPLIER;
    }
    private double maxMultiplier() {
        double configured = getConfig().getDouble("market.max-multiplier", MAX_MULTIPLIER);
        return Double.isFinite(configured) && configured > 0 ? Math.max(minMultiplier(), configured) : Math.max(minMultiplier(), MAX_MULTIPLIER);
    }
    public double currentSellPrice(Material material) { return price(material); }

    double currentBuyPrice(Material material) {
        double configured = priceCatalog == null ? 0.0 : priceCatalog.buyPrice(material);
        if (configured > 0.0) return configured;
        double fallback = currentSellPrice(material) * 2.0;
        return Double.isFinite(fallback) && fallback > 0.0 ? fallback : 0.0;
    }

    /** Returns a player's balance whether they are online or have joined this server before. */
    public Double getPlayerBalance(String playerName) {
        if (economy == null) return null;
        Player online = Bukkit.getPlayerExact(playerName);
        if (online != null) return economy.getBalance(online);

        // Only use the local user cache here: avoid blocking the server thread with a profile lookup.
        org.bukkit.OfflinePlayer offline = Bukkit.getOfflinePlayerIfCached(playerName);
        return offline == null ? null : economy.getBalance(offline);
    }

    public String formatCurrency(double amount) {
        return economy == null ? String.format(Locale.US, "%.2f", amount) : economy.format(amount);
    }

    /** Compact, main-thread market snapshot for Discord replies. */
    public List<String> getDiscordMarketSnapshot() {
        List<Material> featured = List.of(Material.DIAMOND, Material.EMERALD, Material.IRON_INGOT,
                Material.GOLD_INGOT, Material.NETHERITE_INGOT, Material.ANCIENT_DEBRIS);
        List<String> lines = new ArrayList<>();
        for (Material material : featured) {
            double value = price(material);
            if (value > 0) lines.add("**" + material.name() + "** - " + formatCurrency(value) + " each");
        }
        return lines;
    }

    public int getDiscordOnlineCount() { return Bukkit.getOnlinePlayers().size(); }
    public int getDiscordMaxPlayers() { return Bukkit.getMaxPlayers(); }

    private double price(Material m) {
        double base = basePrice(m);
        if (base <= 0) return 0;
        double stored = market.getOrDefault(m, 1.0);
        if (!Double.isFinite(stored) || stored <= 0) stored = 1.0;
        double current = base * Math.max(minMultiplier(), Math.min(maxMultiplier(), stored));
        if (!Double.isFinite(current) || current <= 0) return 0.0;
        double adjusted = chestShopMarket == null ? current : chestShopMarket.adjustedPrice(m, base, current);
        return Double.isFinite(adjusted) && adjusted > 0 ? adjusted : current;
    }
    /**
     * Progressive bulk pricing for ordinary items. Quantities are aggregated per
     * material across the entire transaction, so splitting stacks cannot bypass tiers.
     */
    private double bulkSaleValue(double unitPrice, int amount) {
        if (!Double.isFinite(unitPrice) || unitPrice <= 0 || amount <= 0) return 0.0;
        int remaining = amount;
        double value = 0.0;
        int full = Math.min(remaining, 64);
        value += full * unitPrice;
        remaining -= full;
        int second = Math.min(remaining, 192);
        value += second * unitPrice * 0.85;
        remaining -= second;
        int third = Math.min(remaining, 256);
        value += third * unitPrice * 0.70;
        remaining -= third;
        if (remaining > 0) value += remaining * unitPrice * 0.55;
        return value;
    }

    private void applySupplyPressure(Material m, int amount) {
        if (marketFrozen) return;
        double oldPrice = price(m);
        double now = market.getOrDefault(m, 1.0);
        if (!Double.isFinite(now) || now <= 0) now = 1.0;
        double drop = Math.min(0.18, Math.log1p(amount) * 0.012); // capped at 18% per transaction
        market.put(m, Math.max(minMultiplier(), now * (1.0 - drop)));
        reportPriceChange(m, oldPrice, price(m), "Supply increased after a sale of " + amount + " items");
    }
    private void reportPriceChange(Material m, double oldPrice, double newPrice, String reason) {
        if (!Double.isFinite(oldPrice) || !Double.isFinite(newPrice)
                || oldPrice <= 0 || newPrice <= 0 || Math.abs(newPrice - oldPrice) < 0.000001) return;
        double change = Math.abs((newPrice - oldPrice) / oldPrice) * 100.0;
        if (change < getConfig().getDouble("discord.price-alert-percent", 5.0)) return;
        String direction = newPrice > oldPrice ? "Price upgrade" : "Price downgrade";
        String msg = m.name() + ": " + economy.format(oldPrice) + " → " + economy.format(newPrice)
                + " (" + String.format(Locale.US, "%.1f", change) + "%)\nReason: " + reason;
        discord.sendRateLimited(direction, msg, "price-" + m.name(), 600000L);
    }
    private void recoverPrices() {
        if (marketFrozen) return;
        boolean changed = false;
        for (Material m : new ArrayList<>(market.keySet())) {
            double v = market.get(m);
            if (!Double.isFinite(v) || v <= 0) { market.put(m, 1.0); changed = true; continue; }
            if (v < 1.0) {
                double oldPrice = price(m);
                market.put(m, Math.min(1.0, v + RECOVERY_STEP));
                reportPriceChange(m, oldPrice, price(m), "Market recovery");
                changed = true;
            }
        }
        if (changed) saveMarket();
    }

    private void loadMarket() {
        market.clear();
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        File marketFile = new File(getDataFolder(), "market.yml");
        YamlConfiguration saved = YamlConfiguration.loadConfiguration(marketFile);
        var prices = saved.getConfigurationSection("prices");
        if (prices != null) {
            for (String key : prices.getKeys(false)) {
                Material material = Material.matchMaterial(key);
                if (material != null) {
                    double loaded = prices.getDouble(key, 1.0);
                    if (!Double.isFinite(loaded) || loaded <= 0) loaded = 1.0;
                    market.put(material, Math.max(minMultiplier(), Math.min(maxMultiplier(), loaded)));
                }
            }
            marketLoaded = true;
            return;
        }

        // One-time migration from earlier versions that stored multipliers in config.yml.
        boolean migrated = false;
        for (String key : new ArrayList<>(getConfig().getKeys(false))) {
            Material material = Material.matchMaterial(key);
            if (material == null) continue;
            double loaded = getConfig().getDouble(key, 1.0);
            if (!Double.isFinite(loaded) || loaded <= 0) loaded = 1.0;
            market.put(material, Math.max(minMultiplier(), Math.min(maxMultiplier(), loaded)));
            getConfig().set(key, null);
            migrated = true;
        }
        marketLoaded = true;
        if (migrated) {
            saveConfig();
            saveMarketNow();
            getLogger().info("Migrated market prices to market.yml.");
        }
    }

    private void saveMarket() {
        if (marketSaveTask != null) marketSaveTask.cancel();
        // Coalesce bursts of sales into one small market.yml write.
        marketSaveTask = Bukkit.getScheduler().runTaskLater(this, () -> {
            marketSaveTask = null;
            saveMarketNow();
        }, 40L);
    }

    private void saveMarketNow() {
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        YamlConfiguration saved = new YamlConfiguration();
        market.forEach((material, multiplier) -> saved.set("prices." + material.name(), multiplier));
        try {
            saved.save(new File(getDataFolder(), "market.yml"));
        } catch (IOException ex) {
            getLogger().severe("Could not save market.yml: " + ex.getMessage());
        }
    }
    private void loadChest() {
        chestLoaded = true;
        marketChest = null;
        chestLocationUnresolved = false;
        String worldName = getConfig().getString("market-chest.world");
        if (worldName == null) return;
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            chestLocationUnresolved = true;
            getLogger().warning("Saved AutoMarket chest world is not currently loaded: " + worldName);
            return;
        }
        marketChest = new Location(world, getConfig().getInt("market-chest.x"),
                getConfig().getInt("market-chest.y"), getConfig().getInt("market-chest.z"));
    }
    private void saveChest() {
        if (marketChest == null && chestLocationUnresolved) {
            saveConfig();
            return;
        }
        if (marketChest == null) {
            getConfig().set("market-chest", null);
        } else {
            getConfig().set("market-chest.world", marketChest.getWorld().getName());
            getConfig().set("market-chest.x", marketChest.getBlockX());
            getConfig().set("market-chest.y", marketChest.getBlockY());
            getConfig().set("market-chest.z", marketChest.getBlockZ());
        }
        saveConfig();
    }
    private void recreateHologram() {
        removeHologram();
        if (marketChest == null) return;
        World world = marketChest.getWorld();
        int chunkX = marketChest.getBlockX() >> 4;
        int chunkZ = marketChest.getBlockZ() >> 4;
        if (!world.isChunkLoaded(chunkX, chunkZ)) return;
        if (marketChest.getBlock().getType() != Material.CHEST) return;
        spawnLabel(marketChest.clone().add(0.5, 1.75, 0.5), ChatColor.GREEN + "✦ SPAWN SELL ✦");
        spawnLabel(marketChest.clone().add(0.5, 1.48, 0.5), ChatColor.WHITE + "Right-click to sell items");
    }
    private void spawnLabel(Location loc, String text) {
        ArmorStand stand = loc.getWorld().spawn(loc, ArmorStand.class, a -> {
            a.setInvisible(true); a.setMarker(true); a.setGravity(false); a.setSmall(true);
            a.setCustomNameVisible(true); a.setCustomName(text); a.setInvulnerable(true); a.setPersistent(true);
            a.getPersistentDataContainer().set(hologramKey, PersistentDataType.BYTE, (byte) 1);
        });
        hologramIds.add(stand.getUniqueId());
    }
    private void removeHologram() {
        for (UUID id : new ArrayList<>(hologramIds)) { Entity e = Bukkit.getEntity(id); if (e != null) e.remove(); }
        hologramIds.clear();
        if (marketChest != null && marketChest.getWorld() != null
                && marketChest.getWorld().isChunkLoaded(marketChest.getBlockX() >> 4, marketChest.getBlockZ() >> 4)) {
            for (Entity e : marketChest.getWorld().getNearbyEntities(marketChest.clone().add(0.5, 1.5, 0.5), 0.8, 1.5, 0.8)) {
                if (!(e instanceof ArmorStand a) || !a.isMarker() || !a.isCustomNameVisible()) continue;
                boolean tagged = a.getPersistentDataContainer().has(hologramKey, PersistentDataType.BYTE);
                String name = a.getCustomName();
                boolean legacy = (ChatColor.GREEN + "✦ SPAWN SELL ✦").equals(name)
                        || (ChatColor.WHITE + "Right-click to sell items").equals(name);
                if (tagged || legacy) a.remove();
            }
        }
    }
}
