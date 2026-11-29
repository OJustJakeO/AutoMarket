package com.weejoe.automarket;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class AutoMarketUpdateChecker {
    private static final String REPOSITORY = "OJustJakeO/AutoMarket";
    private static final String RELEASES_API = "https://api.github.com/repos/" + REPOSITORY + "/releases?per_page=100";
    private static final long MAX_JAR_BYTES = 100L * 1024L * 1024L;

    private final JavaPlugin plugin;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    AutoMarketUpdateChecker(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    void checkOnStartup() {
        if (!plugin.getConfig().getBoolean("updates.enabled", true)) return;
        String token = plugin.getConfig().getString("updates.github-token", "").trim();
        if (token.isEmpty()) {
            plugin.getLogger().warning("Update check skipped: set updates.github-token in plugins/AutoMarket/config.yml (read-only access to this private repository is required).");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> check(token));
    }

    private void check(String token) {
        try {
            HttpResponse<byte[]> response = send(apiRequest(RELEASES_API, token).GET().build());
            if (response.statusCode() != 200) {
                plugin.getLogger().warning("Update check failed (GitHub HTTP " + response.statusCode() + "). AutoMarket will continue normally.");
                return;
            }

            JsonArray releases = JsonParser.parseString(new String(response.body(), StandardCharsets.UTF_8)).getAsJsonArray();
            String installed = plugin.getDescription().getVersion();
            JsonObject candidate = findNewestStableJar(releases, installed);
            if (candidate == null) {
                plugin.getLogger().info("AutoMarket is up to date (" + installed + ").");
                return;
            }

            String tag = candidate.get("tag_name").getAsString();
            String releaseVersion = normalizeVersion(tag);
            JsonObject asset = candidate.get("selected_asset").getAsJsonObject();
            String assetName = asset.get("name").getAsString();
            long assetSize = asset.get("size").getAsLong();
            if (!assetName.toLowerCase(Locale.ROOT).endsWith(".jar") || assetSize <= 0 || assetSize > MAX_JAR_BYTES) {
                plugin.getLogger().warning("Ignoring release asset with an invalid JAR name or size: " + assetName);
                return;
            }

            File activeJar = new File(plugin.getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
            if (activeJar == null || !activeJar.isFile()) {
                plugin.getLogger().warning("Could not locate the currently loaded AutoMarket JAR; update not staged.");
                return;
            }
            File updateDirectory = new File(plugin.getDataFolder().getParentFile(), "update");
            if (!updateDirectory.exists() && !updateDirectory.mkdirs()) {
                plugin.getLogger().warning("Could not create Paper's plugin update folder; update not staged.");
                return;
            }
            File stagedJar = new File(updateDirectory, activeJar.getName());
            if (stagedJar.exists()) {
                plugin.getLogger().info("An AutoMarket update is already staged for the next restart.");
                return;
            }

            byte[] jarBytes = downloadAsset(asset, token);
            if (jarBytes.length != assetSize) {
                plugin.getLogger().warning("Downloaded JAR size does not match GitHub's release asset; update rejected.");
                return;
            }
            if (!validPluginJar(jarBytes, releaseVersion)) {
                plugin.getLogger().warning("Downloaded release did not contain a valid AutoMarket plugin.yml for version " + releaseVersion + "; update rejected.");
                return;
            }

            Path temporary = Files.createTempFile(updateDirectory.toPath(), "automarket-", ".part");
            try {
                Files.write(temporary, jarBytes);
                File backupDirectory = new File(plugin.getDataFolder(), "backup");
                if (!backupDirectory.exists() && !backupDirectory.mkdirs()) {
                    plugin.getLogger().warning("Could not create the AutoMarket backup folder; update not staged.");
                    return;
                }
                File backup = new File(backupDirectory, "AutoMarket-previous.jar");
                Files.copy(activeJar.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.move(temporary, stagedJar.toPath(), StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicMoveUnsupported) {
                    Files.move(temporary, stagedJar.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }

            plugin.getLogger().info("AutoMarket update " + installed + " -> " + releaseVersion + " downloaded and validated.");
            plugin.getLogger().info("Update staged as " + stagedJar.getName() + " in Paper's update folder. It will be applied on the next full server restart.");
            Bukkit.getScheduler().runTask(plugin, () -> {
                for (Player player : Bukkit.getOnlinePlayers()) {
                    if (player.hasPermission("automarket.admin")) {
                        player.sendMessage(org.bukkit.ChatColor.GREEN + "[AutoMarket] Update " + releaseVersion
                                + " is ready; restart the server to apply it.");
                    }
                }
            });
        } catch (Exception ex) {
            plugin.getLogger().warning("AutoMarket update check/download failed: " + safeMessage(ex) + ". The current plugin was left unchanged.");
        }
    }

    private JsonObject findNewestStableJar(JsonArray releases, String installedVersion) {
        JsonObject newest = null;
        String newestVersion = null;
        String installed = normalizeVersion(installedVersion);
        for (JsonElement element : releases) {
            if (!element.isJsonObject()) continue;
            JsonObject release = element.getAsJsonObject();
            if (release.has("draft") && release.get("draft").getAsBoolean()) continue;
            if (release.has("prerelease") && release.get("prerelease").getAsBoolean()) continue;
            if (!release.has("tag_name") || !release.get("tag_name").isJsonPrimitive()) continue;
            String version;
            try {
                version = normalizeVersion(release.get("tag_name").getAsString());
                if (compareVersions(version, installed) <= 0) continue;
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            if (newestVersion != null && compareVersions(version, newestVersion) <= 0) continue;
            if (!release.has("assets") || !release.get("assets").isJsonArray()) continue;
            JsonObject selected = null;
            for (JsonElement assetElement : release.getAsJsonArray("assets")) {
                if (!assetElement.isJsonObject()) continue;
                JsonObject asset = assetElement.getAsJsonObject();
                if (!asset.has("name") || !asset.has("size") || !asset.has("id")) continue;
                if (asset.has("state") && !"uploaded".equalsIgnoreCase(asset.get("state").getAsString())) continue;
                String name = asset.get("name").getAsString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
                if (name.toLowerCase(Locale.ROOT).contains("automarket")) {
                    selected = asset;
                    break;
                }
                if (selected == null) selected = asset;
            }
            if (selected != null) {
                release.add("selected_asset", selected);
                newest = release;
                newestVersion = version;
            }
        }
        return newest;
    }

    private byte[] downloadAsset(JsonObject asset, String token) throws IOException, InterruptedException {
        String assetApiUrl = "https://api.github.com/repos/" + REPOSITORY + "/releases/assets/" + asset.get("id").getAsLong();
        HttpRequest request = apiRequest(assetApiUrl, token)
                .header("Accept", "application/octet-stream")
                .GET().build();
        HttpResponse<byte[]> response = send(request);
        if (response.statusCode() == 200) return response.body();
        if (response.statusCode() == 302 || response.statusCode() == 301 || response.statusCode() == 303) {
            Optional<String> location = response.headers().firstValue("Location");
            if (location.isEmpty()) throw new IOException("GitHub asset redirect had no location");
            HttpRequest redirected = HttpRequest.newBuilder(URI.create(location.get()))
                    .timeout(Duration.ofSeconds(60))
                    .GET().build();
            HttpResponse<byte[]> redirectedResponse = send(redirected);
            if (redirectedResponse.statusCode() == 200) return redirectedResponse.body();
            throw new IOException("Release asset download returned HTTP " + redirectedResponse.statusCode());
        }
        throw new IOException("Release asset download returned HTTP " + response.statusCode());
    }

    private HttpRequest.Builder apiRequest(String url, String token) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "AutoMarket-UpdateChecker");
    }

    private HttpResponse<byte[]> send(HttpRequest request) throws IOException, InterruptedException {
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private boolean validPluginJar(byte[] bytes, String expectedVersion) {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            String descriptorText = null;
            while ((entry = zip.getNextEntry()) != null) {
                if ("plugin.yml".equals(entry.getName())) {
                    descriptorText = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                } else {
                    zip.transferTo(java.io.OutputStream.nullOutputStream());
                }
                zip.closeEntry();
            }
            if (descriptorText == null) return false;
            YamlConfiguration descriptor = YamlConfiguration.loadConfiguration(new StringReader(descriptorText));
            return "AutoMarket".equalsIgnoreCase(descriptor.getString("name", ""))
                    && expectedVersion.equals(normalizeVersion(descriptor.getString("version", "")));
        } catch (Exception ex) {
            return false;
        }
    }

    private String normalizeVersion(String value) {
        if (value == null) throw new IllegalArgumentException("Missing version");
        String normalized = value.trim();
        if (normalized.startsWith("v") || normalized.startsWith("V")) normalized = normalized.substring(1);
        if (!normalized.matches("\\d+(\\.\\d+)*")) throw new IllegalArgumentException("Not a stable numeric version");
        return normalized;
    }

    private int compareVersions(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        int count = Math.max(a.length, b.length);
        for (int i = 0; i < count; i++) {
            long av = i < a.length ? Long.parseLong(a[i]) : 0;
            long bv = i < b.length ? Long.parseLong(b[i]) : 0;
            if (av != bv) return Long.compare(av, bv);
        }
        return 0;
    }

    private String safeMessage(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) return ex.getClass().getSimpleName();
        // Never echo request headers or the configured GitHub token into logs.
        return message.replaceAll("(?i)gh[pousr]_[A-Za-z0-9_]+", "[redacted]").replaceAll("[\\r\\n]", " ");
    }
}
