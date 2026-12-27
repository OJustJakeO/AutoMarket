package com.weejoe.automarket;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

final class AutoMarketUpdater {
    private static final String RELEASE_API =
            "https://api.github.com/repos/OJustJakeO/AutoMarket/releases/latest";
    private static final Pattern VERSION_PATTERN = Pattern.compile("v?[0-9]+(?:\\.[0-9]+)*");
    private static final Pattern OWNED_JAR_PATTERN = Pattern.compile("(?i)^AutoMarket-[0-9]+(?:\\.[0-9]+)*-build[0-9A-Za-z._-]+\\.jar$");
    private static final long MAX_JAR_SIZE = 100L * 1024L * 1024L;

    private final AutoMarketPlugin plugin;
    private final java.net.http.HttpClient client;

    AutoMarketUpdater(AutoMarketPlugin plugin) {
        this.plugin = plugin;
        this.client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(12))
                .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                .build();
    }

    void checkForUpdates() {
        CompletableFuture.supplyAsync(this::fetchLatestRelease)
                .thenCompose(release -> {
                    if (release == null) return CompletableFuture.completedFuture(null);
                    return downloadRelease(release);
                })
                .exceptionally(error -> {
                    plugin.getLogger().warning("Automatic update check failed: " + rootMessage(error));
                    return null;
                });
    }

    private Release fetchLatestRelease() {
        try {
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(RELEASE_API))
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("User-Agent", "AutoMarket-Updater")
                    .GET()
                    .build();
            var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 404) {
                plugin.getLogger().info("No stable AutoMarket release is published yet; update check skipped.");
                return null;
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException("GitHub Releases API returned HTTP " + response.statusCode());
            }

            JsonObject release = JsonParser.parseString(response.body()).getAsJsonObject();
            if (release.get("draft").getAsBoolean() || release.get("prerelease").getAsBoolean()) {
                throw new IllegalStateException("GitHub returned a draft or prerelease; refusing to install it.");
            }

            String tag = release.get("tag_name").getAsString();
            if (!VERSION_PATTERN.matcher(tag).matches()) {
                throw new IllegalStateException("Stable release tag has an unsupported version format: " + tag);
            }
            String version = tag.startsWith("v") ? tag.substring(1) : tag;
            String current = plugin.getDescription().getVersion();
            if (compareVersions(version, current) <= 0) {
                plugin.getLogger().info("AutoMarket is up to date (installed " + current + ", latest stable " + version + ").");
                cleanupOldPluginJars();
                return null;
            }

            JsonArray assets = release.getAsJsonArray("assets");
            JsonObject selected = null;
            String expectedName = "AutoMarket-" + version + "-buildrelease.jar";
            for (JsonElement element : assets) {
                JsonObject asset = element.getAsJsonObject();
                if (expectedName.equals(asset.get("name").getAsString())
                        && asset.get("state").getAsString().equals("uploaded")) {
                    selected = asset;
                    break;
                }
            }
            if (selected == null) {
                throw new IllegalStateException("Stable release " + tag + " does not contain its expected JAR asset " + expectedName);
            }

            long size = selected.get("size").getAsLong();
            if (size <= 0 || size > MAX_JAR_SIZE) {
                throw new IllegalStateException("Release JAR size is invalid or exceeds 100 MB.");
            }
            String downloadUrl = selected.get("browser_download_url").getAsString();
            java.net.URI uri = java.net.URI.create(downloadUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"github.com".equalsIgnoreCase(uri.getHost())
                    || !uri.getPath().startsWith("/OJustJakeO/AutoMarket/releases/download/")) {
                throw new IllegalStateException("Release asset URL is not an approved AutoMarket GitHub download.");
            }

            if (!selected.has("digest") || selected.get("digest").isJsonNull()) {
                throw new IllegalStateException("GitHub did not provide a SHA-256 digest for this release asset; refusing an unverifiable update.");
            }
            String digest = selected.get("digest").getAsString();
            if (!digest.matches("sha256:[0-9a-fA-F]{64}")) {
                throw new IllegalStateException("GitHub returned an invalid SHA-256 digest for the release asset.");
            }
            return new Release(version, tag, uri, expectedName, size, digest);
        } catch (Exception exception) {
            throw new IllegalStateException("Could not read the latest stable release: " + exception.getMessage(), exception);
        }
    }

    private CompletableFuture<Void> downloadRelease(Release release) {
        plugin.getLogger().info("AutoMarket update " + release.version + " is available. Downloading the stable JAR...");
        var request = java.net.http.HttpRequest.newBuilder(release.downloadUri)
                .timeout(Duration.ofMinutes(2))
                .header("User-Agent", "AutoMarket-Updater")
                .header("Accept", "application/octet-stream")
                .GET()
                .build();

        return client.sendAsync(request, java.net.http.HttpResponse.BodyHandlers.ofInputStream())
                .thenAccept(response -> {
                    if (response.statusCode() != 200) {
                        try { response.body().close(); } catch (Exception ignored) { }
                        throw new IllegalStateException("GitHub asset download returned HTTP " + response.statusCode());
                    }
                    try (InputStream stream = response.body()) {
                        byte[] bytes = stream.readNBytes(Math.toIntExact(release.size) + 1);
                        if (bytes.length != release.size) {
                            throw new IllegalStateException("Downloaded JAR size did not match the published release asset.");
                        }
                        verifyDigest(bytes, release.digest);
                        stageUpdate(bytes, release);
                    } catch (Exception exception) {
                        throw new IllegalStateException("Could not safely read the downloaded release JAR: " + exception.getMessage(), exception);
                    }
                });
    }

    private void verifyDigest(byte[] bytes, String digest) {
        if (digest == null || !digest.matches("sha256:[0-9a-fA-F]{64}")) {
            throw new IllegalStateException("A valid GitHub SHA-256 digest is required; refusing to install an unverifiable JAR.");
        }
        try {
            byte[] actual = MessageDigest.getInstance("SHA-256").digest(bytes);
            String hex = HexFormat.of().formatHex(actual);
            if (!hex.equalsIgnoreCase(digest.substring("sha256:".length()))) {
                throw new IllegalStateException("Downloaded JAR SHA-256 does not match GitHub's published digest.");
            }
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable in this Java runtime.", exception);
        }
    }

    private void stageUpdate(byte[] bytes, Release release) {
        Path temporary = null;
        try {
            File loadedFile = plugin.getPluginJarFile();
            if (loadedFile == null || !loadedFile.isFile()) {
                throw new IllegalStateException("Could not locate the currently loaded AutoMarket JAR.");
            }
            Path updateFolder = Bukkit.getUpdateFolderFile().toPath();
            Files.createDirectories(updateFolder);
            Path target = updateFolder.resolve(loadedFile.getName());
            temporary = Files.createTempFile(updateFolder, "automarket-update-", ".tmp");
            Files.write(temporary, bytes);
            validateJar(temporary, release.version);

            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            cleanupOldPluginJars();
            try {
                Path noticeFile = plugin.getDataFolder().toPath().resolve("pending-update-notice.txt");
                Files.createDirectories(plugin.getDataFolder().toPath());
                Files.writeString(noticeFile, release.version, StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                        java.nio.file.StandardOpenOption.WRITE);
            } catch (Exception noticeException) {
                plugin.getLogger().warning("Update was staged, but the OP notification could not be saved: " + noticeException.getMessage());
            }
            plugin.getLogger().info("AutoMarket " + release.version + " has been staged. It will replace the current JAR on the next server restart.");
        } catch (Exception exception) {
            throw new IllegalStateException("Could not stage AutoMarket update: " + exception.getMessage(), exception);
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (Exception ignored) { }
            }
        }
    }

    private void validateJar(Path jarPath, String expectedVersion) throws Exception {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            JarEntry descriptor = jar.getJarEntry("plugin.yml");
            if (descriptor == null) throw new IllegalStateException("Downloaded file is not a Bukkit plugin JAR (plugin.yml is missing).");
            YamlConfiguration metadata;
            try (InputStreamReader reader = new InputStreamReader(jar.getInputStream(descriptor), StandardCharsets.UTF_8)) {
                metadata = YamlConfiguration.loadConfiguration(reader);
            }
            if (!"AutoMarket".equals(metadata.getString("name"))
                    || !"com.weejoe.automarket.AutoMarketPlugin".equals(metadata.getString("main"))
                    || !expectedVersion.equals(metadata.getString("version"))) {
                throw new IllegalStateException("Downloaded JAR does not contain the expected AutoMarket plugin metadata.");
            }
            if (jar.getJarEntry("com/weejoe/automarket/AutoMarketPlugin.class") == null) {
                throw new IllegalStateException("Downloaded JAR is missing the AutoMarket main class.");
            }
        }
    }

    private void cleanupOldPluginJars() {
        File pluginFolder = plugin.getDataFolder().getParentFile();
        File activeJar = plugin.getPluginJarFile();
        if (pluginFolder == null || !pluginFolder.isDirectory() || activeJar == null) return;
        File[] files = pluginFolder.listFiles((directory, name) ->
                OWNED_JAR_PATTERN.matcher(name).matches()
                        && !name.equalsIgnoreCase(activeJar.getName()));
        if (files == null) return;
        for (File file : files) {
            try {
                if (file.delete()) plugin.getLogger().info("Removed obsolete AutoMarket JAR: " + file.getName());
                else plugin.getLogger().warning("Could not remove obsolete AutoMarket JAR: " + file.getName());
            } catch (SecurityException exception) {
                plugin.getLogger().warning("Could not remove obsolete AutoMarket JAR " + file.getName() + ": " + exception.getMessage());
            }
        }
    }

    static int compareVersions(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.replaceFirst("^[vV]", "").split("\\.");
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            long av = i < a.length ? Long.parseLong(a[i]) : 0;
            long bv = i < b.length ? Long.parseLong(b[i]) : 0;
            int comparison = Long.compare(av, bv);
            if (comparison != 0) return comparison;
        }
        return 0;
    }

    private String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    private record Release(String version, String tag, java.net.URI downloadUri,
                           String assetName, long size, String digest) { }
}
