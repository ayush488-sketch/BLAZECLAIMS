package com.ayush.blazeclaims;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Particle;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class BlazeClaims extends JavaPlugin implements TabCompleter {

    private record PendingInvite(String landId, UUID inviterId, long expiresAt) {}
    private record PendingUnclaim(String commandUsed, long expiresAt) {}

    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private final DecimalFormat moneyFormat = new DecimalFormat("0.00");

    private YamlConfiguration messagesConfig;
    private File messagesFile;
    private ClaimManager claimManager;
    private StorageManager storageManager;
    private WorldGuardRegionManager regionManager;
    private VaultHook vaultHook;
    private LandGuiManager guiManager;
    private Map<String, Boolean> defaultFlags;

    private final Map<UUID, PendingInvite> pendingInvites = new HashMap<>();
    private final Map<UUID, PendingUnclaim> pendingUnclaims = new HashMap<>();
    private final Map<UUID, BukkitTask> activeBorders = new HashMap<>();
    private final Set<UUID> particlesDisabledPlayers = new HashSet<>();
    private final Set<UUID> landFlyPlayers = new HashSet<>();
    private BukkitTask upkeepTask;

    @Override
    public void onEnable() {
        try {
            saveDefaultConfig();
            loadMessagesFile();
            loadDefaultFlags();

            this.claimManager = new ClaimManager(this);
            this.claimManager.loadClaims();

            this.storageManager = new StorageManager(this);
            this.vaultHook = new VaultHook(this);
            this.vaultHook.init();

            this.regionManager = new WorldGuardRegionManager(this);
            this.regionManager.init();

            this.guiManager = new LandGuiManager(this);

            getServer().getPluginManager().registerEvents(new LandProtectionListener(this), this);
            getServer().getPluginManager().registerEvents(this.guiManager, this);
            getServer().getPluginManager().registerEvents(this.storageManager, this);

            if (getCommand("lands") != null) {
                getCommand("lands").setTabCompleter(this);
            }

            startUpkeepTask();
            getLogger().info("BLAZECLAIMS enabled successfully.");
        } catch (Exception ex) {
            getLogger().severe("Failed to initialize BLAZECLAIMS cleanly: " + ex.getMessage());
        }
    }

    @Override
    public void onDisable() {
        try {
            if (upkeepTask != null) {
                upkeepTask.cancel();
                upkeepTask = null;
            }
            for (BukkitTask task : activeBorders.values()) {
                if (task != null) task.cancel();
            }
            activeBorders.clear();

            if (regionManager != null) {
                regionManager.shutdown();
            }
            if (storageManager != null) {
                storageManager.saveAllOpenStorages();
            }
            if (claimManager != null) {
                claimManager.saveClaims();
            }
            getLogger().info("BLAZECLAIMS disabled and saved all data.");
        } catch (Exception ex) {
            getLogger().warning("Error during BLAZECLAIMS shutdown: " + ex.getMessage());
        }
    }

    private void startUpkeepTask() {
        try {
            if (upkeepTask != null) {
                upkeepTask.cancel();
            }
            if (!getConfig().getBoolean("settings.upkeep-enabled", true)) {
                return;
            }
            int intervalSeconds = Math.max(60, getConfig().getInt("settings.upkeep-interval-seconds", 3600));
            long periodTicks = intervalSeconds * 20L;
            this.upkeepTask = Bukkit.getScheduler().runTaskTimer(this, this::runUpkeepCycle, periodTicks, periodTicks);
        } catch (Exception ignored) {
        }
    }

    private void runUpkeepCycle() {
        try {
            if (!getConfig().getBoolean("settings.upkeep-enabled", true) || claimManager == null) {
                return;
            }
            double costPerChunk = Math.max(0.0, getConfig().getDouble("settings.upkeep-cost-per-chunk", 10.0));
            if (costPerChunk <= 0.0) return;

            for (LandData land : claimManager.getAllLands()) {
                if (land == null || land.getChunkKeys().isEmpty()) continue;
                double totalCost = land.getChunkKeys().size() * costPerChunk;
                String costText = formatMoney(totalCost);
                if (land.withdrawBank(totalCost)) {
                    Player ownerOnline = land.getOwner() != null ? Bukkit.getPlayer(land.getOwner()) : null;
                    if (ownerOnline != null && ownerOnline.isOnline()) {
                        ownerOnline.sendMessage(msg(getMessageRaw("claiming.upkeep-charged", "<yellow>Land <white>{land}</white> upkeep of <red>${cost}</red> deducted from bank.")
                                .replace("{land}", land.getLandName())
                                .replace("{cost}", costText)));
                    }
                } else {
                    Player ownerOnline = land.getOwner() != null ? Bukkit.getPlayer(land.getOwner()) : null;
                    if (ownerOnline != null && ownerOnline.isOnline()) {
                        ownerOnline.sendMessage(msg(getMessageRaw("claiming.upkeep-warning", "<red>Warning: Land <white>{land}</white> could not pay upkeep of <white>${cost}</white>!")
                                .replace("{land}", land.getLandName())
                                .replace("{cost}", costText)));
                    }
                }
            }
            if (getConfig().getBoolean("settings.auto-save-on-change", true)) {
                claimManager.saveClaims();
            }
        } catch (Exception ignored) {
        }
    }

    public void loadMessagesFile() {
        try {
            if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
                return;
            }
            this.messagesFile = new File(getDataFolder(), "messages.yml");
            if (!messagesFile.exists()) {
                saveResource("messages.yml", false);
            }
            this.messagesConfig = YamlConfiguration.loadConfiguration(messagesFile);
        } catch (Exception ex) {
            getLogger().warning("Could not load messages.yml, using defaults: " + ex.getMessage());
            this.messagesConfig = new YamlConfiguration();
        }
    }

    public String getMessageRaw(String path, String fallback) {
        if (messagesConfig == null || path == null) {
            return fallback != null ? fallback : "";
        }
        String val = messagesConfig.getString(path);
        return val != null ? val : (fallback != null ? fallback : "");
    }

    private void loadDefaultFlags() {
        defaultFlags = new HashMap<>();
        defaultFlags.put("pvp", false);
        defaultFlags.put("explosions", false);
        defaultFlags.put("fire-spread", false);
        defaultFlags.put("mob-spawn", true);
        defaultFlags.put("mob-griefing", false);
        defaultFlags.put("container-access", false);
        defaultFlags.put("door-interact", false);
        defaultFlags.put("combat", true);

        ConfigurationSection sec = getConfig().getConfigurationSection("default-flags");
        if (sec != null) {
            for (String key : sec.getKeys(false)) {
                if (key != null && !key.isBlank()) {
                    defaultFlags.put(key.toLowerCase(Locale.ROOT), sec.getBoolean(key));
                }
            }
        }
    }

    public Map<String, Boolean> getDefaultFlags() {
        return defaultFlags;
    }

    public ClaimManager getClaimManager() {
        return claimManager;
    }

    public StorageManager getStorageManager() {
        return storageManager;
    }

    public WorldGuardRegionManager getRegionManager() {
        return regionManager;
    }

    public LandGuiManager getGuiManager() {
        return guiManager;
    }

    public String formatMoney(double amount) {
        if (Double.isNaN(amount) || Double.isInfinite(amount)) return "0.00";
        return moneyFormat.format(Math.max(0.0, amount));
    }

    public Component msg(String raw) {
        String prefix = getMessageRaw("prefix", "<gradient:#ff6a00:#ffcc00><bold>BLAZECLAIMS</bold></gradient> <dark_gray>»</dark_gray> ");
        try {
            return miniMessage.deserialize(prefix + (raw != null ? raw : ""));
        } catch (Exception e) {
            return Component.text("[BLAZECLAIMS] " + (raw != null ? raw : ""));
        }
    }

    public Component rawComponent(String raw) {
        try {
            return miniMessage.deserialize(raw != null ? raw : "");
        } catch (Exception e) {
            return Component.text(raw != null ? raw : "");
        }
    }

    public Particle resolveParticle() {
        String configured = getConfig().getString("settings.border-particle-type", "HAPPY_VILLAGER");
        if (configured == null || configured.isBlank()) {
            return Particle.HAPPY_VILLAGER;
        }
        try {
            return Particle.valueOf(configured.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return Particle.HAPPY_VILLAGER;
        }
    }

    public boolean isParticlesEnabled(UUID playerId) {
        return playerId != null && !particlesDisabledPlayers.contains(playerId);
    }

    public void setParticlesEnabled(UUID playerId, boolean enabled) {
        if (playerId == null) return;
        if (enabled) {
            particlesDisabledPlayers.remove(playerId);
        } else {
            particlesDisabledPlayers.add(playerId);
        }
    }

    public void showChunkBorder(Player player, Chunk chunk) {
        if (player == null || chunk == null || !player.isOnline()) return;
        disableChunkBorder(player.getUniqueId());

        if (!isParticlesEnabled(player.getUniqueId())) {
            return;
        }

        int seconds = Math.max(2, Math.min(30, getConfig().getInt("settings.border-particle-seconds", 10)));
        Particle particle = resolveParticle();
        int minX = chunk.getX() * 16;
        int minZ = chunk.getZ() * 16;
        int maxX = minX + 16;
        int maxZ = minZ + 16;
        double y = player.getLocation().getY() + 1.0;

        final int[] ticks = {0};
        final int maxTicks = seconds * 2;

        BukkitTask task = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (!player.isOnline() || ticks[0] >= maxTicks || !isParticlesEnabled(player.getUniqueId())) {
                disableChunkBorder(player.getUniqueId());
                return;
            }
            for (int i = 0; i <= 16; i += 2) {
                player.spawnParticle(particle, minX + i, y, minZ, 1, 0, 0, 0, 0);
                player.spawnParticle(particle, minX + i, y, maxZ, 1, 0, 0, 0, 0);
                player.spawnParticle(particle, minX, y, minZ + i, 1, 0, 0, 0, 0);
                player.spawnParticle(particle, maxX, y, minZ + i, 1, 0, 0, 0, 0);
            }
            ticks[0]++;
        }, 0L, 10L);

        activeBorders.put(player.getUniqueId(), task);
    }

    public void disableChunkBorder(UUID playerId) {
        if (playerId == null) return;
        BukkitTask task = activeBorders.remove(playerId);
        if (task != null) {
            task.cancel();
        }
    }

    public void setLandFly(Player player, boolean enable) {
        if (player == null || !player.isOnline()) return;
        if (enable) {
            LandData current = claimManager.getClaim(player.getLocation().getChunk());
            boolean allowed = player.hasPermission("blazeclaims.admin")
                    || (current != null && current.isTrusted(player.getUniqueId()));
            if (!allowed) {
                player.sendMessage(msg(getMessageRaw("toggles.fly-not-allowed", "<red>You can only fly inside your own or trusted land!")));
                return;
            }
            landFlyPlayers.add(player.getUniqueId());
            player.setAllowFlight(true);
            player.setFlying(true);
            player.sendMessage(msg(getMessageRaw("toggles.fly-enabled", "<green>Land fly enabled!")));
        } else {
            landFlyPlayers.remove(player.getUniqueId());
            if (!player.hasPermission("blazeclaims.admin")) {
                player.setFlying(false);
                player.setAllowFlight(false);
            }
            player.sendMessage(msg(getMessageRaw("toggles.fly-disabled", "<yellow>Land fly disabled.")));
        }
    }

    public boolean isLandFlyActive(UUID playerId) {
        return playerId != null && landFlyPlayers.contains(playerId);
    }

    private void teleportWithWarmup(Player player, Location destination, String successMessage) {
        if (player == null || destination == null || destination.getWorld() == null) return;
        int warmup = Math.max(0, getConfig().getInt("settings.teleport-warmup-seconds", 3));
        if (warmup <= 0 || player.hasPermission("blazeclaims.admin")) {
            player.teleport(destination);
            player.sendMessage(msg(successMessage));
            return;
        }

        player.sendMessage(msg(getMessageRaw("claiming.teleport-warmup", "<yellow>Teleporting in <white>{seconds}s</white>... Do not move!")
                .replace("{seconds}", String.valueOf(warmup))));

        Location startLoc = player.getLocation().clone();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!player.isOnline()) return;
            if (player.getLocation().distanceSquared(startLoc) > 1.5) {
                player.sendMessage(msg(getMessageRaw("claiming.teleport-cancelled", "<red>Teleport cancelled because you moved!")));
                return;
            }
            player.teleport(destination);
            player.sendMessage(msg(successMessage));
        }, warmup * 20L);
    }

    private void sendHelp(Player player) {
        player.sendMessage(rawComponent(getMessageRaw("help.header", "<gold><bold>=== BLAZECLAIMS COMMANDS ===</bold></gold>")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-claim", "<yellow>/land claim <gray>| <white>/claim <gray>- Claim current chunk")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-create", "<yellow>/land create <name> <gray>| <white>delete <name> <gray>| <white>info <gray>- Manage named lands")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-unclaim", "<yellow>/land unclaim <gray>| <white>unclaim all <gray>| <white>unclaim confirm")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-trust", "<yellow>/trust <player> <gray>| <white>/trust accept <gray>| <white>/land members <gray>| <white>role <player> <role>")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-ban", "<yellow>/land ban <player> <gray>| <white>/lands unban <player> <gray>| <white>/land leave <name>")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-warps", "<yellow>/land setwarp <name> <gray>| <white>/land warps <gray>| <white>/land warp <name> <gray>| <white>spawn <gray>| <white>setspawn")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-storage-bank", "<yellow>/land storage <gray>| <white>/bank <gray>| <white>/bank add/take/money <amount>")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-flags", "<yellow>/lands settings <gray>| <white>/land flags <gray>| <white>/land pvp/mobs/explosion/combat")));
        player.sendMessage(rawComponent(getMessageRaw("help.line-misc", "<yellow>/lands border show/disable <gray>| <white>particles on/off <gray>| <white>fly [disable] <gray>| <white>baltop")));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (sender == null || command == null) return false;
            String cmdName = command.getName().toLowerCase(Locale.ROOT);
            String usedLabel = (label != null && !label.isBlank()) ? label.toLowerCase(Locale.ROOT) : cmdName;
            if (!cmdName.equals("lands") && !cmdName.equals("land") && !cmdName.equals("claim") && !cmdName.equals("claims") && !cmdName.equals("unclaim") && !cmdName.equals("trust") && !cmdName.equals("bank") && !cmdName.equals("fly")) {
                return false;
            }

            if (!(sender instanceof Player player)) {
                sender.sendMessage(getMessageRaw("commands.players-only", "Only players can use this command."));
                return true;
            }

            if (!player.hasPermission("blazeclaims.use")) {
                player.sendMessage(msg(getMessageRaw("commands.no-permission", "<red>You do not have permission to do that!")));
                return true;
            }

            String[] effectiveArgs = normalizeArgs(usedLabel, args);
            if (effectiveArgs.length == 0) {
                sendHelp(player);
                return true;
            }

            String sub = effectiveArgs[0].toLowerCase(Locale.ROOT);
            Chunk chunk = player.getLocation().getChunk();
            LandData chunkLand = claimManager.getClaim(chunk);
            boolean isAdmin = player.hasPermission("blazeclaims.admin");
            boolean allowBypass = getConfig().getBoolean("settings.allow-admin-bypass", true) && isAdmin;
            boolean autoSave = getConfig().getBoolean("settings.auto-save-on-change", true);

            switch (sub) {
                case "help" -> sendHelp(player);

                case "reload" -> {
                    if (!isAdmin) {
                        player.sendMessage(msg(getMessageRaw("commands.admin-only", "<red>Only operators or admins can run this command!")));
                        return true;
                    }
                    reloadConfig();
                    loadMessagesFile();
                    loadDefaultFlags();
                    claimManager.loadClaims();
                    if (regionManager != null) {
                        regionManager.syncAllRegions();
                    }
                    startUpkeepTask();
                    player.sendMessage(msg(getMessageRaw("commands.reloaded", "<green>BLAZECLAIMS configuration, messages, claims, and region files reloaded!")));
                }

                case "create" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land create <landName>"));
                        return true;
                    }
                    LandData created = claimManager.createNamedLand(player.getUniqueId(), effectiveArgs[1]);
                    if (created == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.already-claimed", "<red>A land with that name already exists!")));
                        return true;
                    }
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("claiming.land-created", "<green>Created land <white>{land}</white>!")
                            .replace
