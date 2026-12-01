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
import org.bukkit.command.PluginCommand;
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

            registerCommandExecutor("lands");
            registerCommandExecutor("land");
            registerCommandExecutor("claim");
            registerCommandExecutor("claims");
            registerCommandExecutor("unclaim");
            registerCommandExecutor("trust");
            registerCommandExecutor("bank");
            registerCommandExecutor("fly");

            startUpkeepTask();
            getLogger().info("BLAZECLAIMS enabled successfully.");
        } catch (Exception ex) {
            getLogger().severe("Failed to initialize BLAZECLAIMS cleanly: " + ex.getMessage());
        }
    }

    private void registerCommandExecutor(String name) {
        PluginCommand cmd = getCommand(name);
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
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
            int maxMissed = Math.max(1, getConfig().getInt("settings.upkeep-missed-cycles-before-unclaim", 3));

            for (LandData land : new ArrayList<>(claimManager.getAllLands())) {
                if (land == null || land.getChunkKeys().isEmpty()) continue;
                double totalCost = land.getChunkKeys().size() * costPerChunk;
                String costText = formatMoney(totalCost);
                Player ownerOnline = land.getOwner() != null ? Bukkit.getPlayer(land.getOwner()) : null;

                if (land.withdrawBank(totalCost)) {
                    land.resetMissedUpkeepCycles();
                    if (ownerOnline != null && ownerOnline.isOnline()) {
                        ownerOnline.sendMessage(msg(getMessageRaw("claiming.upkeep-charged", "<yellow>Land <white>{land}</white> upkeep of <red>${cost}</red> deducted from bank.")
                                .replace("{land}", land.getLandName())
                                .replace("{cost}", costText)));
                    }
                } else {
                    land.incrementMissedUpkeepCycles();
                    if (land.getMissedUpkeepCycles() >= maxMissed) {
                        String expiredName = land.getLandName();
                        claimManager.expireLandClaims(land);
                        if (ownerOnline != null && ownerOnline.isOnline()) {
                            ownerOnline.sendMessage(msg(getMessageRaw("claiming.upkeep-expired", "<red>Land <white>{land}</white> lost its claims due to unpaid upkeep!")
                                    .replace("{land}", expiredName)));
                        }
                    } else if (ownerOnline != null && ownerOnline.isOnline()) {
                        ownerOnline.sendMessage(msg(getMessageRaw("claiming.upkeep-warning", "<red>Warning: Land <white>{land}</white> missed upkeep (<white>${cost}</white>)! Strike <white>{missed}/{max}</white>.")
                                .replace("{land}", land.getLandName())
                                .replace("{cost}", costText)
                                .replace("{missed}", String.valueOf(land.getMissedUpkeepCycles()))
                                .replace("{max}", String.valueOf(maxMissed))));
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
        player.sendMessage(rawComponent(getMessageRaw("help.line-create", "<yellow>/land create <name> <gray>| <white>delete <name> <gray>| <white>rename <newName> <gray>| <white>transfer <player> <gray>| <white>info")));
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

            if (!(sender instanceof Player player)) {
                sender.sendMessage(getMessageRaw("commands.players-only", "Only players can use this command."));
                return true;
            }

            if (!player.hasPermission("blazeclaims.use")) {
                player.sendMessage(msg(getMessageRaw("commands.no-permission", "<red>You do not have permission to do that!")));
                return true;
            }

            String[] effectiveArgs = normalizeArgs(cmdName, args);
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
                        player.sendMessage(msg(getMessageRaw("claiming.name-taken", "<red>A land with name <white>{land}</white> already exists!")
                                .replace("{land}", effectiveArgs[1])));
                        return true;
                    }
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("claiming.land-created", "<green>Created land <white>{land}</white>!")
                            .replace("{land}", created.getLandName())));
                }

                case "rename" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land rename <newName>"));
                        return true;
                    }
                    LandData target = resolveEditableLand(player, chunk, allowBypass, LandData.LandAction.MANAGE_SETTINGS);
                    if (target == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    if (!claimManager.renameLand(target, effectiveArgs[1])) {
                        player.sendMessage(msg(getMessageRaw("claiming.name-taken", "<red>A land with name <white>{land}</white> already exists!")
                                .replace("{land}", effectiveArgs[1])));
                        return true;
                    }
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("claiming.land-renamed", "<green>Renamed land to <white>{land}</white>!")
                            .replace("{land}", target.getLandName())));
                }

                case "transfer" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land transfer <playerName>"));
                        return true;
                    }
                    LandData target = chunkLand != null ? chunkLand : claimManager.getLandsByOwner(player.getUniqueId()).stream().findFirst().orElse(null);
                    if (target == null || (!player.getUniqueId().equals(target.getOwner()) && !allowBypass)) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    OfflinePlayer newOwner = resolveOfflinePlayer(effectiveArgs[1]);
                    target.setOwner(newOwner.getUniqueId());
                    if (autoSave) claimManager.saveClaims();
                    String ownerLabel = newOwner.getName() != null ? newOwner.getName() : effectiveArgs[1];
                    player.sendMessage(msg(getMessageRaw("claiming.land-transferred", "<gold>Transferred ownership of <white>{land}</white> to <white>{owner}</white>!")
                            .replace("{land}", target.getLandName())
                            .replace("{owner}", ownerLabel)));
                }

                case "delete" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land delete <landName>"));
                        return true;
                    }
                    LandData target = claimManager.getLandByName(effectiveArgs[1]);
                    if (target == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.land-not-found", "<red>Land <white>{land}</white> was not found!")
                                .replace("{land}", effectiveArgs[1])));
                        return true;
                    }
                    if (!player.getUniqueId().equals(target.getOwner()) && !allowBypass) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    claimManager.deleteLandByName(target.getLandName());
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("claiming.land-deleted", "<yellow>Deleted land <white>{land}</white> and removed its claims.")
                            .replace("{land}", target.getLandName())));
                }

                case "claim" -> {
                    if (chunkLand != null) {
                        player.sendMessage(msg(getMessageRaw("claiming.already-claimed", "<red>This chunk is already claimed by <white>{owner}</white> (<white>{land}</white>)!")
                                .replace("{owner}", getOwnerName(chunkLand.getOwner()))
                                .replace("{land}", chunkLand.getLandName())));
                        return true;
                    }
                    int limit = getConfig().getInt("settings.default-claim-limit", 10);
                    if (!allowBypass && claimManager.countPlayerClaims(player.getUniqueId()) >= limit) {
                        player.sendMessage(msg(getMessageRaw("claiming.limit-reached", "<red>You have reached your maximum claim limit of <white>{limit}</white>!")
                                .replace("{limit}", String.valueOf(limit))));
                        return true;
                    }
                    claimManager.claimChunk(chunk, player.getUniqueId(), player.getName());
                    if (autoSave) claimManager.saveClaims();
                    LandData claimedLand = claimManager.getClaim(chunk);
                    String landLabel = claimedLand != null ? claimedLand.getLandName() : player.getName();
                    player.sendMessage(msg(getMessageRaw("claiming.claimed", "<green>Claimed this chunk for <white>{land}</white>!")
                            .replace("{land}", landLabel)));
                    showChunkBorder(player, chunk);
                }

                case "unclaim" -> {
                    if (effectiveArgs.length >= 2 && effectiveArgs[1].equalsIgnoreCase("all")) {
                        int count = claimManager.countPlayerClaims(player.getUniqueId());
                        int seconds = Math.max(5, getConfig().getInt("settings.confirm-timeout-seconds", 20));
                        String confirmCmd = usedLabel.equals("unclaim") ? "unclaim" : usedLabel + " unclaim";
                        pendingUnclaims.put(player.getUniqueId(), new PendingUnclaim(confirmCmd, System.currentTimeMillis() + (seconds * 1000L)));
                        player.sendMessage(msg(getMessageRaw("claiming.confirm-required", "<gold>Warning: Type <white>/{cmd} confirm</white> within <white>{seconds}s</white> to unclaim all (<white>{count}</white> chunks)!")
                                .replace("{cmd}", confirmCmd)
                                .replace("{seconds}", String.valueOf(seconds))
                                .replace("{count}", String.valueOf(count))));
                        return true;
                    }

                    if (effectiveArgs.length >= 2 && effectiveArgs[1].equalsIgnoreCase("confirm")) {
                        PendingUnclaim pending = pendingUnclaims.remove(player.getUniqueId());
                        if (pending == null || System.currentTimeMillis() > pending.expiresAt()) {
                            player.sendMessage(msg(getMessageRaw("claiming.nothing-to-confirm", "<gray>You have no pending unclaim confirmation.")));
                            return true;
                        }
                        int removed = claimManager.unclaimAllForOwner(player.getUniqueId());
                        if (autoSave) claimManager.saveClaims();
                        player.sendMessage(msg(getMessageRaw("claiming.unclaimed-all", "<yellow>Unclaimed all <white>{count}</white> of your chunks.")
                                .replace("{count}", String.valueOf(removed))));
                        return true;
                    }

                    if (chunkLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-claimed", "<red>This chunk is not claimed!")));
                        return true;
                    }
                    if (!player.getUniqueId().equals(chunkLand.getOwner()) && !allowBypass) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    claimManager.unclaimChunk(chunk);
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("claiming.unclaimed", "<yellow>Unclaimed this chunk.")));
                }

                case "accept" -> {
                    PendingInvite inv = pendingInvites.remove(player.getUniqueId());
                    if (inv == null || System.currentTimeMillis() > inv.expiresAt()) {
                        player.sendMessage(msg(getMessageRaw("trust-and-ban.no-invite", "<red>You do not have any pending trust invite.")));
                        return true;
                    }
                    LandData targetLand = claimManager.getLandById(inv.landId());
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.land-not-found", "<red>Land was not found!")));
                        return true;
                    }
                    targetLand.trustPlayer(player.getUniqueId());
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("trust-and-ban.invite-accepted", "<green>You are now trusted in land <white>{land}</white>!")
                            .replace("{land}", targetLand.getLandName())));
                }

                case "trust" -> {
                    if (effectiveArgs.length >= 2 && effectiveArgs[1].equalsIgnoreCase("accept")) {
                        PendingInvite inv = pendingInvites.remove(player.getUniqueId());
                        if (inv == null || System.currentTimeMillis() > inv.expiresAt()) {
                            player.sendMessage(msg(getMessageRaw("trust-and-ban.no-invite", "<red>You do not have any pending trust invite.")));
                            return true;
                        }
                        LandData targetLand = claimManager.getLandById(inv.landId());
                        if (targetLand == null) {
                            player.sendMessage(msg(getMessageRaw("claiming.land-not-found", "<red>Land was not found!")));
                            return true;
                        }
                        targetLand.trustPlayer(player.getUniqueId());
                        if (autoSave) claimManager.saveClaims();
                        player.sendMessage(msg(getMessageRaw("trust-and-ban.invite-accepted", "<green>You are now trusted in land <white>{land}</white>!")
                                .replace("{land}", targetLand.getLandName())));
                        return true;
                    }
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg(getMessageRaw("trust-and-ban.trust-usage", "<yellow>Usage: /trust <playerName> or /trust accept")));
                        return true;
                    }
                    LandData targetLand = resolveEditableLand(player, chunk, allowBypass, LandData.LandAction.MANAGE_MEMBERS);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    OfflinePlayer target = resolveOfflinePlayer(effectiveArgs[1]);
                    pendingInvites.put(target.getUniqueId(), new PendingInvite(targetLand.getLandId(), player.getUniqueId(), System.currentTimeMillis() + 60_000L));
                    player.sendMessage(msg(getMessageRaw("trust-and-ban.invite-sent", "<green>Sent a land trust invite to <white>{player}</white>.")
                            .replace("{player}", target.getName() != null ? target.getName() : effectiveArgs[1])));
                    if (target.isOnline() && target.getPlayer() != null) {
                        target.getPlayer().sendMessage(msg(getMessageRaw("trust-and-ban.invite-received", "<gold><white>{inviter}</white> invited you to land <white>{land}</white>. Type <white>/trust accept</white>!")
                                .replace("{inviter}", player.getName())
                                .replace("{land}", targetLand.getLandName())));
                    }
                }

                case "untrust" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land untrust <playerName>"));
                        return true;
                    }
                    LandData targetLand = resolveEditableLand(player, chunk, allowBypass, LandData.LandAction.MANAGE_MEMBERS);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    OfflinePlayer target = resolveOfflinePlayer(effectiveArgs[1]);
                    targetLand.untrustPlayer(target.getUniqueId());
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("trust-and-ban.untrusted", "<yellow>Removed <white>{player}</white> from trusted members.")
                            .replace("{player}", target.getName() != null ? target.getName() : effectiveArgs[1])));
                }

                case "role" -> {
                    if (effectiveArgs.length < 3) {
                        player.sendMessage(msg(getMessageRaw("trust-and-ban.role-usage", "<yellow>Usage: /land role <playerName> <coowner|member|visitor>")));
                        return true;
                    }
                    LandData targetLand = resolveEditableLand(player, chunk, allowBypass, LandData.LandAction.MANAGE_MEMBERS);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    OfflinePlayer target = resolveOfflinePlayer(effectiveArgs[1]);
                    LandData.Role newRole;
                    try {
                        newRole = LandData.Role.valueOf(effectiveArgs[2].toUpperCase(Locale.ROOT));
                    } catch (IllegalArgumentException ex) {
                        player.sendMessage(msg(getMessageRaw("trust-and-ban.role-usage", "<yellow>Usage: /land role <playerName> <coowner|member|visitor>")));
                        return true;
                    }
                    targetLand.setRole(target.getUniqueId(), newRole);
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("trust-and-ban.role-updated", "<green>Updated <white>{player}</white>'s role in <white>{land}</white> to <aqua>{role}</aqua>.")
                            .replace("{player}", target.getName() != null ? target.getName() : effectiveArgs[1])
                            .replace("{land}", targetLand.getLandName())
                            .replace("{role}", newRole.name())));
                }

                case "ban" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land ban <playerName>"));
                        return true;
                    }
                    LandData targetLand = resolveEditableLand(player, chunk, allowBypass, LandData.LandAction.MANAGE_MEMBERS);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    OfflinePlayer target = resolveOfflinePlayer(effectiveArgs[1]);
                    targetLand.banPlayer(target.getUniqueId());
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("trust-and-ban.banned", "<red>Banned <white>{player}</white> from this land.")
                            .replace("{player}", target.getName() != null ? target.getName() : effectiveArgs[1])));
                }

                case "unban" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /lands unban <playerName>"));
                        return true;
                    }
                    LandData targetLand = resolveEditableLand(player, chunk, allowBypass, LandData.LandAction.MANAGE_MEMBERS);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    OfflinePlayer target = resolveOfflinePlayer(effectiveArgs[1]);
                    targetLand.unbanPlayer(target.getUniqueId());
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("trust-and-ban.unbanned", "<green>Unbanned <white>{player}</white> from this land.")
                            .replace("{player}", target.getName() != null ? target.getName() : effectiveArgs[1])));
                }

                case "members" -> {
                    LandData targetLand = chunkLand != null ? chunkLand : claimManager.getLandsForMember(player.getUniqueId()).stream().findFirst().orElse(null);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-claimed", "<red>This chunk is not claimed!")));
                        return true;
                    }
                    if (effectiveArgs.length >= 2 && effectiveArgs[1].equalsIgnoreCase("gui")) {
                        guiManager.openMembersMenu(player, targetLand);
                        return true;
                    }
                    List<String> names = new ArrayList<>();
                    for (UUID u : targetLand.getTrustedPlayers()) {
                        names.add(getOwnerName(u) + " [" + targetLand.getRole(u).name() + "]");
                    }
                    String joined = names.isEmpty() ? "None" : String.join(", ", names);
                                            player.sendMessage(msg(getMessageRaw("trust-and-ban.members-list", "<gold>Land <white>{land}</white> <gray>| Owner: <white>{owner}</white> <gray>| Trusted: <aqua>{trusted}</aqua>")
                            .replace("{land}", targetLand.getLandName())
                            .replace("{owner}", getOwnerName(targetLand.getOwner()))
                            .replace("{trusted}", joined)));
                }

                case "leave" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land leave <landName>"));
                        return true;
                    }
                    LandData targetLand = claimManager.getLandByName(effectiveArgs[1]);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.land-not-found", "<red>Land <white>{land}</white> was not found!")
                                .replace("{land}", effectiveArgs[1])));
                        return true;
                    }
                    if (player.getUniqueId().equals(targetLand.getOwner())) {
                        player.sendMessage(msg(getMessageRaw("claiming.cannot-leave-owner", "<red>Owners cannot leave their own land. Use <white>/land delete {land}</white> instead.")
                                .replace("{land}", targetLand.getLandName())));
                        return true;
                    }
                    targetLand.untrustPlayer(player.getUniqueId());
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("claiming.land-left", "<yellow>You left land <white>{land}</white>.")
                            .replace("{land}", targetLand.getLandName())));
                }

                case "setspawn" -> {
                    LandData targetLand = resolveEditableLand(player, chunk, allowBypass, LandData.LandAction.MANAGE_WARPS);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    targetLand.setSpawnLocation(player.getLocation());
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("claiming.spawn-set", "<green>Land spawn set to your current location!")));
                }

                case "spawn" -> {
                    LandData targetLand = chunkLand != null ? chunkLand : claimManager.getLandsForMember(player.getUniqueId()).stream().findFirst().orElse(null);
                    if (targetLand == null || targetLand.getSpawnLocation() == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.spawn-not-set", "<red>No land spawn has been set yet!")));
                        return true;
                    }
                    teleportWithWarmup(player, targetLand.getSpawnLocation(), getMessageRaw("claiming.spawn-teleported", "<green>Teleported to land spawn!"));
                }

                case "setwarp" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land setwarp <warpName>"));
                        return true;
                    }
                    LandData targetLand = resolveEditableLand(player, chunk, allowBypass, LandData.LandAction.MANAGE_WARPS);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    targetLand.setWarp(effectiveArgs[1], player.getLocation());
                    if (autoSave) claimManager.saveClaims();
                    player.sendMessage(msg(getMessageRaw("warps-bank-storage.warp-set", "<green>Set warp <white>{warp}</white> for land <white>{land}</white>.")
                            .replace("{warp}", effectiveArgs[1])
                            .replace("{land}", targetLand.getLandName())));
                }

                case "warps" -> {
                    LandData targetLand = chunkLand != null ? chunkLand : claimManager.getLandsForMember(player.getUniqueId()).stream().findFirst().orElse(null);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-claimed", "<red>This chunk is not claimed!")));
                        return true;
                    }
                    if (effectiveArgs.length >= 2 && effectiveArgs[1].equalsIgnoreCase("gui")) {
                        guiManager.openWarpsMenu(player, targetLand);
                        return true;
                    }
                    String list = targetLand.getWarps().isEmpty() ? "None" : String.join(", ", targetLand.getWarps().keySet());
                    player.sendMessage(msg(getMessageRaw("warps-bank-storage.warps-list", "<gold>Warps in <white>{land}</white>: <aqua>{warps}</aqua>")
                            .replace("{land}", targetLand.getLandName())
                            .replace("{warps}", list)));
                }

                case "warp" -> {
                    if (effectiveArgs.length < 2 || effectiveArgs[1].isBlank()) {
                        player.sendMessage(msg("<yellow>Usage: /land warp <warpName>"));
                        return true;
                    }
                    LandData targetLand = chunkLand != null ? chunkLand : claimManager.getLandsForMember(player.getUniqueId()).stream().findFirst().orElse(null);
                    if (targetLand == null || targetLand.getWarp(effectiveArgs[1]) == null) {
                        player.sendMessage(msg(getMessageRaw("warps-bank-storage.warp-not-found", "<red>Warp <white>{warp}</white> not found!")
                                .replace("{warp}", effectiveArgs[1])));
                        return true;
                    }
                    teleportWithWarmup(player, targetLand.getWarp(effectiveArgs[1]), getMessageRaw("warps-bank-storage.warp-teleported", "<green>Teleported to warp <white>{warp}</white>!")
                            .replace("{warp}", effectiveArgs[1]));
                }

                case "storage" -> {
                    LandData targetLand = (chunkLand != null && chunkLand.isTrusted(player.getUniqueId()))
                            ? chunkLand
                            : claimManager.getLandsForMember(player.getUniqueId()).stream().findFirst().orElse(null);
                    if (targetLand == null && allowBypass) {
                        targetLand = chunkLand;
                    }
                    if (targetLand == null || (!targetLand.isTrusted(player.getUniqueId()) && !allowBypass)) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                        return true;
                    }
                    storageManager.openStorage(player, targetLand);
                    player.sendMessage(msg(getMessageRaw("warps-bank-storage.storage-opened", "<aqua>Opened storage for land <white>{land}</white>.")
                            .replace("{land}", targetLand.getLandName())));
                }

                case "bank" -> {
                    LandData targetLand = (chunkLand != null)
                            ? chunkLand
                            : claimManager.getLandsForMember(player.getUniqueId()).stream().findFirst().orElse(null);
                    if (targetLand == null) {
                        player.sendMessage(msg(getMessageRaw("claiming.not-claimed", "<red>This chunk is not claimed!")));
                        return true;
                    }
                    if (effectiveArgs.length >= 2 && effectiveArgs[1].equalsIgnoreCase("gui")) {
                        guiManager.openBankMenu(player, targetLand);
                        return true;
                    }
                    if (effectiveArgs.length == 1 || effectiveArgs[1].equalsIgnoreCase("money")) {
                        player.sendMessage(msg(getMessageRaw("warps-bank-storage.bank-balance", "<gold>Land <white>{land}</white> Bank Balance: <green>${amount}</green>")
                                .replace("{land}", targetLand.getLandName())
                                .replace("{amount}", formatMoney(targetLand.getBankBalance()))));
                        return true;
                    }
                    if (effectiveArgs[1].equalsIgnoreCase("add")) {
                        if (effectiveArgs.length < 3) {
                            player.sendMessage(msg("<yellow>Usage: /bank add <amount>"));
                            return true;
                        }
                        double amount = parsePositiveDouble(effectiveArgs[2]);
                        if (amount <= 0.0) {
                            player.sendMessage(msg(getMessageRaw("warps-bank-storage.bank-invalid-amount", "<red>Enter a valid positive number!")));
                            return true;
                        }
                        if (vaultHook != null && vaultHook.isEconomyAvailable()) {
                            if (!vaultHook.withdrawPlayer(player, amount)) {
                                player.sendMessage(msg(getMessageRaw("warps-bank-storage.bank-insufficient", "<red>Insufficient funds!")));
                                return true;
                            }
                        }
                        targetLand.depositBank(amount);
                        if (autoSave) claimManager.saveClaims();
                        player.sendMessage(msg(getMessageRaw("warps-bank-storage.bank-deposited", "<green>Deposited <white>${amount}</white> into land bank. New balance: <green>${balance}</green>")
                                .replace("{amount}", formatMoney(amount))
                                .replace("{balance}", formatMoney(targetLand.getBankBalance()))));
                        return true;
                    }
                    if (effectiveArgs[1].equalsIgnoreCase("take")) {
                        if (!targetLand.hasAction(player.getUniqueId(), LandData.LandAction.MANAGE_BANK) && !allowBypass) {
                            player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
                            return true;
                        }
                        if (effectiveArgs.length < 3) {
                            player.sendMessage(msg("<yellow>Usage: /bank take <amount>"));
                            return true;
                        }
                        double amount = parsePositiveDouble(effectiveArgs[2]);
                        if (amount <= 0.0) {
                            player.sendMessage(msg(getMessageRaw("warps-bank-storage.bank-invalid-amount", "<red>Enter a valid positive number!")));
                            return true;
                        }
                        if (!targetLand.withdrawBank(amount)) {
                            player.sendMessage(msg(getMessageRaw("warps-bank-storage.bank-insufficient", "<red>Insufficient funds!")));
                            return true;
                        }
                        if (vaultHook != null && vaultHook.isEconomyAvailable()) {
                            vaultHook.depositPlayer(player, amount);
                        }
                        if (autoSave) claimManager.saveClaims();
                        player.sendMessage(msg(getMessageRaw("warps-bank-storage.bank-withdrawn", "<yellow>Withdrew <white>${amount}</white> from land bank. New balance: <green>${balance}</green>")
                                .replace("{amount}", formatMoney(amount))
                                .replace("{balance}", formatMoney(targetLand.getBankBalance()))));
                    }
                }

                case "baltop" -> {
                    player.sendMessage(rawComponent(getMessageRaw("toggles.baltop-header", "<gold><bold>=== TOP LAND BANKS ===</bold></gold>")));
                    List<LandData> top = claimManager.getTopBankLands(10);
                    int rank = 1;
                    for (LandData land : top) {
                        String line = getMessageRaw("toggles.baltop-entry", "<yellow>#{rank} <white>{land}</white> <gray>({owner})</gray> - <green>${balance}</green>")
                                .replace("{rank}", String.valueOf(rank++))
                                .replace("{land}", land.getLandName())
                                .replace("{owner}", getOwnerName(land.getOwner()))
                                .replace("{balance}", formatMoney(land.getBankBalance()));
                        player.sendMessage(rawComponent(line));
                    }
                }

                case "settings", "flags", "menu" -> guiManager.openMainMenu(player, chunk);

                case "pvp" -> handleDirectFlag(player, chunkLand, allowBypass, autoSave, "pvp", effectiveArgs);
                case "mobs" -> {
                    if (effectiveArgs.length >= 3 && effectiveArgs[1].equalsIgnoreCase("spawn")) {
                        handleDirectFlag(player, chunkLand, allowBypass, autoSave, "mob-spawn", new String[]{"mobs", effectiveArgs[2]});
                    } else {
                        player.sendMessage(msg("<yellow>Usage: /land mobs spawn <on|off>"));
                    }
                }
                case "explosion", "explosions" -> {
                    if (effectiveArgs.length >= 2) {
                        String second = effectiveArgs[1].toLowerCase(Locale.ROOT);
                        if ((second.equals("damage") || second.equals("damege")) && effectiveArgs.length >= 3) {
                            handleDirectFlag(player, chunkLand, allowBypass, autoSave, "explosions", new String[]{"explosion", effectiveArgs[2]});
                        } else {
                            handleDirectFlag(player, chunkLand, allowBypass, autoSave, "explosions", effectiveArgs);
                        }
                    } else {
                        player.sendMessage(msg("<yellow>Usage: /lands explosion damage <on|off>"));
                    }
                }
                case "combat" -> handleDirectFlag(player, chunkLand, allowBypass, autoSave, "combat", effectiveArgs);

                case "border" -> {
                    if (effectiveArgs.length >= 2 && effectiveArgs[1].equalsIgnoreCase("disable")) {
                        disableChunkBorder(player.getUniqueId());
                        player.sendMessage(msg(getMessageRaw("toggles.border-disabled", "<gray>Chunk border disabled.")));
                    } else {
                        showChunkBorder(player, chunk);
                        player.sendMessage(msg(getMessageRaw("toggles.border-shown", "<aqua>Chunk border enabled.")));
                    }
                }

                case "particles" -> {
                    boolean enable = effectiveArgs.length < 2 || effectiveArgs[1].equalsIgnoreCase("on");
                    setParticlesEnabled(player.getUniqueId(), enable);
                    if (!enable) disableChunkBorder(player.getUniqueId());
                    player.sendMessage(msg(getMessageRaw("toggles.particles-toggled", "<aqua>Border particles set to <white>{state}</white>.")
                            .replace("{state}", enable ? "ON" : "OFF")));
                }

                case "fly" -> {
                    boolean disable = effectiveArgs.length >= 2 && effectiveArgs[1].equalsIgnoreCase("disable");
                    setLandFly(player, !disable);
                }

                case "claims" -> {
                    OfflinePlayer target = (effectiveArgs.length >= 2 && !effectiveArgs[1].isBlank())
                            ? resolveOfflinePlayer(effectiveArgs[1])
                            : player;
                    List<LandData> owned = claimManager.getLandsByOwner(target.getUniqueId());
                    String names = owned.isEmpty() ? "None" : String.join(", ", owned.stream().map(LandData::getLandName).toList());
                    int totalChunks = claimManager.countPlayerClaims(target.getUniqueId());
                    player.sendMessage(msg(getMessageRaw("claiming.claims-list", "<gold>Claims for <white>{player}</white> (<white>{count}</white>): <yellow>{lands}</yellow>")
                            .replace("{player}", target.getName() != null ? target.getName() : target.getUniqueId().toString())
                            .replace("{count}", String.valueOf(totalChunks))
                            .replace("{lands}", names)));
                }

                case "info" -> {
                    if (chunkLand == null) {
                        player.sendMessage(msg(getMessageRaw("info-and-border.unclaimed-status", "<green><bold>WILDERNESS</bold></green> <dark_gray>-</dark_gray> <red>You're in danger zone!</red>")));
                    } else {
                        player.sendMessage(msg(getMessageRaw("claiming.land-info", "<gold>Land: <white>{land}</white> <gray>| Owner: <white>{owner}</white> <gray>| Chunks: <aqua>{chunks}</aqua> <gray>| Bank: <green>${bank}</green>")
                                .replace("{land}", chunkLand.getLandName())
                                .replace("{owner}", getOwnerName(chunkLand.getOwner()))
                                .replace("{chunks}", String.valueOf(chunkLand.getChunkKeys().size()))
                                .replace("{bank}", formatMoney(chunkLand.getBankBalance()))));
                    }
                }

                default -> player.sendMessage(msg(getMessageRaw("commands.usage", "<yellow>Type <white>/lands help</white> to see all available commands.")));
            }
        } catch (Exception ex) {
            getLogger().warning("Error executing command: " + ex.getMessage());
            try {
                sender.sendMessage(msg(getMessageRaw("commands.unexpected-error", "<red>An issue occurred while running that command. Please try again.")));
            } catch (Exception ignored) {
            }
        }
        return true;
    }

    private String[] normalizeArgs(String cmdName, String[] args) {
        String[] safeArgs = args != null ? args : new String[0];
        return switch (cmdName) {
            case "claim" -> prependArg("claim", safeArgs);
            case "claims" -> prependArg("claims", safeArgs);
            case "unclaim" -> prependArg("unclaim", safeArgs);
            case "trust" -> prependArg("trust", safeArgs);
            case "bank" -> prependArg("bank", safeArgs);
            case "fly" -> prependArg("fly", safeArgs);
            default -> safeArgs;
        };
    }

    private String[] prependArg(String first, String[] rest) {
        String[] out = new String[rest.length + 1];
        out[0] = first;
        System.arraycopy(rest, 0, out, 1, rest.length);
        return out;
    }

    private LandData resolveEditableLand(Player player, Chunk chunk, boolean allowBypass, LandData.LandAction action) {
        LandData land = claimManager.getClaim(chunk);
        if (land == null) {
            land = claimManager.getLandsByOwner(player.getUniqueId()).stream().findFirst().orElse(null);
        }
        if (land == null) return null;
        if (allowBypass || land.hasAction(player.getUniqueId(), action)) {
            return land;
        }
        return null;
    }

    private void handleDirectFlag(Player player, LandData chunkLand, boolean allowBypass, boolean autoSave, String flagKey, String[] args) {
                        LandData targetLand
        = resolveEditableLand(player, player.getLocation().getChunk(), allowBypass, LandData.LandAction.MANAGE_SETTINGS);
        
        if (targetLand == null && chunkLand != null && allowBypass) {
            targetLand = chunkLand;
        }
        if (targetLand == null) {
            player.sendMessage(msg(getMessageRaw("claiming.not-owner", "<red>Only the land owner or authorized role can perform this action!")));
            return;
        }

        boolean newVal;
        if (args.length >= 2) {
            String mode = args[1].toLowerCase(Locale.ROOT);
            if (mode.equals("on") || mode.equals("enable") || mode.equals("enabled") || mode.equals("true")) {
                newVal = true;
            } else if (mode.equals("off") || mode.equals("disable") || mode.equals("disabled") || mode.equals("false")) {
                newVal = false;
            } else {
                newVal = !targetLand.getFlag(flagKey, defaultFlags.getOrDefault(flagKey, false));
            }
        } else {
            newVal = !targetLand.getFlag(flagKey, defaultFlags.getOrDefault(flagKey, false));
        }

        targetLand.setFlag(flagKey, newVal);
        if (autoSave) claimManager.saveClaims();

        String statusLabel = newVal
                ? getMessageRaw("gui.status-enabled", "<green>ENABLED")
                : getMessageRaw("gui.status-disabled", "<red>DISABLED");
        player.sendMessage(msg(getMessageRaw("toggles.flag-set", "<yellow>Flag <white>{flag}</white> set to {status}<yellow>.")
                .replace("{flag}", flagKey)
                .replace("{status}", statusLabel)));
    }

    private OfflinePlayer resolveOfflinePlayer(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) return online;
        return Bukkit.getOfflinePlayer(name);
    }

    private double parsePositiveDouble(String raw) {
        try {
            double val = Double.parseDouble(raw);
            if (Double.isNaN(val) || Double.isInfinite(val) || val <= 0.0) return -1.0;
            return val;
        } catch (Exception ex) {
            return -1.0;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        try {
            if (command == null || args == null) return Collections.emptyList();
            String cmdName = command.getName().toLowerCase(Locale.ROOT);
            if (!cmdName.equals("lands") && !cmdName.equals("land")) {
                return Collections.emptyList();
            }
            if (args.length == 1) {
                List<String> subs = List.of(
                        "help", "claim", "unclaim", "create", "rename", "transfer", "delete", "info", "claims",
                        "trust", "accept", "untrust", "role", "ban", "unban", "members", "leave",
                        "setwarp", "warps", "warp", "setspawn", "spawn", "storage",
                        "bank", "baltop", "settings", "flags", "border", "particles",
                        "pvp", "mobs", "explosion", "combat", "fly", "reload"
                );
                String prefix = args[0] != null ? args[0].toLowerCase(Locale.ROOT) : "";
                List<String> out = new ArrayList<>();
                for (String s : subs) {
                    if (s.startsWith(prefix)) out.add(s);
                }
                return out;
            }
            if (args.length == 2) {
                String first = args[0] != null ? args[0].toLowerCase(Locale.ROOT) : "";
                if (first.equals("trust") || first.equals("untrust") || first.equals("ban") || first.equals("unban") || first.equals("role") || first.equals("claims") || first.equals("transfer")) {
                    List<String> players = new ArrayList<>();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        players.add(p.getName());
                    }
                    return players;
                }
                if (first.equals("unclaim")) return List.of("all", "confirm");
                if (first.equals("border")) return List.of("show", "disable");
                if (first.equals("particles")) return List.of("on", "off");
                if (first.equals("fly")) return List.of("disable");
                if (first.equals("bank")) return List.of("add", "take", "money", "gui");
                if (first.equals("members") || first.equals("warps")) return List.of("gui");
                if (first.equals("pvp") || first.equals("combat")) return List.of("on", "off");
            }
        } catch (Exception ignored) {
        }
        return Collections.emptyList();
    }

    public String getOwnerName(UUID uuid) {
        if (uuid == null) return "Unknown";
        try {
            OfflinePlayer off = Bukkit.getOfflinePlayer(uuid);
            if (off.getName() != null && !off.getName().isBlank()) {
                return off.getName();
            }
        } catch (Exception ignored) {
        }
        return uuid.toString().substring(0, 8);
    }
                                       }
        
