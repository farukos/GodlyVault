# GodlyVault

By [farukos](https://github.com/farukos). Part of **Godly SMP**, together with the [resource pack](https://github.com/farukos/godly-smp-pack).

A parkour vault event plugin for Minecraft SMP servers (Paper 1.21.4+, Java 21).
Three paid difficulty tiers, five themed levels, secret buttons, locked vault doors,
no fall deaths, no PvP, and `/undo` to put the terrain back.

**Status:** early version. It compiles, but test it on a copy of your world first.

## Download
Get [GodlyVault-1.0.0.jar](GodlyVault-1.0.0.jar) (click it, then the download button), put it in `plugins/` and restart.

## Build it
You need Git, Maven and JDK 21 or newer.

```
git clone https://github.com/farukos/GodlyVault.git
cd GodlyVault
mvn clean package
```

Copy `target/GodlyVault-1.0.0.jar` into your server's `plugins/` folder and restart.
Money prices need Vault plus an economy plugin. XP and item prices need nothing.

## First setup
1. Stand at the north-west bottom corner of an empty area (31 wide +X, 13 high, 141 long +Z). Flying high above the ground is easiest.
2. `/gv setorigin`, then `/gv build`.
3. Players: `/gv prices`, `/gv join easy|medium|hard`.
4. Admin: `/gv start` (everyone who joined), `/gv start all` or `/gv start Name1 Name2` (extra players join Easy free).

## Commands
| Command | What it does |
|---|---|
| `/gv join`, `leave`, `prices` | players |
| `/gv setorigin`, `build` | place the arena |
| `/gv add <player> <tier>` | free entry on a chosen tier |
| `/gv start`, `end` (`release`) | run the event / release everyone |
| `/gv lock`, `unlock` | close or open sign-ups |
| `/gv reset` | close gates, refill nodes (between events) |
| `/gv setspawn <tier> <1-5>` | move a checkpoint |
| `/gv setbutton <tier>.l<n>.secret` | bind the button you look at (also `hard.l3.seal-left` etc.) |
| `/gv bypass` | let yourself in and edit (turn OFF before testing) |
| `/gv status`, `reload` | info / reload config (only with no vault built) |
| `/undo` then `/undo confirm` (or `/gv undo`) | remove everything, restore terrain |

WorldEdit also uses `/undo`. If you have it, use `/gv undo`.

## The arena
Three walled lanes (Easy, Medium, Hard), each: Steps of Mortals, Gardens of Olympus, Forge of Hephaestus,
[Vault I door + treasury], Frozen Depths of Poseidon, Ascent of Zeus, [Godly Vault door + final room].

Secret button locations are in `config.yml`. Move them with `/gv setbutton` if your players read GitHub.

- Vault I needs secrets 1-3. The Godly Vault needs secrets 4-5.
- Easy: any order. Medium: in order, a mistake resets that vault's set. Hard: any order, then hit both seal
  buttons beside the door within 8s. Hard vault doors never open just by walking up.
- Progress and gates are shared by everyone on the same tier.

## /undo: how it works and its limits
- Before changing anything, every block state in the 31x13x141 box is written to `plugins/GodlyVault/snapshot.bin.gz`.
- Build and restore run at 4000 blocks per tick (under a second) with chunk tickets and no block physics.
- The build is refused if the box holds chests, signs or other data blocks, or mobs, item frames, armor stands
  and the like, because those can't be restored exactly.
- Crash during build or undo: the snapshot stays on disk, restart and run `/undo`.
- Restores only the box. Anything players carried out (loot) stays theirs. Entry fees are refunded only if the
  event never started. Never delete `snapshot.bin.gz` or `state.yml` by hand while a vault exists.
- The box is fixed to the layout. Don't move the origin in `state.yml`.

## Test checklist (use a second, non-op account)
- [ ] `/gv build`, then `/undo confirm`: the terrain looks exactly as before. Build again.
- [ ] Wrong balance: join is refused and nothing is taken. Right balance: exact price taken. `/gv leave` refunds.
- [ ] Outsider can't walk, pearl or /tp in. Participant can't /spawn, /tpa, /home or pearl out.
- [ ] Relog mid-event: you're back at your checkpoint. Restart mid-event: you're sent home on join.
- [ ] Jump in the pit on several levels: instant respawn on the current level, no damage.
- [ ] Hit each other (hand, bow, rod, mace): nothing happens.
- [ ] Break walls and floor: nothing. Break emerald/gold/diamond nodes: reward. Easy/Medium regrow, Hard doesn't.
      If nodes won't break near world spawn, check `spawn-protection` in server.properties.
- [ ] Gates open on approach. Vault doors stay shut without secrets.
- [ ] Medium wrong order resets. Hard: secrets alone don't open the door, both seals within 8s do.
- [ ] Finish each lane yourself. Check every jump and button is comfortable.
- [ ] With your GodlySMP items in inventory, try to skip parkour.
- [ ] `/gv end` puts everyone back where they started with their old gamemode.
