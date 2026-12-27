package com.weejoe.automarket;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.EmbedBuilder;
import java.awt.Color;
import java.util.Map;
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
    private final AutoMarketPlugin plugin;
    private final String token;
    private final String guildId;
    private final String bigSalesChannelId;
    private final String logsChannelId;
    private final double bigSaleThreshold;
    private volatile JDA jda;

    AutoMarketDiscordBot(AutoMarketPlugin plugin, String token, String guildId) {
        this.plugin = plugin;
        this.token = token;
        this.guildId = guildId;
        this.bigSalesChannelId = plugin.getConfig().getString("discord.bot.big-sales-channel-id", "").trim();
        this.logsChannelId = plugin.getConfig().getString("discord.bot.logs-channel-id", "").trim();
        this.bigSaleThreshold = plugin.getConfig().getDouble("discord.bot.big-sale-threshold", 100000.0);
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

        guild.updateCommands().addCommands(
                Commands.slash("price", "Check the current AutoMarket sell price")
                        .addOption(OptionType.STRING, "item", "Minecraft material, e.g. DIAMOND", true),
                Commands.slash("balance", "Check the balance of an online Minecraft player")
                        .addOption(OptionType.STRING, "player", "Exact Minecraft username (player must be online)", true),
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

    /** Publishes successful sales to configured channels. Called on the Bukkit server thread. */
    void publishSale(String playerName, double payout, Map<Material, Integer> quantities) {
        JDA current = jda;
        if (current == null) return;
        String itemSummary = quantities.entrySet().stream()
                .map(entry -> entry.getValue() + "x " + entry.getKey().name())
                .reduce((a, b) -> a + ", " + b).orElse("Custom items");
        String amount = plugin.formatCurrency(payout);
        String safeItems = itemSummary.length() > 1024 ? itemSummary.substring(0, 1021) + "..." : itemSummary;
        if (payout >= bigSaleThreshold && !bigSalesChannelId.isBlank()) {
            TextChannel channel = current.getTextChannelById(bigSalesChannelId);
            if (channel != null) {
                EmbedBuilder embed = new EmbedBuilder().setColor(new Color(241, 190, 65))
                        .setTitle("🐉 BIG SALE ALERT!")
                        .setDescription("**" + playerName + "** just made a huge sale!")
                        .addField("💰 Total payout", "**" + amount + "**", true)
                        .addField("📦 Items sold", safeItems, false)
                        .setFooter("AutoMarket • Server Economy")
                        .setTimestamp(java.time.Instant.now());
                channel.sendMessageEmbeds(embed.build()).queue(ignored -> {},
                        error -> plugin.getLogger().warning("Could not publish big-sale announcement: " + error.getClass().getSimpleName()));
            } else plugin.getLogger().warning("Big-sale channel not found. Check discord.bot.big-sales-channel-id.");
        }
        if (!logsChannelId.isBlank()) {
            TextChannel logs = current.getTextChannelById(logsChannelId);
            if (logs != null) {
                EmbedBuilder audit = new EmbedBuilder().setColor(new Color(70, 130, 180))
                        .setTitle("AutoMarket • Sale transaction")
                        .addField("Player", playerName, true).addField("Payout", amount, true)
                        .addField("Items", safeItems, false).setTimestamp(java.time.Instant.now());
                logs.sendMessageEmbeds(audit.build()).queue(ignored -> {},
                        error -> plugin.getLogger().warning("Could not publish sale audit log: " + error.getClass().getSimpleName()));
            } else plugin.getLogger().warning("Logs channel not found. Check discord.bot.logs-channel-id.");
        }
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
        Double balance = plugin.getOnlinePlayerBalance(playerName);
        if (balance == null) return "`" + playerName + "` is not currently online. This first version checks online players only.";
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
                + "`/balance player` — online player's balance\n"
                + "`/market` — featured market prices\n"
                + "`/server` — server status\n"
                + "Balances are only available for players who are online in this first release.";
    }

    void shutdown() {
        JDA current = jda;
        jda = null;
        if (current != null) current.shutdownNow();
    }
}
