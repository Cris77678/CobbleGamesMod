package com.cobblegames.minigame.impl;

import com.sic.music.MinigameSounds;
import com.cobblegames.announce.AnnouncementSystem;
import com.cobblegames.arena.Arena;
import com.cobblegames.minigame.AbstractMinigame;
import com.cobblegames.minigame.EndReason;
import com.cobblegames.minigame.ValidationResult;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.UnbreakableComponent;
import net.minecraft.entity.boss.BossBar;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameMode;

import java.util.*;

/**
 * Survival Arena v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-SA-1: Los teams de scoreboard "sa_zone_out" y "sa_zone_in" ahora se limpian
 *    completamente en onGameEnd() (antes quedaban en el scoreboard entre partidas,
 *    causando acumulación de players en teams huérfanos y bugs visuales).
 *  - FIX-SA-2: applyZoneEffects() ahora verifica que el jugador esté conectado
 *    (getPlayerManager().getPlayer()) antes de añadirlo a un team (antes daba NPE
 *    si el jugador se desconectaba durante la partida).
 *  - FIX-SA-3: shrinkZone() limpia el inventario de spectators antes de dar el kit
 *    (solo da kit a jugadores ACTIVOS, no eliminados).
 *  - MEJORA-SA-4: Eliminadas partículas FLAME.
 *  - MEJORA-SA-5: giveKit() ahora incluye 2 manzanas doradas adicionales desde
 *    la fase 2 para hacer el combate final más dinámico.
 */
public class SurvivalArenaGame extends AbstractMinigame {

    private static final int GAME_DURATION_TICKS  = 20 * 300; // 5 min
    private static final int ZONE_SHRINK_INTERVAL = 20 * 30;  // 30s entre fases
    private static final int ZONE_PHASES          = 5;
    private static final double WITHER_RADIUS_MARGIN = 2.0;

    /** Nombre de los teams de scoreboard — únicos por instancia para evitar colisiones. */
    private final String teamOutName;
    private final String teamInName;

    private int    timeRemaining;
    private int    nextShrinkTick;
    private int    currentPhase  = 0;
    private double currentRadius = 0;
    private double centerX, centerZ;

    private final Set<UUID> poisonedByZone = new HashSet<>();
    private final Random random = new Random();

    public SurvivalArenaGame(Arena arena) {
        super(arena);
        setMusic(MinigameSounds.MUSIC_FREEZE_TAG, 20 * 120);
        // Usar el id de arena para hacer los team names únicos por instancia
        String safeId = arena.getId().replaceAll("[^a-zA-Z0-9_]", "_").substring(0,
            Math.min(arena.getId().length(), 10));
        this.teamOutName = "sa_out_" + safeId;
        this.teamInName  = "sa_in_"  + safeId;
    }

    @Override public String getId()          { return "survival_arena"; }
    @Override public String getDisplayName() { return "Survival Arena"; }
    @Override public int getMinPlayers()     { return 2; }
    @Override public int getMaxPlayers()     { return 12; }

    // ─── Desactivar Vuelo ────────────────────────────────────────────────────
    public void disableFlight(ServerPlayerEntity player) {
        if (player.getAbilities().allowFlying || player.getAbilities().flying) {
            player.getAbilities().allowFlying = false;
            player.getAbilities().flying = false;
            player.sendAbilitiesUpdate(); 
        }
    }

    @Override
    public void onPlayerLeave(ServerPlayerEntity player) {
        UUID uuid = player.getUuid();
        poisonedByZone.remove(uuid);
        player.removeStatusEffect(StatusEffects.WITHER);
        player.removeStatusEffect(StatusEffects.GLOWING);
        super.onPlayerLeave(player);
    }

    @Override
    public void onPlayerDeath(ServerPlayerEntity player) {
        if (!players.contains(player.getUuid())) return;
        if (eliminatedPlayers.contains(player.getUuid())) return;
        poisonedByZone.remove(player.getUuid());
        eliminatePlayer(com.cobblegames.core.CobbleGames.getServer(), player,
            "§c¡Fuiste eliminado en Survival Arena!");
    }

    @Override
    protected void validate(ValidationResult result) {
        super.validate(result);
        if (arena.getBoundsMin() == null || arena.getBoundsMax() == null)
            result.addError("Survival Arena requiere 'boundsMin' y 'boundsMax'.");
    }

    @Override
    protected void onGameStart(MinecraftServer server) {
        timeRemaining  = GAME_DURATION_TICKS;
        nextShrinkTick = ZONE_SHRINK_INTERVAL;
        currentPhase   = 0;

        BlockPos min = arena.getBoundsMin();
        BlockPos max = arena.getBoundsMax();
        centerX = (min.getX() + max.getX()) / 2.0;
        centerZ = (min.getZ() + max.getZ()) / 2.0;
        double halfW = Math.abs(max.getX() - min.getX()) / 2.0;
        double halfD = Math.abs(max.getZ() - min.getZ()) / 2.0;
        currentRadius = Math.min(halfW, halfD);

        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p == null) continue;
            p.changeGameMode(GameMode.SURVIVAL);
            disableFlight(p); // DESACTIVA EL VUELO
            giveKit(p, 0);
        }

        AnnouncementSystem.announce(server, players,
            "§c⚔ ¡Último en pie gana! §7La zona se reduce cada §e30s§7."
            + " §7| §6¡La armadura mejora con cada ronda!");
    }

    @Override
    protected void onGameTick(MinecraftServer server) {
        timeRemaining--;
        nextShrinkTick--;

        if (nextShrinkTick <= 0 && currentPhase < ZONE_PHASES) shrinkZone(server);

        // ZONA DESACTIVADA: applyZoneEffects deshabilitado.
        // if (gameTick % 10 == 0) applyZoneEffects(server);

        if (timeRemaining <= 0) onEnd(server, EndReason.TIME_OVER);
    }

    @Override
    protected void onGameEnd(MinecraftServer server, EndReason reason) {
        poisonedByZone.clear();

        // FIX-SA-1: limpiar teams de scoreboard al terminar
        cleanupScoreboardTeams(server);

        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) {
                p.removeStatusEffect(StatusEffects.WITHER);
                p.removeStatusEffect(StatusEffects.GLOWING);
            }
        }

        List<ServerPlayerEntity> survivors = getActivePlayers(server);
        if (!survivors.isEmpty()) {
            ServerPlayerEntity winner = survivors.get(0);
            AnnouncementSystem.announceTitle(server, players,
                "§6¡" + winner.getName().getString() + " es el último en pie!",
                "§7Victoria en Survival Arena");
            rewardSystem.giveRewards(server, List.of(winner.getUuid()), getDisplayName());
        } else {
            AnnouncementSystem.announce(server, players, "§7Nadie sobrevivió.");
        }
        List<UUID> rewarded = survivors.isEmpty() ? List.of() : List.of(survivors.get(0).getUuid());
        rewardSystem.giveParticipationRewards(server, players, rewarded, getDisplayName());
    }

    @Override
    protected String getBossBarTitle(MinecraftServer server) {
        int alive    = getActivePlayers(server).size();
        int shrinkIn = nextShrinkTick / 20;
        return "§c⚔ Survival §7| §fVivos: §e" + alive
            + " §7| Zona: §c" + shrinkIn + "s §7| R: §f" + (int) currentRadius
            + " §7| §6Ronda: §e" + currentPhase;
    }

    @Override
    protected float getBossBarProgress(MinecraftServer server) {
        return (float) timeRemaining / GAME_DURATION_TICKS;
    }

    // ─── Kit ─────────────────────────────────────────────────────────────────

    private void giveKit(ServerPlayerEntity player, int phase) {
        player.getInventory().clear();

        if (phase >= 2) {
            player.getInventory().insertStack(makeUnbreakable(new ItemStack(Items.IRON_SWORD)));
        } else {
            player.getInventory().insertStack(makeUnbreakable(new ItemStack(Items.STONE_SWORD)));
        }
        player.getInventory().insertStack(new ItemStack(Items.BOW));
        player.getInventory().insertStack(new ItemStack(Items.ARROW, 8));
        
        int appleCount = phase >= 2 ? 3 : 1;
        player.getInventory().insertStack(new ItemStack(Items.GOLDEN_APPLE, appleCount));
        player.getInventory().insertStack(new ItemStack(Items.COOKED_BEEF, 4));

        ItemStack helmet, chestplate, leggings, boots;

        switch (phase) {
            case 0 -> {
                helmet     = makeUnbreakable(new ItemStack(Items.LEATHER_HELMET));
                chestplate = makeUnbreakable(new ItemStack(Items.LEATHER_CHESTPLATE));
                leggings   = makeUnbreakable(new ItemStack(Items.LEATHER_LEGGINGS));
                boots      = makeUnbreakable(new ItemStack(Items.LEATHER_BOOTS));
            }
            case 1 -> {
                helmet     = makeUnbreakable(new ItemStack(Items.IRON_HELMET));
                chestplate = makeUnbreakable(new ItemStack(Items.LEATHER_CHESTPLATE));
                leggings   = makeUnbreakable(new ItemStack(Items.LEATHER_LEGGINGS));
                boots      = makeUnbreakable(new ItemStack(Items.LEATHER_BOOTS));
            }
            case 2 -> {
                helmet     = makeUnbreakable(new ItemStack(Items.IRON_HELMET));
                chestplate = makeUnbreakable(new ItemStack(Items.IRON_CHESTPLATE));
                leggings   = makeUnbreakable(new ItemStack(Items.LEATHER_LEGGINGS));
                boots      = makeUnbreakable(new ItemStack(Items.LEATHER_BOOTS));
            }
            case 3 -> {
                helmet     = makeUnbreakable(new ItemStack(Items.IRON_HELMET));
                chestplate = makeUnbreakable(new ItemStack(Items.IRON_CHESTPLATE));
                leggings   = makeUnbreakable(new ItemStack(Items.IRON_LEGGINGS));
                boots      = makeUnbreakable(new ItemStack(Items.IRON_BOOTS));
            }
            default -> {
                helmet     = makeUnbreakable(new ItemStack(Items.DIAMOND_HELMET));
                chestplate = makeUnbreakable(new ItemStack(Items.IRON_CHESTPLATE));
                leggings   = makeUnbreakable(new ItemStack(Items.IRON_LEGGINGS));
                boots      = makeUnbreakable(new ItemStack(Items.IRON_BOOTS));
            }
        }

        player.getInventory().armor.set(3, helmet);
        player.getInventory().armor.set(2, chestplate);
        player.getInventory().armor.set(1, leggings);
        player.getInventory().armor.set(0, boots);
        player.currentScreenHandler.sendContentUpdates();
    }

    private ItemStack makeUnbreakable(ItemStack stack) {
        stack.set(DataComponentTypes.UNBREAKABLE, new UnbreakableComponent(false));
        return stack;
    }

    private void shrinkZone(MinecraftServer server) {
        currentPhase++;
        nextShrinkTick = ZONE_SHRINK_INTERVAL;
        currentRadius  = Math.max(5.0, currentRadius * 0.75);

        AnnouncementSystem.announceTitle(server, players,
            "§c⚠ ¡La zona se reduce!",
            "§7Nuevo radio: §c" + (int) currentRadius + " bloques §7| §6Ronda " + currentPhase);
        AnnouncementSystem.announceSound(server, players,
            SoundEvents.ENTITY_WITHER_AMBIENT, 0.5f, 0.6f);

        for (ServerPlayerEntity p : getActivePlayers(server)) {
            giveKit(p, currentPhase);
            AnnouncementSystem.announceTo(p,
                "§6⬆ ¡Armadura mejorada a Ronda " + currentPhase + "!");
        }

        if (getBossBar() != null)
            getBossBar().setColor(currentPhase >= 3 ? BossBar.Color.RED : BossBar.Color.YELLOW);
    }

    private void applyZoneEffects(MinecraftServer server) {
        var scoreboard = server.getScoreboard();

        var teamOut = scoreboard.getTeam(teamOutName);
        if (teamOut == null) {
            teamOut = scoreboard.addTeam(teamOutName);
            teamOut.setColor(net.minecraft.util.Formatting.RED);
        }
        var teamIn = scoreboard.getTeam(teamInName);
        if (teamIn == null) {
            teamIn = scoreboard.addTeam(teamInName);
            teamIn.setColor(net.minecraft.util.Formatting.WHITE);
        }

        for (ServerPlayerEntity player : getActivePlayers(server)) {
            if (server.getPlayerManager().getPlayer(player.getUuid()) == null) continue;

            double dx = player.getX() - centerX;
            double dz = player.getZ() - centerZ;
            boolean outside = Math.sqrt(dx * dx + dz * dz) > (currentRadius + WITHER_RADIUS_MARGIN);
            UUID uuid = player.getUuid();
            String playerName = player.getName().getString();

            if (outside && !poisonedByZone.contains(uuid)) {
                poisonedByZone.add(uuid);
                scoreboard.addScoreHolderToTeam(playerName, teamOut);
                player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.WITHER, 80, 1, false, true, true));
                
                // GLOWING OCULTO (ambient=false, showParticles=false, showIcon=false)
                player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.GLOWING, 80, 0, false, false, false));
                    
                AnnouncementSystem.announceTo(player,
                    "§c⚠ Fuera de la zona — ¡vuelve o el Wither te eliminará!");

            } else if (!outside && poisonedByZone.contains(uuid)) {
                poisonedByZone.remove(uuid);
                scoreboard.removeScoreHolderFromTeam(playerName, teamOut);
                scoreboard.addScoreHolderToTeam(playerName, teamIn);
                player.removeStatusEffect(StatusEffects.WITHER);
                player.removeStatusEffect(StatusEffects.GLOWING);
                AnnouncementSystem.announceTo(player, "§a✓ De vuelta en la zona segura.");

            } else if (outside) {
                player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.WITHER, 80, 1, false, true, false));
                
                // GLOWING OCULTO (ambient=false, showParticles=false, showIcon=false)
                player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.GLOWING, 80, 0, false, false, false));
            }
        }
    }

    private void cleanupScoreboardTeams(MinecraftServer server) {
        var scoreboard = server.getScoreboard();
        var teamOut = scoreboard.getTeam(teamOutName);
        if (teamOut != null) scoreboard.removeTeam(teamOut);
        var teamIn = scoreboard.getTeam(teamInName);
        if (teamIn != null) scoreboard.removeTeam(teamIn);
    }
}
