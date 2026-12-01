package com.ayush.blazeclaims;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class LandGuiManager implements Listener {

    private static final List<String> FLAG_ORDER = List.of(
            "pvp",
            "explosions",
            "fire-spread",
            "mob-spawn",
            "mob-griefing",
            "container-access",
            "door-interact",
            "combat"
    );

    private static class LandMenuHolder implements InventoryHolder {
        private final String landId;
        private Inventory inventory;

        private LandMenuHolder(String landId) {
            this.landId = landId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final BlazeClaims plugin;

    public LandGuiManager(BlazeClaims plugin) {
        this.plugin = plugin;
    }

    public void openMainMenu(Player player, Chunk chunk) {
        if (player == null || chunk == null) return;

        try {
            LandData land = plugin.getClaimManager().getClaim(chunk);
            if (land == null) {
                player.sendMessage(plugin.msg(plugin.getMessageRaw("gui.must-claim-first", "<red>Claim this chunk first (<white>/land claim</white>) to open settings!")));
                return;
            }

            boolean allowBypass = plugin.getConfig().getBoolean("settings.allow-admin-bypass", true)
                    && player.hasPermission("blazeclaims.admin");
            if (!land.hasAction(player.getUniqueId(), LandData.LandAction.MANAGE_SETTINGS) && !allowBypass) {
                player.sendMessage(plugin.msg(plugin.getMessageRaw("gui.owner-only-menu", "<red>Only the land owner can modify land settings!")));
                return;
            }

            String titleRaw = plugin.getConfig().getString("gui.main-menu-title", "BLAZECLAIMS - Land Settings")
                    .replace("{land}", land.getLandName());
            Component titleComp = plugin.rawComponent(titleRaw);

            LandMenuHolder holder = new LandMenuHolder(land.getLandId());
            Inventory inv = Bukkit.createInventory(holder, 27, titleComp);
            holder.inventory = inv;

            Material enabledMat = resolveMaterial(plugin.getConfig().getString("gui.enabled-icon", "LIME_DYE"), Material.LIME_DYE);
            Material disabledMat = resolveMaterial(plugin.getConfig().getString("gui.disabled-icon", "RED_DYE"), Material.RED_DYE);
            Material borderMat = resolveMaterial(plugin.getConfig().getString("gui.border-button-icon", "COMPASS"), Material.COMPASS);

            String enabledText = plugin.getMessageRaw("gui.status-enabled", "<green>ENABLED");
            String disabledText = plugin.getMessageRaw("gui.status-disabled", "<red>DISABLED");
            String nameTemplate = plugin.getMessageRaw("gui.flag-item-name", "<yellow>Flag: <white>{flag}</white>");
            String statusTemplate = plugin.getMessageRaw("gui.flag-item-status-line", "<gray>Status: {status}");
            String clickTemplate = plugin.getMessageRaw("gui.flag-item-click-line", "<dark_gray>Click to toggle");

            int[] slots = {10, 11, 12, 13, 14, 15, 16, 21};
            for (int i = 0; i < FLAG_ORDER.size(); i++) {
                String flagKey = FLAG_ORDER.get(i);
                boolean fallback = plugin.getDefaultFlags().getOrDefault(flagKey, false);
                boolean active = land.getFlag(flagKey, fallback);

                ItemStack item = new ItemStack(active ? enabledMat : disabledMat);
                ItemMeta meta = item.getItemMeta();
                if (meta != null) {
                    meta.displayName(plugin.rawComponent(nameTemplate.replace("{flag}", flagKey)));
                    List<Component> lore = new ArrayList<>();
                    lore.add(plugin.rawComponent(statusTemplate.replace("{status}", active ? enabledText : disabledText)));
                    lore.add(plugin.rawComponent(clickTemplate));
                    meta.lore(lore);
                    item.setItemMeta(meta);
                }
                inv.setItem(slots[i], item);
            }

            ItemStack borderBtn = new ItemStack(borderMat);
            ItemMeta borderMeta = borderBtn.getItemMeta();
            if (borderMeta != null) {
                borderMeta.displayName(plugin.rawComponent(plugin.getMessageRaw("gui.border-item-name", "<aqua>Show Chunk Border")));
                List<Component> borderLore = new ArrayList<>();
                borderLore.add(plugin.rawComponent(plugin.getMessageRaw("gui.border-item-lore", "<gray>View the borders of your current chunk")));
                borderMeta.lore(borderLore);
                borderBtn.setItemMeta(borderMeta);
            }
            inv.setItem(23, borderBtn);

            player.openInventory(inv);
        } catch (Exception ex) {
            plugin.getLogger().warning("Error opening land GUI: " + ex.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        try {
            if (!(event.getInventory().getHolder() instanceof LandMenuHolder holder)) {
                return;
            }
            event.setCancelled(true);

            if (!(event.getWhoClicked() instanceof Player player)) {
                return;
            }

            LandData land = plugin.getClaimManager().getLandById(holder.landId);
            if (land == null) {
                player.closeInventory();
                return;
            }

            int slot = event.getRawSlot();
            if (slot == 23) {
                player.closeInventory();
                player.performCommand("lands border show");
                return;
            }

            int[] slots = {10, 11, 12, 13, 14, 15, 16, 21};
            int matchedIndex = -1;
            for (int i = 0; i < slots.length; i++) {
                if (slots[i] == slot) {
                    matchedIndex = i;
                    break;
                }
            }
            if (matchedIndex == -1 || matchedIndex >= FLAG_ORDER.size()) {
                return;
            }

            String flagKey = FLAG_ORDER.get(matchedIndex);
            boolean current = land.getFlag(flagKey, plugin.getDefaultFlags().getOrDefault(flagKey, false));
            boolean next = !current;
            land.setFlag(flagKey, next);

            if (plugin.getConfig().getBoolean("settings.auto-save-on-change", true)) {
                plugin.getClaimManager().saveClaims();
            }

            String statusLabel = next
                    ? plugin.getMessageRaw("gui.status-enabled", "<green>ENABLED")
                    : plugin.getMessageRaw("gui.status-disabled", "<red>DISABLED");

            String toggledMsg = plugin.getMessageRaw("gui.flag-toggled", "<yellow>Flag <white>{flag}</white> is now {status}<yellow>!")
                    .replace("{flag}", flagKey)
                    .replace("{status}", statusLabel);
            player.sendMessage(plugin.msg(toggledMsg));

            openMainMenu(player, player.getLocation().getChunk());
        } catch (Exception ex) {
            plugin.getLogger().warning("Error handling GUI click: " + ex.getMessage());
        }
    }

    private Material resolveMaterial(String rawName, Material fallback) {
        if (rawName == null || rawName.isBlank()) {
            return fallback;
        }
        try {
            Material mat = Material.matchMaterial(rawName.trim().toUpperCase(Locale.ROOT));
            return mat != null ? mat : fallback;
        } catch (Exception ex) {
            return fallback;
        }
    }
              }
                 
