package com.ayush.blazeclaims;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class WorldGuardRegionManager {

    public record RegionMessageData(String regionId, boolean enabled, String title, String subtitle, String actionbar) {}

    private final BlazeClaims plugin;
    private boolean hookActive = false;
    private BukkitTask syncTask;

    public WorldGuardRegionManager(BlazeClaims plugin) {
        this.plugin = plugin;
    }

    public void init() {
        try {
            if (!plugin.getConfig().getBoolean("worldguard.enabled", true)) {
                plugin.getLogger().info("WorldGuard integration is disabled in config.yml.");
                return;
            }

            Plugin wgPlugin = Bukkit.getPluginManager().getPlugin("WorldGuard");
            if (wgPlugin == null || !wgPlugin.isEnabled()) {
                plugin.getLogger().info("WorldGuard not found. Running BLAZECLAIMS in standalone mode.");
                return;
            }

            Class.forName("com.sk89q.worldguard.WorldGuard");
            this.hookActive = true;
            plugin.getLogger().info("WorldGuard detected! Auto-region file sync enabled.");
            syncAllRegions();
            startSyncTask();
        } catch (Throwable t) {
            this.hookActive = false;
            plugin.getLogger().warning("Could not hook WorldGuard safely: " + t.getMessage());
        }
    }

    public void shutdown() {
        try {
            if (syncTask != null) {
                syncTask.cancel();
                syncTask = null;
            }
        } catch (Exception ignored) {
        }
    }

    public boolean isHookActive() {
        return hookActive;
    }

    private void startSyncTask() {
        int seconds = Math.max(3, plugin.getConfig().getInt("worldguard.sync-interval-seconds", 5));
        long periodTicks = seconds * 20L;
        this.syncTask = Bukkit.getScheduler().runTaskTimer(plugin, this::syncAllRegions, periodTicks, periodTicks);
    }

    private File getRegionsFolder() {
        String folderName = plugin.getConfig().getString("worldguard.region-folder", "regions");
        if (folderName == null || folderName.isBlank()) {
            folderName = "regions";
        }
        File folder = new File(plugin.getDataFolder(), folderName);
        if (!folder.exists()) {
            folder.mkdirs();
        }
        return folder;
    }

    public void syncAllRegions() {
        if (!hookActive || !plugin.getConfig().getBoolean("worldguard.auto-generate-region-files", true)) {
            return;
        }

        try {
            Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard");
            Object wgInstance = wgClass.getMethod("getInstance").invoke(null);
            Object platform = wgClass.getMethod("getPlatform").invoke(wgInstance);
            Object container = platform.getClass().getMethod("getRegionContainer").invoke(platform);

            Class<?> bukkitAdapterClass = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter");
            Method adaptWorldMethod = bukkitAdapterClass.getMethod("adapt", World.class);
            Method getManagerMethod = container.getClass().getMethod("get", Class.forName("com.sk89q.worldedit.world.World"));

            for (World world : Bukkit.getWorlds()) {
                if (world == null) continue;
                Object adaptedWorld = adaptWorldMethod.invoke(null, world);
                Object regionManager = getManagerMethod.invoke(container, adaptedWorld);
                if (regionManager == null) continue;

                @SuppressWarnings("unchecked")
                Map<String, Object> regions = (Map<String, Object>) regionManager.getClass().getMethod("getRegions").invoke(regionManager);
                if (regions == null) continue;

                for (String regionId : regions.keySet()) {
                    if (regionId == null || regionId.isBlank() || regionId.equalsIgnoreCase("__global__")) {
                        continue;
                    }
                    ensureRegionFile(regionId);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void ensureRegionFile(String regionId) {
        if (regionId == null || regionId.isBlank()) return;
        String safeName = sanitizeFileName(regionId);
        File file = new File(getRegionsFolder(), safeName + ".yml");
        if (file.exists()) {
            return;
        }

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("region-id", regionId);
        yaml.set("enabled", true);
        yaml.set("title", "<gold><bold>" + regionId.toUpperCase(Locale.ROOT) + "</bold></gold>");
        yaml.set("subtitle", "<green>You're in safe zone</green>");
        yaml.set("actionbar", "<aqua>Region: <white>" + regionId + "</white></aqua>");

        try {
            yaml.save(file);
            plugin.getLogger().info("Created region message file: regions/" + safeName + ".yml");
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to create region file for " + regionId + ": " + e.getMessage());
        }
    }

    public RegionMessageData getRegionAt(Location location) {
        if (!hookActive || location == null || location.getWorld() == null) {
            return null;
        }

        try {
            Class<?> wgClass = Class.forName("com.sk89q.worldguard.WorldGuard");
            Object wgInstance = wgClass.getMethod("getInstance").invoke(null);
            Object platform = wgClass.getMethod("getPlatform").invoke(wgInstance);
            Object container = platform.getClass().getMethod("getRegionContainer").invoke(platform);

            Class<?> bukkitAdapterClass = Class.forName("com.sk89q.worldedit.bukkit.BukkitAdapter");
            Object adaptedWorld = bukkitAdapterClass.getMethod("adapt", World.class).invoke(null, location.getWorld());
            Object regionManager = container.getClass().getMethod("get", Class.forName("com.sk89q.worldedit.world.World")).invoke(container, adaptedWorld);
            if (regionManager == null) {
                return null;
            }

            Object blockVector = bukkitAdapterClass.getMethod("asBlockVector", Location.class).invoke(null, location);
            Object applicableSet = regionManager.getClass()
                    .getMethod("getApplicableRegions", Class.forName("com.sk89q.worldedit.math.BlockVector3"))
                    .invoke(regionManager, blockVector);

            @SuppressWarnings("unchecked")
            Set<Object> regions = (Set<Object>) applicableSet.getClass().getMethod("getRegions").invoke(applicableSet);
            if (regions == null || regions.isEmpty()) {
                return null;
            }

            Object highestRegion = null;
            int highestPriority = Integer.MIN_VALUE;

            for (Object region : regions) {
                if (region == null) continue;
                String id = (String) region.getClass().getMethod("getId").invoke(region);
                if (id == null || id.isBlank() || id.equalsIgnoreCase("__global__")) continue;

                int priority = (int) region.getClass().getMethod("getPriority").invoke(region);
                if (highestRegion == null || priority > highestPriority) {
                    highestRegion = region;
                    highestPriority = priority;
                }
            }

            if (highestRegion == null) {
                return null;
            }

            String regionId = (String) highestRegion.getClass().getMethod("getId").invoke(highestRegion);
            ensureRegionFile(regionId);

            File file = new File(getRegionsFolder(), sanitizeFileName(regionId) + ".yml");
            if (!file.exists()) {
                return null;
            }

            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            boolean enabled = yaml.getBoolean("enabled", true);
            if (!enabled) {
                return null;
            }

            String title = yaml.getString("title", "<gold><bold>" + regionId.toUpperCase(Locale.ROOT) + "</bold></gold>");
            String subtitle = yaml.getString("subtitle", "<green>You're in safe zone</green>");
            String actionbar = yaml.getString("actionbar", "");

            return new RegionMessageData(regionId, true, title, subtitle, actionbar);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String sanitizeFileName(String input) {
        return input.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
                 }
                  
