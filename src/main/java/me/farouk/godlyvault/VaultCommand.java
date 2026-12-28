package me.farouk.godlyvault;

import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.*;

public final class VaultCommand implements TabExecutor {
    private final GodlyVaultPlugin plugin;
    private final VaultEvent vault;
    private final Map<String, Long> confirm = new HashMap<>();

    VaultCommand(GodlyVaultPlugin plugin, VaultEvent vault) {
        this.plugin = plugin;
        this.vault = vault;
    }

    @Override
    public boolean onCommand(CommandSender s, Command command, String label, String[] args) {
        if (command.getName().equals("undo")) {
            undo(s, args.length > 0 && args[0].equalsIgnoreCase("confirm"));
            return true;
        }
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        Player p = s instanceof Player x ? x : null;

        switch (sub) {
            case "join" -> {
                Tier tier = args.length > 1 ? Tier.parse(args[1]) : null;
                if (p == null || tier == null) s.sendMessage("§cUse in game: /gv join <easy|medium|hard>");
                else if (p.hasPermission("godlyvault.play")) s.sendMessage(vault.join(p, tier));
                return true;
            }
            case "leave" -> { if (p != null) s.sendMessage(vault.leave(p)); return true; }
            case "prices" -> {
                for (Tier t : Tier.values()) s.sendMessage(t.label + "§7: " + vault.price(t));
                return true;
            }
            default -> { }
        }
        if (!s.hasPermission("godlyvault.admin")) {
            s.sendMessage("§e/gv join <tier> §7| §e/gv leave §7| §e/gv prices");
            return true;
        }
        try {
            switch (sub) {
                case "setorigin" -> s.sendMessage(p == null ? "In game only." : vault.setOrigin(p.getLocation()));
                case "build" -> s.sendMessage(vault.build());
                case "bypass" -> {
                    if (p == null) s.sendMessage("In game only.");
                    else {
                        boolean on = !p.hasPermission("godlyvault.bypass");
                        p.addAttachment(plugin, "godlyvault.bypass", on);
                        s.sendMessage("Bypass " + (on ? "ON" : "OFF") + " (until you relog).");
                    }
                }
                case "add" -> {
                    Player target = args.length > 2 ? Bukkit.getPlayerExact(args[1]) : null;
                    Tier tier = args.length > 2 ? Tier.parse(args[2]) : null;
                    if (target == null || tier == null || vault.status() != VaultEvent.State.IDLE)
                        s.sendMessage("Use while idle: /gv add <online player> <tier>");
                    else { vault.addFree(target, tier); s.sendMessage("Added " + target.getName()); }
                }
                case "start" -> {
                    // "start" = everyone who joined, "start all" / "start A B" = also add those for free as Easy
                    if (vault.status() == VaultEvent.State.IDLE) {
                        if (args.length == 2 && args[1].equalsIgnoreCase("all")) {
                            for (Player o : Bukkit.getOnlinePlayers())
                                if (!o.equals(p) && !o.hasPermission("godlyvault.bypass")) vault.addFree(o, Tier.EASY);
                        } else for (int i = 1; i < args.length; i++) {
                            Player o = Bukkit.getPlayerExact(args[i]);
                            if (o != null) vault.addFree(o, Tier.EASY);
                            else s.sendMessage("Not online: " + args[i]);
                        }
                    }
                    s.sendMessage(vault.start());
                }
                case "end", "release" -> s.sendMessage(vault.end());
                case "lock", "unlock" -> {
                    vault.setLocked(sub.equals("lock"));
                    s.sendMessage("Sign-ups " + (vault.locked() ? "locked." : "unlocked."));
                }
                case "reset" -> s.sendMessage(vault.reset());
                case "reload" -> {
                    if (vault.built()) s.sendMessage("Undo the vault before reloading layout config.");
                    else { plugin.reloadConfig(); s.sendMessage("Config reloaded."); }
                }
                case "setspawn" -> {
                    Tier tier = args.length > 2 ? Tier.parse(args[1]) : null;
                    int level = args.length > 2 && args[2].matches("[1-5]") ? Integer.parseInt(args[2]) : 0;
                    if (p == null || tier == null || level == 0) s.sendMessage("/gv setspawn <tier> <1-5> (stand inside the arena)");
                    else s.sendMessage(vault.setSpawn(tier, level, p.getLocation()) ? "Spawn set." : "Stand inside the arena.");
                }
                case "setbutton" -> {
                    Block b = p == null ? null : p.getTargetBlockExact(6);
                    if (b == null || args.length < 2 || !args[1].matches("(easy|medium|hard)\\.l[1-5]\\.secret|hard\\.l[35]\\.seal-(left|right)"))
                        s.sendMessage("Look at a button: /gv setbutton <tier>.l<1-5>.secret | hard.l<3|5>.seal-left|right");
                    else s.sendMessage(vault.setButton(args[1], b) ? "Button bound." : "That isn't a button inside the arena.");
                }
                case "status" -> s.sendMessage("State: " + vault.status() + ", locked: " + vault.locked()
                        + ", players: " + vault.members.size());
                case "undo" -> undo(s, args.length > 1 && args[1].equalsIgnoreCase("confirm"));
                default -> s.sendMessage("§6/gv §esetorigin, build, add, start [all|names], end, lock, unlock, reset, "
                        + "setspawn, setbutton, bypass, status, reload, undo, join, leave, prices");
            }
        } catch (IOException e) {
            s.sendMessage("§cFile error, check console.");
            plugin.getLogger().severe(e.toString());
        }
        return true;
    }

    private void undo(CommandSender s, boolean confirmed) {
        if (!s.hasPermission("godlyvault.admin")) { s.sendMessage("§cNo permission."); return; }
        if (confirmed && confirm.getOrDefault(s.getName(), 0L) > System.currentTimeMillis()) {
            confirm.remove(s.getName());
            s.sendMessage(vault.undo());
        } else {
            confirm.put(s.getName(), System.currentTimeMillis() + 30_000);
            s.sendMessage("§cThis removes the vault and restores the terrain. §eType /undo confirm within 30s.");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command command, String alias, String[] args) {
        List<String> options = List.of();
        if (command.getName().equals("undo")) options = List.of("confirm");
        else if (args.length == 1) options = s.hasPermission("godlyvault.admin")
                ? List.of("setorigin", "build", "add", "start", "end", "lock", "unlock", "reset", "setspawn",
                          "setbutton", "bypass", "status", "reload", "undo", "join", "leave", "prices")
                : List.of("join", "leave", "prices");
        else if (args.length == 2 && (args[0].equals("join") || args[0].equals("setspawn"))) options = List.of("easy", "medium", "hard");
        else return null;
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.startsWith(prefix)).toList();
    }
}
