package com.ayush.blazeclaims;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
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
import java.util.Map;
import java.util.UUID;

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

    private enum MenuType {
        MAIN,
        MEMBERS,
        WARPS,
        BANK
    }

    private static class LandMenuHolder implements InventoryHolder {
        private final String landId;
        private final MenuType menuType;
        private final List<String> warpNames = new ArrayList<>();
        private Inventory inventory;

        private LandMenuHolder(String landId, MenuType menuType) {
            this.landId = landId;
            this.menuType = menuType;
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
            LandMenuHolder holder = new LandMenuHolder(land.getLandId(), MenuType.MAIN);
            Inventory inv = Bukkit.createInventory(holder, 27, plugin.rawComponent(titleRaw));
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

            inv.setItem(22, createButton(Material.PLAYER_HEAD, "<aqua>Members Menu", List.of("<gray>View trusted members and roles")));
            inv.setItem(23, createButton(borderMat, "<aqua>Show Chunk Border", List.of("<gray>View the borders of your current chunk")));
            inv.setItem(24, createButton(Material.ENDER_PEARL, "<gold>Warps Menu", List.of("<gray>Teleport to land warps")));
            inv.setItem(25, createButton(Material.GOLD_INGOT, "<green>Land Bank Menu", List.of("<gray>Balance: <white>$" + plugin.formatMoney(land.getBankBalance()))));

            player.openInventory(inv);
        } catch (Exception ex) {
            plugin.getLogger().warning("Error opening land GUI: " + ex.getMessage());
        }
    }

    public void openMembersMenu(Player player, LandData land) {
        if (player == null || land == null) return;
        try {
            String titleRaw = plugin.getConfig().getString("gui.members-menu-title", "BLAZECLAIMS - Members")
                    .replace("{land}", land.getLandName());
            LandMenuHolder holder = new LandMenuHolder(land.getLandId(), MenuType.MEMBERS);
            Inventory inv = Bukkit.createInventory(holder, 27, plugin.rawComponent(titleRaw));
            holder.inventory = inv;

            inv.setItem(0, createButton(Material.DIAMOND_HELMET, "<gold>Owner: <white>" + plugin.getOwnerName(land.getOwner()), List.of("<gray>Full land control")));
            int slot = 1;
            for (Map.Entry<UUID, LandData.Role> entry : land.getMemberRoles().entrySet()) {
                if (slot >= 26) break;
                String pName = plugin.getOwnerName(entry.getKey());
                inv.setItem(slot++, createButton(Material.PLAYER_HEAD, "<yellow>" + pName, List.of("<gray>Role: <aqua>" + entry.getValue().name())));
            }
            inv.setItem(26, createButton(Material.ARROW, "<gray>Back to Settings", List.of("<gray>Return to main menu")));
            player.openInventory(inv);
        } catch (Exception ex) {
            plugin.getLogger().warning("Error opening members GUI: " + ex.getMessage());
        }
    }

    public void openWarpsMenu(Player player, LandData land) {
        if (player == null || land == null) return;
        try {
            String titleRaw = plugin.getConfig().getString("gui.warps-menu-title", "BLAZECLAIMS - Warps")
                    .replace("{land}", land.getLandName());
            LandMenuHolder holder = new LandMenuHolder(land.getLandId(), MenuType.WARPS);
            Inventory inv = Bukkit.createInventory(holder, 27, plugin.rawComponent(titleRaw));
            holder.inventory = inv;

            int slot = 0;
            for (Map.Entry<String, Location> entry : land.getWarps().entrySet()) {
                if (slot >= 26) break;
                holder.warpNames.add(entry.getKey());
                inv.setItem(slot++, createButton(Material.ENDER_PEARL, "<aqua>Warp: <white>" + entry.getKey(), List.of("<gray>Click to teleport")));
            }
            inv.setItem(26, createButton(Material.ARROW, "<gray>Back to Settings", List.of("<gray>Return to main menu")));
            player.openInventory(inv);
        } catch (Exception ex) {
            plugin.getLogger().warning("Error opening warps GUI: " + ex.getMessage());
        }
    }

    public void openBankMenu(Player player, LandData land) {
        if (player == null || land == null) return;
        try {
            String titleRaw = plugin.getConfig().getString("gui.bank-menu-title", "BLAZECLAIMS - Land Bank")
                    .replace("{land}", land.getLandName());
            LandMenuHolder holder = new LandMenuHolder(land.getLandId(), MenuType.BANK);
            Inventory inv = Bukkit.createInventory(holder, 27, plugin.rawComponent(titleRaw));
            holder.inventory = inv;

            inv.setItem(11, createButton(Material.EMERALD_BLOCK, "<green>Deposit $100", List.of("<gray>Add $100 to land bank")));
            inv.setItem(13, createButton(Material.GOLD_BLOCK, "<gold>Bank Balance", List.of("<green>$" + plugin.formatMoney(land.getBankBalance()))));
            inv.setItem(15, createButton(Material.REDSTONE_BLOCK, "<yellow>Withdraw $100", List.of("<gray>Take $100 from land bank")));
            inv.setItem(26, createButton(Material.ARROW, "<gray>Back to Settings", List.of("<gray>Return to main menu")));
            player.openInventory(inv);
        } catch (Exception ex) {
            plugin.getLogger().warning("Error opening bank GUI: " + ex.getMessage());
        }
    }

    private ItemStack createButton(Material mat, String name, List<String> loreLines) {
        Material safeMat = mat != null ? mat : Material.STONE;
        ItemStack stack = new ItemStack(safeMat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(plugin.rawComponent(name));
            if (loreLines != null && !loreLines.isEmpty()) {
                List<Component> lore = new ArrayList<>();
                for (String line : loreLines) {
                    lore.add(plugin.rawComponent(line));
                }
                meta.lore(lore);
            }
            stack.setItemMeta(meta);
        }
        return stack;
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
            if (holder.menuType == MenuType.MEMBERS || holder.menuType == MenuType.WARPS || holder.menuType == MenuType.BANK) {
                if (holder.menuType == MenuType.WARPS && slot >= 0 && slot < holder.warpNames.size()) {
                    String warpName = holder.warpNames.get(slot);
                    Location dest = land.getWarp(warpName);
                    player.closeInventory();
                    if (dest != null) {
                        player.teleport(dest);
                        player.sendMessage(plugin.msg(plugin.getMessageRaw("warps-bank-storage.warp-teleported", "<green>Teleported to warp <white>{warp}</white>!")
                                .replace("{warp}", warpName)));
                    }
                    return;
                }
                if (holder.menuType == MenuType.BANK) {
                    if (slot == 11) {
                        land.depositBank(100.0);
                        if (plugin.getConfig().getBoolean("settings.auto-save-on-change", true)) {
                            plugin.getClaimManager().saveClaims();
                        }
                        openBankMenu(player, land);
                        return;
                    }
                    if (slot == 15) {
                        land.withdrawBank(100.0);
                        if (plugin.getConfig().getBoolean("settings.auto-save-on-change", true)) {
                            plugin.getClaimManager().saveClaims();
                        }
                        openBankMenu(player, land);
                        return;
                    }
                }
                if (slot == 26) {
                    openMainMenu(player, player.getLocation().getChunk());
                }
                return;
            }

            if (slot == 22) {
                openMembersMenu(player, land);
                return;
            }
            if (slot == 23) {
                player.closeInventory();
                player.performCommand("lands border show");
                return;
            }
            if (slot == 24) {
                openWarpsMenu(player, land);
                return;
            }
            if (slot == 25) {
                openBankMenu(player, land);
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
                
