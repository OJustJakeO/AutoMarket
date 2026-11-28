package com.weejoe.automarket;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Sends compact, rate-limited diagnostics to a configured Discord webhook. */
final class DiscordWebhook {
    private final JavaPlugin plugin;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Map<String, Long> lastSent = new ConcurrentHashMap<>();

    DiscordWebhook(JavaPlugin plugin) { this.plugin = plugin; }

    boolean configured() {
        String url = plugin.getConfig().getString("discord.webhook-url", "");
        return url != null && url.startsWith("https://discord.com/api/webhooks/") && url.length() > 70;
    }

    void send(String title, String message) { send(title, message, "general", 0L); }

    void sendRateLimited(String title, String message, String key, long cooldownMillis) {
        long now = System.currentTimeMillis();
        Long previous = lastSent.putIfAbsent(key, now);
        if (previous != null) {
            if (now - previous < cooldownMillis) return;
            lastSent.put(key, now);
        }
        send(title, message);
    }

    private void send(String title, String message) {
        if (!plugin.getConfig().getBoolean("discord.enabled", false) || !configured()) return;
        String url = plugin.getConfig().getString("discord.webhook-url", "");
        String content = "**AutoMarket · " + escape(title) + "**\\n" + escape(message);
        String body = "{\"content\":\"" + content + "\",\"allowed_mentions\":{\"parse\":[]}}";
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
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
                if (response.statusCode() < 200 || response.statusCode() >= 300)
                    plugin.getLogger().warning("Discord webhook returned HTTP " + response.statusCode());
            } catch (Exception ex) {
                plugin.getLogger().warning("Discord webhook delivery failed: " + ex.getClass().getSimpleName());
            }
        });
    }

    private String escape(String input) {
        if (input == null) return "";
        return input.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "")
                .replace("@", "@\\u200b");
    }
}
