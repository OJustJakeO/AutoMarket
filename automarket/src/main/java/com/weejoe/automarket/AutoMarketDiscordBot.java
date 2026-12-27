package com.weejoe.automarket;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.EmbedBuilder;
import java.awt.Color;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

/** Discord slash-command bridge. Bukkit/Vault access is always marshalled to the server thread. */
final class AutoMarketDiscordBot extends ListenerAdapter {
    private static final Map<AutoMarketPlugin, AutoMarketDiscordBot> INSTANCES = new ConcurrentHashMap<>();
    private final AutoMarketPlugin plugin;
    private final String token;
    private final String guildId;
    private final String bigSalesChannelId;
    private final String logsChannelId;
    private final double bigSaleThreshold;
    private volatile JDA jda;
    private volatile boolean ready;
    private final ConcurrentLinkedQueue<String[]> pendingMarketEvents = new ConcurrentLinkedQueue<>();

    AutoMarketDiscordBot(AutoMarketPlugin plugin, String token, String guildId) {
        this.plugin = plugin;
        this.token = token;
        this.guildId = guildId;
        this.bigSalesChannelId = plugin.getConfig().getString("discord.bot.big-sales-channel-id", "").trim();
        this.logsChannelId = plugin.getConfig().getString("discord.bot.logs-channel-id", "").trim();
        this.bigSaleThreshold = plugin.getConfig().getDouble("discord.bot.big-sale-threshold", 100000.0);
        INSTANCES.put(plugin, this);
    }

    void start() {
        try {
            jda = JDABuilder.createDefault(token).addEventListeners(this).build();
            plugin.getLogger().info("Connecting AutoMarket Discord bot...");
        } catch (RuntimeException ex) {
            plugin.getLogger().severe("Could not start the Discord bot: " + ex.getClass().getSimpleName());
        }
    }

    @Override
    public void onReady(ReadyEvent event) {
        Guild guild = event.getJDA().getGuildById(guildId);
        if (guild == null) {
            plugin.getLogger().severe("Discord bot connected, but the configured guild ID is not accessible. Check the bot invite and discord.bot.guild-id.");
            return;
        }

        ready = true;
        flushMarketEvents();
        guild.updateCommands().addCommands(
                Commands.slash("price", "Check the current AutoMarket sell price")
                        .addOption(OptionType.STRING, "item", "Minecraft material, e.g. DIAMOND", true),
                Commands.slash("balance", "Check the balance of a Minecraft player")
                        .addOption(OptionType.STRING, "player", "Exact Minecraft username (online or previously joined)", true),
                Commands.slash("market", "View featured AutoMarket prices"),
                Commands.slash("server", "View Minecraft server status"),
                Commands.slash("automarket-help", "Show AutoMarket Discord commands")
        ).queue(
                ignored -> plugin.getLogger().info("AutoMarket Discord bot connected to guild " + guild.getId() + " and slash commands registered."),
                error -> plugin.getLogger().warning("Could not register Discord slash commands: " + error.getClass().getSimpleName())
        );
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (!event.isFromGuild() || !guildId.equals(event.getGuild().getId())) return;

        String command = event.getName();
        event.deferReply(true).queue(hook -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (!plugin.isEnabled()) return;
            String response;
            switch (command) {
                case "price" -> response = priceReply(event.getOption("item").getAsString());
                case "balance" -> response = balanceReply(event.getOption("player").getAsString());
                case "market" -> response = marketReply();
                case "server" -> response = serverReply();
                case "automarket-help" -> response = helpReply();
                default -> response = "Unknown AutoMarket command.";
            }
            hook.sendMessage(response).queue();
        }));
    }

    /** Routes legacy webhook-style market/status events through the bot logs channel. */
    static void publishMarketEvent(AutoMarketPlugin plugin, String title, String message) {
        AutoMarketDiscordBot bot = INSTANCES.get(plugin);
        if (bot == null) {
            plugin.getLogger().warning("Discord bot notifications are enabled, but the bot instance is unavailable.");
            return;
        }
        bot.enqueueMarketEvent(title, message);
    }

    private void enqueueMarketEvent(String title, String message) {
        pendingMarketEvents.add(new String[]{title == null ? "Market event" : title,
                message == null ? "" : message});
        if (ready) flushMarketEvents();
    }

    private void flushMarketEvents() {
        if (!ready || jda == null) return;
        String[] event;
        while ((event = pendingMarketEvents.poll()) != null) {
            TextChannel channel = jda.getTextChannelById(logsChannelId);
            if (channel == null) {
                plugin.getLogger().warning("Discord logs channel not found or inaccessible. Check discord.bot.logs-channel-id and bot permissions.");
                pendingMarketEvents.add(event);
                return;
            }
            EmbedBuilder embed = new EmbedBuilder().setColor(eventColor(event[0]))
                    .setAuthor("✦ AUTO MARKET  /  THE GRAND EXCHANGE")
                    .setTitle(eventIcon(event[0]) + "  " + event[0].toUpperCase(Locale.ROOT))
                    .setDescription("**THE MARKET LEDGER**\\n" + (event[1].isBlank() ? "\\u200b" : event[1]))
                    .addField("SERVER", "Live • " + Bukkit.getMinecraftVersion(), true)
                    .setFooter("✦ AUTO MARKET  •  v" + plugin.getDescription().getVersion() + "  •  OFFICIAL MARKET NOTICE")
                    .setTimestamp(java.time.Instant.now());
            channel.sendMessageEmbeds(embed.build()).queue(
                    ignored -> {},
                    error -> plugin.getLogger().warning("Could not publish Discord market notification: " + error.getClass().getSimpleName()));
        }
    }

    private String eventIcon(String title) {
        String value = title.toLowerCase(Locale.ROOT);
        if (value.contains("start") || value.contains("connect")) return "🟢";
        if (value.contains("stop") || value.contains("disconnect")) return "🔴";
        if (value.contains("price") || value.contains("upgrade") || value.contains("downgrade")
                || value.contains("increase") || value.contains("decrease")) return "📈";
        if (value.contains("fail") || value.contains("error") || value.contains("warning")) return "⚠️";
        return "📜";
    }

    private int eventColor(String title) {
        String value = title.toLowerCase(Locale.ROOT);
        if (value.contains("fail") || value.contains("error") || value.contains("warning")) return 0xE74C3C;
        if (value.contains("downgrade") || value.contains("decrease")) return 0xE67E22;
        if (value.contains("upgrade") || value.contains("increase")) return 0x2ECC71;
        if (value.contains("started") || value.contains("connected")) return 0x2ECC71;
        return 0x9B59B6;
    }

    /** Publishes successful sales to configured channels. Called on the Bukkit server thread. */
    void publishSale(String playerName, double payout, Map<Material, Integer> quantities) {
        JDA current = jda;
        if (current == null) return;
        String itemSummary = quantities.entrySet().stream()
                .map(entry -> materialIcon(entry.getKey()) + "  **" + entry.getValue() + "x "
                        + entry.getKey().name().replace('_', ' ') + "**")
                .reduce((a, b) -> a + "\\n" + b).orElse("Special or custom market goods");
        String safeItems = itemSummary.length() > 1024 ? itemSummary.substring(0, 1021) + "..." : itemSummary;
        String amount = plugin.formatCurrency(payout);
        boolean legendary = payout >= bigSaleThreshold;
        if (legendary && !bigSalesChannelId.isBlank()) {
            TextChannel channel = current.getTextChannelById(bigSalesChannelId);
            if (channel != null) {
                EmbedBuilder embed = new EmbedBuilder()
                        .setColor(new Color(241, 190, 65))
                        .setAuthor("✦ AUTO MARKET  /  THE GRAND EXCHANGE")
                        .setTitle("🐉  LEGENDARY SALE • BIG SALE ALERT")
                        .setDescription("## " + playerName + " has struck gold!\\nA monumental trade has just been completed.")
                        .addField("💰  TOTAL FORTUNE", "## " + amount, true)
                        .addField("🏷️  MARKET STATUS", "LEGENDARY", true)
                        .addField("📦  GOODS TRADED", safeItems, false)
                        .addField("✨  EXCHANGE", "AutoMarket Server Economy", true)
                        .setFooter("✦ THE GRAND EXCHANGE  •  AutoMarket v" + plugin.getDescription().getVersion())
                        .setTimestamp(java.time.Instant.now());
                channel.sendMessageEmbeds(embed.build()).queue(ignored -> {},
                        error -> plugin.getLogger().warning("Could not publish big-sale announcement: " + error.getClass().getSimpleName()));
            } else plugin.getLogger().warning("Big-sale channel not found. Check discord.bot.big-sales-channel-id.");
        }
        if (!logsChannelId.isBlank()) {
            TextChannel logs = current.getTextChannelById(logsChannelId);
            if (logs != null) {
                EmbedBuilder audit = new EmbedBuilder()
                        .setColor(legendary ? new Color(241, 190, 65) : new Color(119, 86, 190))
                        .setAuthor("✦ AUTO MARKET  /  TRANSACTION LEDGER")
                        .setTitle(legendary ? "👑  LEGENDARY TRADE RECORDED" : "💎  MARKET TRADE CONFIRMED")
                        .setDescription("A trade has been securely recorded in the server economy.")
                        .addField("👤  TRADER", playerName, true)
                        .addField("💷  PAYOUT", amount, true)
                        .addField("📦  ITEMS", safeItems, false)
                        .setFooter("✦ PRIVATE MARKET LEDGER  •  AutoMarket v" + plugin.getDescription().getVersion())
                        .setTimestamp(java.time.Instant.now());
                logs.sendMessageEmbeds(audit.build()).queue(ignored -> {},
                        error -> plugin.getLogger().warning("Could not publish sale audit log: " + error.getClass().getSimpleName()));
            } else plugin.getLogger().warning("Logs channel not found. Check discord.bot.logs-channel-id.");
        }
    }

    private String materialIcon(Material material) {
        String name = material.name();
        if (name.contains("DIAMOND")) return "💎";
        if (name.contains("EMERALD")) return "🟢";
        if (name.contains("GOLD")) return "🪙";
        if (name.contains("IRON")) return "⚙️";
        if (name.contains("NETHERITE") || name.contains("ANCIENT_DEBRIS")) return "🔥";
        if (name.contains("DRAGON")) return "🐉";
        if (name.contains("TOTEM")) return "✨";
        if (name.contains("ENDER")) return "🟣";
        return "📦";
    }

    private String priceReply(String input) {
        Material material = Material.matchMaterial(input.trim().toUpperCase(Locale.ROOT));
        if (material == null || material.isAir()) return "I couldn't recognise that Minecraft item. Try a name such as `DIAMOND` or `NETHERITE_INGOT`.";
        double price = plugin.currentSellPrice(material);
        if (price <= 0) return "`" + material.name() + "` is not sellable through AutoMarket.";
        return "**" + material.name() + "** currently sells for **" + plugin.formatCurrency(price) + "** each.";
    }

    private String balanceReply(String playerName) {
        if (!playerName.matches("[A-Za-z0-9_]{3,16}")) return "Please provide a valid Minecraft username.";
        Double balance = plugin.getPlayerBalance(playerName);
        if (balance == null) return "I couldn't find a cached player profile or economy balance for `" + playerName + "`. They must have joined this server at least once.";
        return "**" + playerName + "** has a balance of **" + plugin.formatCurrency(balance) + "**.";
    }

    private String marketReply() {
        List<String> lines = plugin.getDiscordMarketSnapshot();
        if (lines.isEmpty()) return "The market snapshot is currently unavailable.";
        return "**AutoMarket — featured sell prices**\n" + String.join("\n", lines);
    }

    private String serverReply() {
        return "**Minecraft server status**\nOnline players: **" + plugin.getDiscordOnlineCount() + "/"
                + plugin.getDiscordMaxPlayers() + "**\nVersion: **" + Bukkit.getMinecraftVersion() + "**";
    }

    private String helpReply() {
        return "**AutoMarket Discord commands**\n"
                + "`/price item` — current sell price\n"
                + "`/balance player` — online or previously joined player's balance\n"
                + "`/market` — featured market prices\n"
                + "`/server` — server status\n"
                + "Offline balances are available for players who have joined this server before.";
    }

    void shutdown() {
        JDA current = jda;
        jda = null;
        ready = false;
        INSTANCES.remove(plugin, this);
        if (current != null) current.shutdownNow();
    }
}
