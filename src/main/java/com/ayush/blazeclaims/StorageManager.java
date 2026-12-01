package com.ayush.blazeclaims;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

public class StorageManager implements Listener {

    private static class LandStorageHolder implements InventoryHolder {
        private final String landId;
        private Inventory inventory;

        private LandStorageHolder(String landId) {
            this.landId = landId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final BlazeClaims plugin;
    private final Map<String, Inventory> openStorages = new HashMap<>();

    public StorageManager(BlazeClaims plugin) {
        this.plugin = plugin;
    }

    private File getStorageFolder() {
        File folder = new File(plugin.getDataFolder(), "storage");
        if (!folder.exists()) {
            folder.mkdirs();
        }
        return folder;
    }

    private File getStorageFile(String landId) {
        String safe = landId != null ? landId.replaceAll("[^a-zA-Z0-9._-]", "_") : "unknown";
        return new File(getStorageFolder(), safe + ".yml");
    }

    public int getConfiguredSize() {
        int rows = plugin.getConfig().getInt("settings.storage-rows", 3);
        rows = Math.max(1, Math.min(6, rows));
        return rows * 9;
    }

    public Inventory getOrLoadStorage(LandData land) {
        if (land == null || land.getLandId() == null) return null;

        try {
            Inventory existing = openStorages.get(land.getLandId());
            if (existing != null) {
                return existing;
            }

            int size = getConfiguredSize();
            String rawTitle = plugin.getConfig().getString("gui.storage-menu-title", "BLAZECLAIMS - Land Storage")
                    .replace("{land}", land.getLandName());
            Component title = plugin.rawComponent(rawTitle);

            LandStorageHolder holder = new LandStorageHolder(land.getLandId());
            Inventory inv = Bukkit.createInventory(holder, size, title);
            holder.inventory = inv;

            File file = getStorageFile(land.getLandId());
            if (file.exists()) {
                YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
                for (int slot = 0; slot < size; slot++) {
                    ItemStack item = yaml.getItemStack("items." + slot);
                    if (item != null) {
                        inv.setItem(slot, item);
                    }
                }
            }

            openStorages.put(land.getLandId(), inv);
            return inv;
        } catch (Exception ex) {
            plugin.getLogger().warning("Could not load storage for land " + land.getLandName() + ": " + ex.getMessage());
            return null;
        }
    }

    public void openStorage(Player player, LandData land) {
        if (player == null || land == null || !player.isOnline()) return;
        Inventory inv = getOrLoadStorage(land);
        if (inv != null) {
            player.openInventory(inv);
        }
    }

    public void saveStorage(String landId, Inventory inv) {
        if (landId == null || inv == null) return;
        try {
            File file = getStorageFile(landId);
            YamlConfiguration yaml = new YamlConfiguration();
            int size = inv.getSize();
            for (int slot = 0; slot < size; slot++) {
                ItemStack item = inv.getItem(slot);
                if (item != null && !item.getType().isAir()) {
                    yaml.set("items." + slot, item);
                }
            }
            yaml.save(file);
        } catch (IOException ex) {
            plugin.getLogger().warning("Failed to save land storage for " + landId + ": " + ex.getMessage());
        } catch (Exception ex) {
            plugin.getLogger().warning("Unexpected error saving land storage: " + ex.getMessage());
        }
    }

    public void saveAllOpenStorages() {
        for (Map.Entry<String, Inventory> entry : new HashMap<>(openStorages).entrySet()) {
            saveStorage(entry.getKey(), entry.getValue());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        try {
            if (event.getInventory().getHolder() instanceof LandStorageHolder holder) {
                saveStorage(holder.landId, event.getInventory());
            }
        } catch (Exception ignored) {
        }
    }
          }
      
