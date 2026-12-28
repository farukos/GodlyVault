package me.farouk.godlyvault;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.Locale;

public final class VaultListener implements Listener {
    private final GodlyVaultPlugin plugin;
    private final VaultEvent vault;

    VaultListener(GodlyVaultPlugin plugin, VaultEvent vault) {
        this.plugin = plugin;
        this.vault = vault;
    }

    private boolean in(Player p) { return vault.insideMember(p) != null; }
    private static boolean bypass(Player p) { return p.hasPermission("godlyvault.bypass"); }
    private void deny(Cancellable e, boolean when) { if (when) e.setCancelled(true); }

    // ---- movement and containment

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (e instanceof PlayerTeleportEvent || !vault.built()) return;
        Player p = e.getPlayer();
        VaultEvent.Member m = vault.insideMember(p);
        Location to = e.getTo();
        if (m != null) {
            if (to.getY() < vault.fallLine() || !vault.inArena(to)) vault.respawnAtCheckpoint(p, m);
        } else if (vault.inArena(to) && !bypass(p)) {
            if (!vault.inArena(e.getFrom())) e.setCancelled(true);
            else vault.keepOut(p);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        if (!vault.built() || vault.teleporting.contains(p.getUniqueId()) || bypass(p)) return;
        if (in(p)) {
            var cause = e.getCause();
            boolean harmless = (cause == PlayerTeleportEvent.TeleportCause.UNKNOWN
                    || cause == PlayerTeleportEvent.TeleportCause.DISMOUNT) && vault.inArena(e.getTo());
            deny(e, !harmless);
        } else {
            deny(e, vault.inArena(e.getTo()));
        }
    }

    @EventHandler public void onPortal(PlayerPortalEvent e) { deny(e, in(e.getPlayer())); }

    @EventHandler public void onJoin(PlayerJoinEvent e) { vault.onJoin(e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!in(p) || p.hasPermission("godlyvault.admin")) return;
        String cmd = e.getMessage().substring(1).split(" ")[0].toLowerCase(Locale.ROOT);
        if (!plugin.getConfig().getStringList("allowed-commands").contains(cmd)) {
            e.setCancelled(true);
            p.sendMessage("§cThe gods block that command in here.");
        }
    }

    // ---- no damage, no PvP, no death

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && in(p)) {
            // /kill cannot be blocked reliably; onDeath covers it
            e.setCancelled(true);
            p.setFireTicks(0);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        Entity source = e.getDamager();
        if (source instanceof Projectile pr && pr.getShooter() instanceof Player shooter) source = shooter;
        if (source instanceof Player p && (in(p) || vault.inArena(e.getEntity().getLocation()) && !bypass(p)))
            e.setCancelled(true);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        if (!in(e.getEntity())) return;
        e.setKeepInventory(true);
        e.setKeepLevel(true);
        e.getDrops().clear();
        e.setDroppedExp(0);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent e) {
        VaultEvent.Member m = vault.insideMember(e.getPlayer());
        if (m != null) e.setRespawnLocation(vault.spawn(m.tier, m.segment));
    }

    // ---- anti-cheese

    @EventHandler public void onLaunch(ProjectileLaunchEvent e) {
        deny(e, e.getEntity().getShooter() instanceof Player p && in(p));
    }
    @EventHandler public void onFish(PlayerFishEvent e) { deny(e, in(e.getPlayer())); }
    @EventHandler public void onGlide(EntityToggleGlideEvent e) {
        deny(e, e.isGliding() && e.getEntity() instanceof Player p && in(p));
    }
    @EventHandler public void onFly(PlayerToggleFlightEvent e) { deny(e, e.isFlying() && in(e.getPlayer())); }
    @EventHandler public void onRiptide(PlayerRiptideEvent e) {
        VaultEvent.Member m = vault.insideMember(e.getPlayer());
        if (m != null) vault.respawnAtCheckpoint(e.getPlayer(), m);
    }
    @EventHandler public void onConsume(PlayerItemConsumeEvent e) { deny(e, in(e.getPlayer())); }

    // ---- buttons and item use

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        VaultEvent.Member m = vault.insideMember(p);
        Block b = e.getClickedBlock();
        if (m == null) {
            if (b != null && vault.inArena(b) && !bypass(p)) e.setCancelled(true);
            return;
        }
        // block every item use (pearls, wind charges, rockets, buckets...), but let the block itself react
        e.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || b == null || e.getHand() != EquipmentSlot.HAND) return;
        VaultEvent.Button button = vault.buttons.get(VaultEvent.Cell.of(b));
        if (button != null) vault.press(p, m, button);
    }

    @EventHandler public void onEntityClick(PlayerInteractEntityEvent e) { deny(e, in(e.getPlayer())); }

    // ---- block protection

    @EventHandler(priority = EventPriority.HIGH)
    public void onBlockDamage(BlockDamageEvent e) {
        VaultEvent.Member m = vault.insideMember(e.getPlayer());
        VaultEvent.Node n = vault.nodes.get(VaultEvent.Cell.of(e.getBlock()));
        if (m != null && n != null && n.tier() == m.tier && e.getBlock().getType() == n.material()) e.setInstaBreak(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (!vault.inArena(e.getBlock())) return;
        Player p = e.getPlayer();
        VaultEvent.Member m = vault.insideMember(p);
        VaultEvent.Node n = vault.nodes.get(VaultEvent.Cell.of(e.getBlock()));
        if (m != null && n != null && n.tier() == m.tier && e.getBlock().getType() == n.material()) {
            e.setDropItems(false);
            e.setExpToDrop(0);
            vault.mine(p, n);
        } else if (m != null || !bypass(p)) {
            e.setCancelled(true);
        }
    }

    @EventHandler public void onPlace(BlockPlaceEvent e) {
        deny(e, vault.inArena(e.getBlock()) && (in(e.getPlayer()) || !bypass(e.getPlayer())));
    }
    @EventHandler public void onEmpty(PlayerBucketEmptyEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onFill(PlayerBucketFillEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onFlow(BlockFromToEvent e) { deny(e, vault.inArena(e.getToBlock())); }
    @EventHandler public void onBurn(BlockBurnEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onIgnite(BlockIgniteEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onFade(BlockFadeEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onForm(BlockFormEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onSpread(BlockSpreadEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onGrow(BlockGrowEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onTree(StructureGrowEvent e) {
        deny(e, e.getBlocks().stream().anyMatch(s -> vault.inArena(s.getLocation())));
    }
    @EventHandler public void onEntityChange(EntityChangeBlockEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onPistonOut(BlockPistonExtendEvent e) {
        deny(e, vault.inArena(e.getBlock().getRelative(e.getDirection()))
                || e.getBlocks().stream().anyMatch(b -> vault.inArena(b) || vault.inArena(b.getRelative(e.getDirection()))));
    }
    @EventHandler public void onPistonIn(BlockPistonRetractEvent e) {
        deny(e, e.getBlocks().stream().anyMatch(vault::inArena));
    }
    @EventHandler public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(vault::inArena); }
    @EventHandler public void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(vault::inArena); }
    @EventHandler public void onHangingBreak(HangingBreakEvent e) { deny(e, vault.inArena(e.getEntity().getLocation())); }
    @EventHandler public void onHangingPlace(HangingPlaceEvent e) { deny(e, vault.inArena(e.getBlock())); }
    @EventHandler public void onSpawn(CreatureSpawnEvent e) { deny(e, vault.inArena(e.getLocation())); }
}
