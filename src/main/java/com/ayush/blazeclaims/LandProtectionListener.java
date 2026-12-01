package com.ayush.blazeclaims;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;

import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

public class LandProtectionListener implements Listener {

    private final BlazeClaims plugin;
    private final Map<UUID, String> lastZoneState = new HashMap<>();

    public LandProtectionListener(BlazeClaims plugin) {
        this.plugin = plugin;
    }

    private boolean canBypass(Player player) {
        if (player == null) return false;
        return plugin.getConfig().getBoolean("settings.allow-admin-bypass", true)
                && player.hasPermission("blazeclaims.admin");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        try {
            Player player = event.getPlayer();
            Block block = event.getBlock();
            if (player == null || block == null || canBypass(player)) return;

            LandData land = plugin.getClaimManager().getClaim(block.getChunk());
            if (land != null && !land.hasAction(player.getUniqueId(), LandData.LandAction.BUILD)) {
                event.setCancelled(true);
                player.sendMessage(plugin.msg(plugin.getMessageRaw("protection.break-denied", "<red>You cannot break blocks in this claimed land!")));
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        try {
            Player player = event.getPlayer();
            Block block = event.getBlockPlaced();
            if (player == null || block == null || canBypass(player)) return;

            LandData land = plugin.getClaimManager().getClaim(block.getChunk());
            if (land != null && !land.hasAction(player.getUniqueId(), LandData.LandAction.BUILD)) {
                event.setCancelled(true);
                player.sendMessage(plugin.msg(plugin.getMessageRaw("protection.place-denied", "<red>You cannot place blocks in this claimed land!")));
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        try {
            Player player = event.getPlayer();
            Block clicked = event.getClickedBlock();
            if (player == null || clicked == null || canBypass(player)) return;

            LandData land = plugin.getClaimManager().getClaim(clicked.getChunk());
            if (land == null || land.hasAction(player.getUniqueId(), LandData.LandAction.INTERACT)) {
                return;
            }

            Material type = clicked.getType();
            String name = type.name();

            if (isContainer(name)) {
                boolean allowed = land.getFlag("container-access", plugin.getDefaultFlags().getOrDefault("container-access", false));
                if (!allowed) {
                    event.setCancelled(true);
                    player.sendMessage(plugin.msg(plugin.getMessageRaw("protection.container-denied", "<red>Container access is disabled in this land!")));
                }
                return;
            }

            if (isDoorOrSwitch(name)) {
                boolean allowed = land.getFlag("door-interact", plugin.getDefaultFlags().getOrDefault("door-interact", false));
                if (!allowed) {
                    event.setCancelled(true);
                    player.sendMessage(plugin.msg(plugin.getMessageRaw("protection.door-denied", "<red>Doors and switches are disabled in this land!")));
                }
                return;
            }

            event.setCancelled(true);
            player.sendMessage(plugin.msg(plugin.getMessageRaw("protection.interact-denied", "<red>You cannot interact with blocks in this claimed land!")));
        } catch (Exception ignored) {
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        try {
            Entity victimEntity = event.getEntity();
            if (victimEntity == null) return;

            LandData land = plugin.getClaimManager().getClaim(victimEntity.getLocation().getChunk());
            if (land == null) return;

            if (victimEntity instanceof Player) {
                Player attacker = resolveAttacker(event.getDamager());
                if (attacker != null) {
                    boolean pvpAllowed = land.getFlag("pvp", plugin.getDefaultFlags().getOrDefault("pvp", false));
                    if (!pvpAllowed) {
                        event.setCancelled(true);
                        attacker.sendMessage(plugin.msg(plugin.getMessageRaw("protection.pvp-denied", "<red>PvP is disabled in this land!")));
                        return;
                    }
                }
            }

            if (victimEntity instanceof LivingEntity && !(victimEntity instanceof Player)) {
                boolean combatAllowed = land.getFlag("combat", plugin.getDefaultFlags().getOrDefault("combat", true));
                if (!combatAllowed) {
                    event.setCancelled(true);
                    Player attacker = resolveAttacker(event.getDamager());
                    if (attacker != null && !canBypass(attacker)) {
                        attacker.sendMessage(plugin.msg(plugin.getMessageRaw("protection.combat-denied", "<red>Combat is disabled in this land!")));
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        try {
            if (event.getLocation() == null) return;
            LandData land = plugin.getClaimManager().getClaim(event.getLocation().getChunk());
            if (land != null) {
                boolean mobSpawnAllowed = land.getFlag("mob-spawn", plugin.getDefaultFlags().getOrDefault("mob-spawn", true));
                if (!mobSpawnAllowed) {
                    event.setCancelled(true);
                }
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplosion(EntityExplodeEvent event) {
        try {
            if (event.blockList() == null || event.blockList().isEmpty()) return;
            Iterator<Block> it = event.blockList().iterator();
            while (it.hasNext()) {
                Block block = it.next();
                if (block == null) continue;
                LandData land = plugin.getClaimManager().getClaim(block.getChunk());
                if (land != null) {
                    boolean explosionsAllowed = land.getFlag("explosions", plugin.getDefaultFlags().getOrDefault("explosions", false));
                    if (!explosionsAllowed) {
                        it.remove();
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFireBurn(BlockBurnEvent event) {
        try {
            Block block = event.getBlock();
            if (block == null) return;
            LandData land = plugin.getClaimManager().getClaim(block.getChunk());
            if (land != null) {
                boolean fireAllowed = land.getFlag("fire-spread", plugin.getDefaultFlags().getOrDefault("fire-spread", false));
                if (!fireAllowed) {
                    event.setCancelled(true);
                }
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFireSpread(BlockSpreadEvent event) {
        try {
            if (event.getSource().getType() != Material.FIRE) return;
            Block block = event.getBlock();
            if (block == null) return;
            LandData land = plugin.getClaimManager().getClaim(block.getChunk());
            if (land != null) {
                boolean fireAllowed = land.getFlag("fire-spread", plugin.getDefaultFlags().getOrDefault("fire-spread", false));
                if (!fireAllowed) {
                    event.setCancelled(true);
                }
            }
        } catch (Exception ignored) {
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        try {
            if (event.getTo() == null) return;
            Player player = event.getPlayer();
            if (player == null) return;

            Chunk fromChunk = event.getFrom().getChunk();
            Chunk toChunk = event.getTo().getChunk();
            if (fromChunk.getX() == toChunk.getX()
                    && fromChunk.getZ() == toChunk.getZ()
                    && fromChunk.getWorld().equals(toChunk.getWorld())) {
                return;
            }

            LandData toLand = plugin.getClaimManager().getClaim(toChunk);
            if (toLand != null && toLand.isBanned(player.getUniqueId()) && !canBypass(player)) {
                event.setCancelled(true);
                player.sendMessage(plugin.msg(plugin.getMessageRaw("trust-and-ban.you-are-banned", "<red>You are banned from entering this land!")));
                return;
            }

            if (plugin.isLandFlyActive(player.getUniqueId()) && !canBypass(player)) {
                boolean canFlyHere = toLand != null && toLand.isTrusted(player.getUniqueId());
                if (!canFlyHere) {
                    plugin.setLandFly(player, false);
                }
            }

            WorldGuardRegionManager.RegionMessageData wgRegion = plugin.getRegionManager() != null
                    ? plugin.getRegionManager().getRegionAt(event.getTo())
                    : null;

            String stateKey;
            if (toLand != null) {
                stateKey = "LAND:" + toLand.getLandId();
            } else if (wgRegion != null && wgRegion.enabled()) {
                stateKey = "WG:" + wgRegion.regionId();
            } else {
                stateKey = "WILDERNESS:" + toChunk.getWorld().getName();
            }

            String previous = lastZoneState.get(player.getUniqueId());
            if (stateKey.equals(previous)) {
                return;
            }
            lastZoneState.put(player.getUniqueId(), stateKey);

            if (!plugin.getConfig().getBoolean("settings.show-enter-leave-titles", true)) {
                return;
            }

            int fadeIn = Math.max(0, plugin.getConfig().getInt("settings.title-fade-in-ms", 200));
            int stay = Math.max(200, plugin.getConfig().getInt("settings.title-stay-ms", 1200));
            int fadeOut = Math.max(0, plugin.getConfig().getInt("settings.title-fade-out-ms", 300));
            Title.Times times = Title.Times.times(
                    Duration.ofMillis(fadeIn),
                    Duration.ofMillis(stay),
                    Duration.ofMillis(fadeOut)
            );

            if (toLand != null) {
                String ownerName = plugin.getOwnerName(toLand.getOwner());
                String roleName = toLand.getRole(player.getUniqueId()).name();
                String titleRaw = plugin.getMessageRaw("titles.claimed-title", "<gold><bold>{land}</bold></gold>")
                        .replace("{land}", toLand.getLandName())
                        .replace("{owner}", ownerName);
                String subtitleRaw = plugin.getMessageRaw("titles.claimed-subtitle", "<yellow>Owner: <white>{owner}</white> <gray>| <yellow>Role: <white>{role}</white></yellow>")
                        .replace("{owner}", ownerName)
                        .replace("{role}", roleName);
                player.showTitle(Title.title(plugin.rawComponent(titleRaw), plugin.rawComponent(subtitleRaw), times));
                return;
            }

            if (wgRegion != null && wgRegion.enabled()
                    && plugin.getConfig().getBoolean("worldguard.override-wilderness-in-regions", true)) {
                Component titleComp = plugin.rawComponent(wgRegion.title());
                Component subComp = plugin.rawComponent(wgRegion.subtitle());
                player.showTitle(Title.title(titleComp, subComp, times));
                if (wgRegion.actionbar() != null && !wgRegion.actionbar().isBlank()) {
                    player.sendActionBar(plugin.rawComponent(wgRegion.actionbar()));
                }
                return;
            }

            String wildTitle = plugin.getMessageRaw("titles.wilderness-title", "<green><bold>WILDERNESS</bold></green>");
            String wildSubtitle = plugin.getMessageRaw("titles.wilderness-subtitle", "<green><bold>Feel the wild</bold></green>");
            player.showTitle(Title.title(plugin.rawComponent(wildTitle), plugin.rawComponent(wildSubtitle), times));

            if (plugin.getConfig().getBoolean("settings.show-danger-zone-message", true)) {
                String dangerMsg = plugin.getMessageRaw("titles.wilderness-actionbar", "<red>You're in danger zone!</red>");
                if (!dangerMsg.isBlank()) {
                    player.sendActionBar(plugin.rawComponent(dangerMsg));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private Player resolveAttacker(Entity damager) {
        if (damager instanceof Player p) {
            return p;
        }
        if (damager instanceof org.bukkit.entity.Projectile proj && proj.getShooter() instanceof Player p) {
            return p;
        }
        return null;
    }

    private boolean isContainer(String materialName) {
        return materialName.contains("CHEST")
                || materialName.contains("BARREL")
                || materialName.contains("FURNACE")
                || materialName.contains("SHULKER")
                || materialName.contains("HOPPER")
                || materialName.contains("DISPENSER")
                || materialName.contains("DROPPER")
                || materialName.equals("BREWING_STAND")
                || materialName.equals("ANVIL")
                || materialName.equals("CHIPPED_ANVIL")
                || materialName.equals("DAMAGED_ANVIL");
    }

    private boolean isDoorOrSwitch(String materialName) {
        return materialName.contains("DOOR")
                || materialName.contains("GATE")
                || materialName.contains("BUTTON")
                || materialName.contains("LEVER")
                || materialName.contains("PRESSURE_PLATE");
    }
          }
  
