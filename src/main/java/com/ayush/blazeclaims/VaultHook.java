package com.ayush.blazeclaims;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.lang.reflect.Method;

public class VaultHook {

    private final BlazeClaims plugin;
    private Object economyProvider;
    private boolean hookActive = false;

    public VaultHook(BlazeClaims plugin) {
        this.plugin = plugin;
    }

    public void init() {
        try {
            Plugin vaultPlugin = Bukkit.getPluginManager().getPlugin("Vault");
            if (vaultPlugin == null || !vaultPlugin.isEnabled()) {
                plugin.getLogger().info("Vault not found. Land bank will operate in standalone mode.");
                return;
            }

            Class<?> econClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(econClass);
            if (rsp == null || rsp.getProvider() == null) {
                plugin.getLogger().info("No Vault economy provider registered. Using standalone land bank.");
                return;
            }

            this.economyProvider = rsp.getProvider();
            this.hookActive = true;
            plugin.getLogger().info("Vault economy hooked successfully!");
        } catch (Throwable ex) {
            this.hookActive = false;
            plugin.getLogger().info("Vault economy unavailable: " + ex.getMessage());
        }
    }

    public boolean isEconomyAvailable() {
        return hookActive && economyProvider != null;
    }

    public double getBalance(OfflinePlayer player) {
        if (!isEconomyAvailable() || player == null) return 0.0;
        try {
            Method m = economyProvider.getClass().getMethod("getBalance", OfflinePlayer.class);
            Object res = m.invoke(economyProvider, player);
            return res instanceof Double d ? d : 0.0;
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    public boolean withdrawPlayer(OfflinePlayer player, double amount) {
        if (!isEconomyAvailable() || player == null || amount <= 0.0) return false;
        try {
            Method m = economyProvider.getClass().getMethod("withdrawPlayer", OfflinePlayer.class, double.class);
            Object resp = m.invoke(economyProvider, player, amount);
            Object ok = resp.getClass().getMethod("transactionSuccess").invoke(resp);
            return ok instanceof Boolean b && b;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean depositPlayer(OfflinePlayer player, double amount) {
        if (!isEconomyAvailable() || player == null || amount <= 0.0) return false;
        try {
            Method m = economyProvider.getClass().getMethod("depositPlayer", OfflinePlayer.class, double.class);
            Object resp = m.invoke(economyProvider, player, amount);
            Object ok = resp.getClass().getMethod("transactionSuccess").invoke(resp);
            return ok instanceof Boolean b && b;
        } catch (Throwable ignored) {
            return false;
        }
    }
    }
              
