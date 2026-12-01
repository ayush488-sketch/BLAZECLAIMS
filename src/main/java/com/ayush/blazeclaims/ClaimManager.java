package com.ayush.blazeclaims;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class ClaimManager {

    private final BlazeClaims plugin;
    private final Map<String, LandData> landsById = new LinkedHashMap<>();
    private final Map<String, String> chunkToLandId = new HashMap<>();
    private final File claimsFile;

    public ClaimManager(BlazeClaims plugin) {
        this.plugin = plugin;
        this.claimsFile = new File(plugin.getDataFolder(), "claims.yml");
    }

    public String toChunkKey(Chunk chunk) {
        if (chunk == null || chunk.getWorld() == null) {
            return "unknown:0:0";
        }
        return chunk.getWorld().getName() + ":" + chunk.getX() + ":" + chunk.getZ();
    }

    public LandData getClaim(Chunk chunk) {
        if (chunk == null) return null;
        String landId = chunkToLandId.get(toChunkKey(chunk));
        return landId != null ? landsById.get(landId) : null;
    }

    public Collection<LandData> getAllLands() {
        return landsById.values();
    }

    public LandData getLandById(String landId) {
        if (landId == null) return null;
        return landsById.get(landId);
    }

    public LandData getLandByName(String name) {
        if (name == null || name.isBlank()) return null;
        for (LandData land : landsById.values()) {
            if (land != null && land.getLandName().equalsIgnoreCase(name)) {
                return land;
            }
        }
        return null;
    }

    public List<LandData> getLandsByOwner(UUID ownerId) {
        List<LandData> result = new ArrayList<>();
        if (ownerId == null) return result;
        for (LandData land : landsById.values()) {
            if (land != null && ownerId.equals(land.getOwner())) {
                result.add(land);
            }
        }
        return result;
    }

    public List<LandData> getLandsForMember(UUID playerId) {
        List<LandData> result = new ArrayList<>();
        if (playerId == null) return result;
        for (LandData land : landsById.values()) {
            if (land != null && (playerId.equals(land.getOwner()) || land.isTrusted(playerId))) {
                result.add(land);
            }
        }
        return result;
    }

    public LandData getOrCreatePrimaryLand(UUID ownerId, String fallbackName) {
        if (ownerId == null) return null;
        List<LandData> owned = getLandsByOwner(ownerId);
        if (!owned.isEmpty()) {
            return owned.get(0);
        }
        String baseName = (fallbackName != null && !fallbackName.isBlank()) ? fallbackName : "Land";
        String uniqueName = makeUniqueName(baseName);
        String id = UUID.randomUUID().toString();
        LandData created = new LandData(id, uniqueName, ownerId, plugin.getDefaultFlags());
        landsById.put(id, created);
        return created;
    }

    public LandData createNamedLand(UUID ownerId, String requestedName) {
        if (ownerId == null) return null;
        String baseName = (requestedName != null && !requestedName.isBlank()) ? requestedName.trim() : "Land";
        if (getLandByName(baseName) != null) {
            return null;
        }
        String id = UUID.randomUUID().toString();
        LandData created = new LandData(id, baseName, ownerId, plugin.getDefaultFlags());
        landsById.put(id, created);
        return created;
    }

    public boolean renameLand(LandData land, String newName) {
        if (land == null || newName == null || newName.isBlank()) return false;
        String cleaned = newName.trim();
        LandData existing = getLandByName(cleaned);
        if (existing != null && !existing.getLandId().equals(land.getLandId())) {
            return false;
        }
        land.setLandName(cleaned);
        return true;
    }

    public boolean deleteLandByName(String name) {
        LandData target = getLandByName(name);
        if (target == null) return false;
        for (String key : new ArrayList<>(target.getChunkKeys())) {
            chunkToLandId.remove(key);
        }
        landsById.remove(target.getLandId());
        return true;
    }

    public void expireLandClaims(LandData land) {
        if (land == null) return;
        for (String key : new ArrayList<>(land.getChunkKeys())) {
            chunkToLandId.remove(key);
        }
        land.clearChunkKeys();
        land.resetMissedUpkeepCycles();
    }

    private String makeUniqueName(String base) {
        if (getLandByName(base) == null) return base;
        int i = 2;
        while (getLandByName(base + "_" + i) != null) {
            i++;
        }
        return base + "_" + i;
    }

    public int countPlayerClaims(UUID playerId) {
        if (playerId == null) return 0;
        int count = 0;
        for (LandData land : landsById.values()) {
            if (land != null && playerId.equals(land.getOwner())) {
                count += land.getChunkKeys().size();
            }
        }
        return count;
    }

    public boolean claimChunk(Chunk chunk, UUID ownerId, String playerName) {
        if (chunk == null || ownerId == null) return false;
        String key = toChunkKey(chunk);
        if (chunkToLandId.containsKey(key)) {
            return false;
        }
        LandData land = getOrCreatePrimaryLand(ownerId, playerName);
        if (land == null) return false;
        land.addChunkKey(key);
        chunkToLandId.put(key, land.getLandId());
        return true;
    }

    public boolean unclaimChunk(Chunk chunk) {
        if (chunk == null) return false;
        String key = toChunkKey(chunk);
        String landId = chunkToLandId.remove(key);
        if (landId == null) return false;
        LandData land = landsById.get(landId);
        if (land != null) {
            land.removeChunkKey(key);
        }
        return true;
    }

    public int unclaimAllForOwner(UUID ownerId) {
        if (ownerId == null) return 0;
        int removed = 0;
        for (LandData land : landsById.values()) {
            if (land != null && ownerId.equals(land.getOwner())) {
                for (String key : new ArrayList<>(land.getChunkKeys())) {
                    if (chunkToLandId.remove(key) != null) {
                        removed++;
                    }
                }
                land.clearChunkKeys();
            }
        }
        return removed;
    }

    public List<LandData> getTopBankLands(int limit) {
        List<LandData> list = new ArrayList<>(landsById.values());
        list.sort(Comparator.comparingDouble(LandData::getBankBalance).reversed());
        return list.subList(0, Math.min(Math.max(1, limit), list.size()));
    }

    public void loadClaims() {
        landsById.clear();
        chunkToLandId.clear();
        if (!claimsFile.exists()) {
            return;
        }

        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(claimsFile);
            ConfigurationSection root = yaml.getConfigurationSection("lands");
            if (root == null) {
                return;
            }

            for (String landId : root.getKeys(false)) {
                if (landId == null || landId.isBlank()) continue;
                String path = "lands." + landId;
                String ownerStr = yaml.getString(path + ".owner");
                if (ownerStr == null || ownerStr.isBlank()) continue;

                UUID ownerId;
                try {
                    ownerId = UUID.fromString(ownerStr);
                } catch (IllegalArgumentException ex) {
                    continue;
                }

                String name = yaml.getString(path + ".name", "Land");
                LandData land = new LandData(landId, name, ownerId, plugin.getDefaultFlags());
                land.setBankBalance(yaml.getDouble(path + ".bank", 0.0));
                land.setMissedUpkeepCycles(yaml.getInt(path + ".missed-upkeep", 0));
                land.setSpawnLocation(LandData.deserializeLocation(yaml.getString(path + ".spawn")));

                for (String key : yaml.getStringList(path + ".chunks")) {
                    if (key != null && !key.isBlank()) {
                        land.addChunkKey(key);
                        chunkToLandId.put(key, landId);
                    }
                }

                ConfigurationSection rolesSec = yaml.getConfigurationSection(path + ".roles");
                if (rolesSec != null) {
                    for (String mIdStr : rolesSec.getKeys(false)) {
                        try {
                            UUID mId = UUID.fromString(mIdStr);
                            String roleName = rolesSec.getString(mIdStr, "MEMBER");
                            LandData.Role role = LandData.Role.valueOf(roleName.toUpperCase(Locale.ROOT));
                            land.setRole(mId, role);
                        } catch (Exception ignored) {
                        }
                    }
                } else {
                    for (String tId : yaml.getStringList(path + ".trusted")) {
                        try {
                            land.trustPlayer(UUID.fromString(tId));
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }

                for (String bId : yaml.getStringList(path + ".banned")) {
                    try {
                        land.banPlayer(UUID.fromString(bId));
                    } catch (IllegalArgumentException ignored) {
                    }
                }

                ConfigurationSection warpsSec = yaml.getConfigurationSection(path + ".warps");
                if (warpsSec != null) {
                    for (String wName : warpsSec.getKeys(false)) {
                        Location loc = LandData.deserializeLocation(warpsSec.getString(wName));
                        if (loc != null) {
                            land.setWarp(wName.toLowerCase(Locale.ROOT), loc);
                        }
                    }
                }

                ConfigurationSection flagSec = yaml.getConfigurationSection(path + ".flags");
                if (flagSec != null) {
                    for (String flagKey : flagSec.getKeys(false)) {
                        if (flagKey != null && !flagKey.isBlank()) {
                            land.setFlag(flagKey.toLowerCase(Locale.ROOT), flagSec.getBoolean(flagKey));
                        }
                    }
                }

                landsById.put(landId, land);
            }
        } catch (Exception ex) {
            plugin.getLogger().warning("Could not load claims.yml safely: " + ex.getMessage());
        }
    }

    public void saveClaims() {
        try {
            if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
                return;
            }

            YamlConfiguration yaml = new YamlConfiguration();
            for (LandData land : landsById.values()) {
                if (land == null || land.getOwner() == null) continue;
                String path = "lands." + land.getLandId();
                yaml.set(path + ".name", land.getLandName());
                yaml.set(path + ".owner", land.getOwner().toString());
                yaml.set(path + ".bank", land.getBankBalance());
                yaml.set(path + ".missed-upkeep", land.getMissedUpkeepCycles());

                String spawnStr = LandData.serializeLocation(land.getSpawnLocation());
                if (spawnStr != null) {
                    yaml.set(path + ".spawn", spawnStr);
                }

                yaml.set(path + ".chunks", new ArrayList<>(land.getChunkKeys()));
                yaml.set(path + ".trusted", land.getTrustedPlayers().stream().map(UUID::toString).toList());

                for (Map.Entry<UUID, LandData.Role> rEntry : land.getMemberRoles().entrySet()) {
                    if (rEntry.getKey() != null && rEntry.getValue() != null) {
                        yaml.set(path + ".roles." + rEntry.getKey(), rEntry.getValue().name());
                    }
                }

                yaml.set(path + ".banned", land.getBannedPlayers().stream().map(UUID::toString).toList());

                for (Map.Entry<String, Location> warpEntry : land.getWarps().entrySet()) {
                    String locStr = LandData.serializeLocation(warpEntry.getValue());
                    if (locStr != null) {
                        yaml.set(path + ".warps." + warpEntry.getKey(), locStr);
                    }
                }

                for (Map.Entry<String, Boolean> flagEntry : land.getFlags().entrySet()) {
                    if (flagEntry.getKey() != null && flagEntry.getValue() != null) {
                        yaml.set(path + ".flags." + flagEntry.getKey(), flagEntry.getValue());
                    }
                }
            }

            yaml.save(claimsFile);
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save claims.yml: " + e.getMessage());
        } catch (Exception ex) {
            plugin.getLogger().warning("Unexpected error while saving claims.yml: " + ex.getMessage());
        }
    }
    }
        
