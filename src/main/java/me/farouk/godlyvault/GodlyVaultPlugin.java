package me.farouk.godlyvault;

import org.bukkit.plugin.java.JavaPlugin;

public final class GodlyVaultPlugin extends JavaPlugin {
    private VaultEvent event;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        VaultEvent loading = new VaultEvent(this);
        loading.loadState(); // if this throws, onDisable must not overwrite state.yml
        event = loading;
        getServer().getPluginManager().registerEvents(new VaultListener(this, event), this);
        VaultCommand command = new VaultCommand(this, event);
        getCommand("gv").setExecutor(command);
        getCommand("gv").setTabCompleter(command);
        getCommand("undo").setExecutor(command);
        getServer().getScheduler().runTaskTimer(this, event::tick, 20L, 5L);
    }

    @Override
    public void onDisable() {
        if (event != null) event.shutdown();
    }
}
