package com.weejoe.automarket;

import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Sends polished, rate-limited Discord embeds for AutoMarket events. */
final class DiscordWebhook {
    private final JavaPlugin plugin;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Map<String, Long> lastSent = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<HttpRequest> pendingRequests = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pendingCount = new AtomicInteger();
    private final AtomicBoolean dispatching = new AtomicBoolean();
    private static final int MAX_PENDING_REQUESTS = 100;

    DiscordWebhook(JavaPlugin plugin) { this.plugin = plugin; }

    boolean configured() {
        String url = plugin.getConfig().getString("discord.webhook-url", "");
        return url != null && url.startsWith("https://discord.com/api/webhooks/") && url.length() > 70;
    }

    void send(String title, String message) { post(title, message); }

    void sendRateLimited(String title, String message, String key, long cooldownMillis) {
        long now = System.currentTimeMillis();
        Long previous = lastSent.putIfAbsent(key, now);
        if (previous != null) {
            if (now - previous < cooldownMillis) return;
            lastSent.put(key, now);
        }
        send(title, message);
    }

    private void post(String title, String message) {
        // When the full bot is enabled, route all existing market/status alerts through it.
        // This keeps the webhook as a fallback only when bot mode is disabled.
        if (plugin.getConfig().getBoolean("discord.bot.enabled", false)) {
            if (plugin instanceof AutoMarketPlugin autoMarketPlugin) {
                AutoMarketDiscordBot.publishMarketEvent(autoMarketPlugin, title, message);
            } else {
                plugin.getLogger().warning("Discord bot notifications require the AutoMarket plugin instance.");
            }
            return;
        }
        if (!plugin.getConfig().getBoolean("discord.enabled", false) || !configured()) return;
        String url = plugin.getConfig().getString("discord.webhook-url", "");
        String safeTitle = title == null || title.isBlank() ? "Market event" : title;
        String safeMessage = message == null ? "" : message;
        int color = colorFor(safeTitle);
        String decoratedTitle = decorateTitle(safeTitle);
        List<String[]> fields = new ArrayList<>();
        StringBuilder textDescription = new StringBuilder();
        for (String line : safeMessage.split("\\R")) {
            int colon = line.indexOf(':');
            if (colon > 0 && colon < 32) {
                String name = line.substring(0, colon).trim();
                String value = line.substring(colon + 1).trim();
                if (!name.isEmpty() && !value.isEmpty()) {
                    fields.add(new String[]{name, value});
                    continue;
                }
            }
            if (textDescription.length() > 0) textDescription.append('\n');
            textDescription.append(line);
        }
        String description = textDescription.length() == 0 ? "\u200b" : textDescription.toString();
        if (description.length() > 4000) description = description.substring(0, 3997) + "...";

        // Discord limits the combined text in an embed to 6,000 characters.
        String titleText = "AutoMarket  •  " + decoratedTitle;
        String authorText = "✦ AUTO MARKET  /  LIVE SERVER";
        String footerText = "AutoMarket • v" + plugin.getDescription().getVersion() + " • Market activity";
        int textBudget = 5800;
        int fixedText = titleText.length() + authorText.length() + footerText.length();
        int descriptionBudget = Math.max(1, textBudget - fixedText);
        if (description.length() > descriptionBudget)
            description = description.substring(0, Math.max(0, descriptionBudget - 3)) + "...";
        int remaining = textBudget - fixedText - description.length();
        List<String[]> boundedFields = new ArrayList<>();
        for (String[] field : fields) {
            if (boundedFields.size() >= 25 || remaining < 2) break;
            String name = field[0].length() > 256 ? field[0].substring(0, 256) : field[0];
            String value = field[1].length() > 1024 ? field[1].substring(0, 1021) + "..." : field[1];
            int nameCost = Math.max(1, name.length());
            int valueBudget = Math.min(1024, remaining - nameCost);
            if (valueBudget < 1) break;
            if (value.length() > valueBudget)
                value = valueBudget > 3 ? value.substring(0, valueBudget - 3) + "..." : value.substring(0, valueBudget);
            if (value.isEmpty()) value = "\u200b";
            boundedFields.add(new String[]{name.isEmpty() ? "\u200b" : name, value});
            remaining -= name.length() + value.length();
        }
        fields = boundedFields;

        StringBuilder embed = new StringBuilder("{");
        embed.append("\"title\":\"").append(json(titleText)).append("\",");
        embed.append("\"description\":\"").append(json(description)).append("\",");
        embed.append("\"color\":").append(color).append(',');
        embed.append("\"timestamp\":\"").append(Instant.now().toString()).append("\",");
        embed.append("\"author\":{\"name\":\"").append(json(authorText)).append("\"},");
        embed.append("\"footer\":{\"text\":\"").append(json(footerText)).append("\"}");
        if (!fields.isEmpty()) {
            embed.append(",\"fields\":[");
            for (int i = 0; i < fields.size(); i++) {
                if (i > 0) embed.append(',');
                String[] field = fields.get(i);
                String name = field[0].length() > 256 ? field[0].substring(0, 256) : field[0];
                String value = field[1].length() > 1024 ? field[1].substring(0, 1021) + "..." : field[1];
                boolean inline = !(name.equalsIgnoreCase("Reason")
                        || name.equalsIgnoreCase("Items")
                        || name.equalsIgnoreCase("Details"));
                embed.append("{\"name\":\"").append(json(name))
                        .append("\",\"value\":\"").append(json(value))
                        .append("\",\"inline\":").append(inline).append('}');
            }
            embed.append(']');
        }
        embed.append('}');
        String body = "{\"embeds\":[" + embed + "],\"allowed_mentions\":{\"parse\":[]}}";
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
        } catch (Exception ex) {
            plugin.getLogger().warning("Discord webhook URL is invalid.");
            return;
        }
        enqueue(request);
    }

    private void enqueue(HttpRequest request) {
        if (pendingCount.incrementAndGet() > MAX_PENDING_REQUESTS) {
            pendingCount.decrementAndGet();
            plugin.getLogger().warning("Discord notification queue is full; dropping an alert.");
            return;
        }
        pendingRequests.add(request);
        dispatchNext();
    }

    private void dispatchNext() {
        if (!dispatching.compareAndSet(false, true)) return;
        HttpRequest request = pendingRequests.poll();
        if (request == null) {
            dispatching.set(false);
            if (!pendingRequests.isEmpty()) dispatchNext();
            return;
        }
        pendingCount.decrementAndGet();
        try {
            client.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((response, error) -> {
                if (error != null) {
                    plugin.getLogger().warning("Discord webhook delivery failed: " + error.getClass().getSimpleName());
                } else if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    plugin.getLogger().warning("Discord webhook returned HTTP " + response.statusCode());
                }
                // Serialize webhook traffic to stay comfortably below Discord's rate limit.
                CompletableFuture.delayedExecutor(400, TimeUnit.MILLISECONDS).execute(() -> {
                    dispatching.set(false);
                    dispatchNext();
                });
            });
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("Discord webhook delivery failed: " + ex.getClass().getSimpleName());
            CompletableFuture.delayedExecutor(400, TimeUnit.MILLISECONDS).execute(() -> {
                dispatching.set(false);
                dispatchNext();
            });
        }
    }

    void shutdown() {
        pendingRequests.clear();
        pendingCount.set(0);
    }

    private int colorFor(String title) {
        String t = title.toLowerCase(Locale.ROOT);
        if (t.contains("fail") || t.contains("error") || t.contains("mismatch") || t.contains("warning")) return 0xE74C3C;
        if (t.contains("downgrade") || t.contains("decrease")) return 0xE67E22;
        if (t.contains("upgrade") || t.contains("increase")) return 0x2ECC71;
        if (t.contains("sale") || t.contains("payment") || t.contains("connected") || t.contains("started")) return 0x2ECC71;
        if (t.contains("test")) return 0x5865F2;
        return 0x9B59B6;
    }

    private String decorateTitle(String title) {
        String t = title.toLowerCase(Locale.ROOT);
        if (t.contains("fail") || t.contains("error") || t.contains("mismatch") || t.contains("warning")) return "⚠️  " + title;
        if (t.contains("downgrade") || t.contains("decrease")) return "📉  " + title;
        if (t.contains("upgrade") || t.contains("increase")) return "📈  " + title;
        if (t.contains("sale") || t.contains("payment")) return "💰  " + title;
        if (t.contains("test") || t.contains("connected")) return "✅  " + title;
        if (t.contains("started")) return "🚀  " + title;
        return "🛒  " + title;
    }

    private String json(String input) {
        if (input == null) return "";
        StringBuilder out = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.toString().replace("@", "@​");
    }
}
