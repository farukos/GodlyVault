package me.farouk.godlyvault;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;

/** A paid fee is stored as "xp:10", "money:5000.0" or "item:DIAMOND:24" so it can be refunded exactly. */
public final class Fees {
    private Fees() {}

    /** @return receipt string, or null if the player cannot pay (nothing is taken). */
    public static String charge(Player p, Tier tier, FileConfiguration cfg) {
        String path = "prices." + tier.key() + ".";
        String type = cfg.getString(path + "type", "xp");
        double amount = cfg.getDouble(path + "amount", 0);
        if (amount <= 0) return "free";
        switch (type) {
            case "xp" -> {
                if (p.getLevel() < (int) amount) return null;
                p.setLevel(p.getLevel() - (int) amount);
                return "xp:" + (int) amount;
            }
            case "item" -> {
                Material m = Material.matchMaterial(cfg.getString(path + "material", "DIAMOND"));
                // only plain items count, so renamed/enchanted stuff is never eaten
                if (m == null || !p.getInventory().containsAtLeast(new ItemStack(m), (int) amount)) return null;
                p.getInventory().removeItem(new ItemStack(m, (int) amount));
                return "item:" + m.name() + ":" + (int) amount;
            }
            case "money" -> { return money("withdrawPlayer", p, amount) ? "money:" + amount : null; }
            default -> { return null; }
        }
    }

    public static void refund(Player p, String receipt) {
        String[] r = receipt.split(":");
        switch (r[0]) {
            case "xp" -> p.setLevel(p.getLevel() + Integer.parseInt(r[1]));
            case "item" -> p.getInventory()
                    .addItem(new ItemStack(Material.valueOf(r[1]), Integer.parseInt(r[2])))
                    .values().forEach(left -> p.getWorld().dropItem(p.getLocation(), left));
            case "money" -> {
                if (!money("depositPlayer", p, Double.parseDouble(r[1])))
                    Bukkit.getLogger().warning("Could not refund " + r[1] + " to " + p.getName());
            }
            default -> { }
        }
    }

    /** Vault through reflection, so there is no compile dependency on it. */
    private static boolean money(String method, OfflinePlayer p, double amount) {
        try {
            var vault = Bukkit.getPluginManager().getPlugin("Vault");
            if (vault == null) return false;
            Class<?> eco = Class.forName("net.milkbowl.vault.economy.Economy", true, vault.getClass().getClassLoader());
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(eco);
            if (rsp == null) return false;
            Object provider = rsp.getProvider();
            Object response = eco.getMethod(method, OfflinePlayer.class, double.class).invoke(provider, p, amount);
            return (boolean) response.getClass().getMethod("transactionSuccess").invoke(response);
        } catch (ReflectiveOperationException e) {
            Bukkit.getLogger().warning("Vault economy error: " + e);
            return false;
        }
    }
}
