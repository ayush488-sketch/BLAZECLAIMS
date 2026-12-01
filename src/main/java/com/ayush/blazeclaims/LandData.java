package com.ayush.blazeclaims;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class LandData {

    public enum Role {
        OWNER,
        COOWNER,
        MEMBER,
        VISITOR
    }

    public enum LandAction {
        BUILD,
        INTERACT,
        MANAGE_MEMBERS,
        MANAGE_WARPS,
        MANAGE_BANK,
        MANAGE_SETTINGS
    }

    private final String landId;
    private String landName;
    private UUID owner;
    private double bankBalance;
    private int missedUpkeepCycles;
    private Location spawnLocation;
    private final Set<String> chunkKeys = new HashSet<>();
    private final Map<UUID, Role> memberRoles = new HashMap<>();
    private final Set<UUID> bannedPlayers = new HashSet<>();
    private final Map<String, Location> warps = new HashMap<>();
    private final Map<String, Boolean> flags = new HashMap<>();

    public LandData(String landId, String landName, UUID owner, Map<String, Boolean> defaultFlags) {
        this.landId = (landId != null && !landId.isBlank()) ? landId : UUID.randomUUID().toString();
        this.landName = (landName != null && !landName.isBlank()) ? landName : "Land";
        this.owner = owner;
        this.bankBalance = 0.0;
        this.missedUpkeepCycles = 0;
        if (defaultFlags != null) {
            for (Map.Entry<String, Boolean> entry : defaultFlags.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    this.flags.put(entry.getKey().toLowerCase(), entry.getValue());
                }
            }
        }
    }

    public String getLandId() {
        return landId;
    }

    public String getLandName() {
        return landName;
    }

    public void setLandName(String landName) {
        if (landName != null && !landName.isBlank()) {
            this.landName = landName;
        }
    }

    public UUID getOwner() {
        return owner;
    }

    public void setOwner(UUID owner) {
        if (owner != null) {
            this.owner = owner;
            this.memberRoles.remove(owner);
        }
    }

    public double getBankBalance() {
        return bankBalance;
    }

    public void setBankBalance(double balance) {
        if (Double.isNaN(balance) || Double.isInfinite(balance)) return;
        this.bankBalance = Math.max(0.0, balance);
    }

    public boolean depositBank(double amount) {
        if (amount <= 0.0 || Double.isNaN(amount) || Double.isInfinite(amount)) return false;
        this.bankBalance += amount;
        return true;
    }

    public boolean withdrawBank(double amount) {
        if (amount <= 0.0 || Double.isNaN(amount) || Double.isInfinite(amount)) return false;
        if (this.bankBalance < amount) return false;
        this.bankBalance -= amount;
        return true;
    }

    public int getMissedUpkeepCycles() {
        return missedUpkeepCycles;
    }

    public void setMissedUpkeepCycles(int cycles) {
        this.missedUpkeepCycles = Math.max(0, cycles);
    }

    public void incrementMissedUpkeepCycles() {
        this.missedUpkeepCycles++;
    }

    public void resetMissedUpkeepCycles() {
        this.missedUpkeepCycles = 0;
    }

    public Location getSpawnLocation() {
        return spawnLocation != null ? spawnLocation.clone() : null;
    }

    public void setSpawnLocation(Location spawnLocation) {
        this.spawnLocation = (spawnLocation != null && spawnLocation.getWorld() != null) ? spawnLocation.clone() : null;
    }

    public Set<String> getChunkKeys() {
        return Collections.unmodifiableSet(chunkKeys);
    }

    public void addChunkKey(String key) {
        if (key != null && !key.isBlank()) {
            chunkKeys.add(key);
        }
    }

    public void removeChunkKey(String key) {
        if (key != null) {
            chunkKeys.remove(key);
        }
    }

    public void clearChunkKeys() {
        chunkKeys.clear();
    }

    public Map<UUID, Role> getMemberRoles() {
        return Collections.unmodifiableMap(memberRoles);
    }

    public Set<UUID> getTrustedPlayers() {
        return Collections.unmodifiableSet(memberRoles.keySet());
    }

    public boolean isTrusted(UUID playerId) {
        if (playerId == null) return false;
        return playerId.equals(owner) || memberRoles.containsKey(playerId);
    }

    public void trustPlayer(UUID playerId) {
        setRole(playerId, Role.MEMBER);
    }

    public void setRole(UUID playerId, Role role) {
        if (playerId == null || playerId.equals(owner)) return;
        if (role == null || role == Role.VISITOR || role == Role.OWNER) {
            memberRoles.remove(playerId);
            return;
        }
        memberRoles.put(playerId, role);
        bannedPlayers.remove(playerId);
    }

    public void untrustPlayer(UUID playerId) {
        if (playerId != null) {
            memberRoles.remove(playerId);
        }
    }

    public Role getRole(UUID playerId) {
        if (playerId == null) return Role.VISITOR;
        if (playerId.equals(owner)) return Role.OWNER;
        Role assigned = memberRoles.get(playerId);
        return assigned != null ? assigned : Role.VISITOR;
    }

    public boolean hasAction(UUID playerId, LandAction action) {
        if (playerId == null || action == null) return false;
        Role role = getRole(playerId);
        return switch (role) {
            case OWNER -> true;
            case COOWNER -> action != LandAction.MANAGE_SETTINGS;
            case MEMBER -> action == LandAction.BUILD || action == LandAction.INTERACT || action == LandAction.MANAGE_BANK;
            case VISITOR -> false;
        };
    }

    public Set<UUID> getBannedPlayers() {
        return Collections.unmodifiableSet(bannedPlayers);
    }

    public boolean isBanned(UUID playerId) {
        return playerId != null && !playerId.equals(owner) && bannedPlayers.contains(playerId);
    }

    public void banPlayer(UUID playerId) {
        if (playerId != null && !playerId.equals(owner)) {
            bannedPlayers.add(playerId);
            memberRoles.remove(playerId);
        }
    }

    public void unbanPlayer(UUID playerId) {
        if (playerId != null) {
            bannedPlayers.remove(playerId);
        }
    }

    public Map<String, Location> getWarps() {
        return Collections.unmodifiableMap(warps);
    }

    public void setWarp(String name, Location loc) {
        if (name != null && !name.isBlank() && loc != null && loc.getWorld() != null) {
            warps.put(name.toLowerCase(), loc.clone());
        }
    }

    public Location getWarp(String name) {
        if (name == null) return null;
        Location loc = warps.get(name.toLowerCase());
        return loc != null ? loc.clone() : null;
    }

    public Map<String, Boolean> getFlags() {
        return Collections.unmodifiableMap(flags);
    }

    public boolean getFlag(String key, boolean fallback) {
        if (key == null) return fallback;
        Boolean val = flags.get(key.toLowerCase());
        return val != null ? val : fallback;
    }

    public void setFlag(String key, boolean value) {
        if (key != null && !key.isBlank()) {
            flags.put(key.toLowerCase(), value);
        }
    }

    public static String serializeLocation(Location loc) {
        if (loc == null || loc.getWorld() == null) return null;
        return loc.getWorld().getName() + ";" + loc.getX() + ";" + loc.getY() + ";" + loc.getZ() + ";" + loc.getYaw() + ";" + loc.getPitch();
    }

    public static Location deserializeLocation(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            String[] parts = raw.split(";");
            if (parts.length < 4) return null;
            World w = Bukkit.getWorld(parts[0]);
            if (w == null) return null;
            double x = Double.parseDouble(parts[1]);
            double y = Double.parseDouble(parts[2]);
            double z = Double.parseDouble(parts[3]);
            float yaw = parts.length > 4 ? Float.parseFloat(parts[4]) : 0f;
            float pitch = parts.length > 5 ? Float.parseFloat(parts[5]) : 0f;
            return new Location(w, x, y, z, yaw, pitch);
        } catch (Exception ex) {
            return null;
        }
    }
                 }
            
