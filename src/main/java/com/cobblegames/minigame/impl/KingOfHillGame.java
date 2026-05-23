package com.cobblegames.minigame.impl;

import com.sic.music.MinigameSounds;
import com.cobblegames.announce.AnnouncementSystem;
import com.cobblegames.arena.Arena;
import com.cobblegames.minigame.AbstractMinigame;
import com.cobblegames.minigame.EndReason;
import com.cobblegames.minigame.ValidationResult;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.UnbreakableComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.boss.BossBar;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameMode;

import java.util.*;
import java.util.stream.Collectors;

/**
 * King of the Hill v2.1 (Sin partículas y con Glowing Oculto)
 */
public class KingOfHillGame extends AbstractMinigame {

    private static final int GAME_DURATION_TICKS = 20 * 180; // 3 min
    private static final int POINTS_PER_SECOND   = 10;
    private static final int PARTICLE_INTERVAL   = 15;

    /** Nombre de team de scoreboard para jugadores en la colina. */
    private final String teamHillName;

    private final Map<UUID, Integer> scores = new LinkedHashMap<>();
    private int timeRemaining;

    public KingOfHillGame(Arena arena) {
        super(arena);
        setMusic(MinigameSounds.MUSIC_KING_OF_HILL, 20 * 180);
        String safeId = arena.getId().replaceAll("[^a-zA-Z0-9_]", "_")
            .substring(0, Math.min(arena.getId().length(), 10));
        this.teamHillName = "kh_hill_" + safeId;
    }

    @Override public String getId()          { return "king_of_hill"; }
    @Override public String getDisplayName() { return "King of the Hill"; }
    @Override public int getMinPlayers()     { return 2; }
    @Override public int getMaxPlayers()     { return 10; }

    @Override
    protected void validate(ValidationResult result) {
        super.validate(result);
        if (arena.getHillCenter() == null)
            result.addError("Falta 'hillCenter' (posición del centro de la colina).");
    }

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    @Override
    protected void onGameStart(MinecraftServer server) {
        timeRemaining = GAME_DURATION_TICKS;
        players.forEach(uuid -> scores.put(uuid, 0));

        // PVP-KH1: SURVIVAL para knockback + protecciones
        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p == null) continue;
            p.changeGameMode(GameMode.SURVIVAL);
            applyProtectionEffects(p);
            giveKit(server, p);
        }

        AnnouncementSystem.announce(server, players,
            "§e¡Acumula puntos en §6la colina§e! Duración: §a3 min §7| Radio: §a"
            + (int) arena.getHillRadius() + " bloques"
            + " §7| §c¡PvP de empuje activo! §7Usa la §6pala §7para empujar.");
    }

    @Override
    protected void onGameTick(MinecraftServer server) {
        timeRemaining--;
        ServerWorld world = server.getWorld(arena.getWorldKey());
        List<ServerPlayerEntity> active = getActivePlayers(server);

        // GLOW-KH2: actualizar Glowing. Partículas removidas de acuerdo a la solicitud.
        if (gameTick % PARTICLE_INTERVAL == 0) {
            updateHillGlowing(server, active);
        }

        // Renovar protecciones cada 5 segundos (100 ticks) para que no expiren
        if (gameTick % 100 == 0) {
            for (ServerPlayerEntity p : active) applyProtectionEffects(p);
        }

        List<ServerPlayerEntity> inHill = active.stream()
            .filter(p -> arena.isInHillZone(p.getBlockPos()))
            .collect(Collectors.toList());

        // Puntos: 1 jugador = 10 pts, 2 = 7 pts c/u, 3 = 5 pts, 4+ = 3 pts
        if (gameTick % 20 == 0 && !inHill.isEmpty()) {
            int ptsEach = switch (inHill.size()) {
                case 1  -> POINTS_PER_SECOND;
                case 2  -> 7;
                case 3  -> 5;
                default -> 3;
            };
            for (ServerPlayerEntity p : inHill) {
                scores.merge(p.getUuid(), ptsEach, Integer::sum);
            }
        }

        if (gameTick % 20 == 0 && getBossBar() != null) {
            getBossBar().setColor(inHill.isEmpty() ? BossBar.Color.WHITE : BossBar.Color.YELLOW);
        }

        if (gameTick % 40 == 0) sendLeaderboardActionBar(server, active);

        if (timeRemaining <= 0) onEnd(server, EndReason.TIME_OVER);
    }

    @Override
    protected void onGameEnd(MinecraftServer server, EndReason reason) {
        cleanupScoreboardTeam(server);

        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) {
                p.removeStatusEffect(StatusEffects.RESISTANCE);
                p.removeStatusEffect(StatusEffects.SATURATION);
                p.removeStatusEffect(StatusEffects.GLOWING);
                p.changeGameMode(GameMode.ADVENTURE);
            }
        }

        List<Map.Entry<UUID, Integer>> ranking = new ArrayList<>(scores.entrySet());
        ranking.sort((a, b) -> b.getValue() - a.getValue());

        StringBuilder sb = new StringBuilder("§6=== King of the Hill — Resultados ===\n");
        int pos = 1;
        for (Map.Entry<UUID, Integer> entry : ranking) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(entry.getKey());
            String name = p != null ? p.getName().getString() : "?";
            String medal = switch (pos) {
                case 1 -> "§6🥇"; case 2 -> "§7🥈"; case 3 -> "§c🥉";
                default -> "§7" + pos + ".";
            };
            sb.append(medal).append(" §f").append(name)
              .append("  §a").append(entry.getValue()).append(" pts\n");
            pos++;
        }
        AnnouncementSystem.announce(server, players, sb.toString());

        if (!ranking.isEmpty() && ranking.get(0).getValue() > 0) {
            ServerPlayerEntity winner = server.getPlayerManager().getPlayer(ranking.get(0).getKey());
            if (winner != null)
                AnnouncementSystem.announceTitle(server, players,
                    "§6¡" + winner.getName().getString() + " es el REY!",
                    "§e" + ranking.get(0).getValue() + " puntos");
        } else {
            AnnouncementSystem.announceTitle(server, players, "§7Empate a 0", "§7Nadie pisó la colina.");
        }

        List<UUID> orderedUuids = ranking.stream().map(Map.Entry::getKey).collect(Collectors.toList());
        boolean anyoneScored = ranking.stream().anyMatch(e -> e.getValue() > 0);
        if (anyoneScored) {
            rewardSystem.giveRewards(server, orderedUuids, getDisplayName());
        }
        rewardSystem.giveParticipationRewards(server, players,
            anyoneScored ? orderedUuids : List.of(), getDisplayName());
    }

    // ─── BossBar ─────────────────────────────────────────────────────────────

    @Override
    protected String getBossBarTitle(MinecraftServer server) {
        int secs = timeRemaining / 20;
        Optional<Map.Entry<UUID, Integer>> leader = scores.entrySet().stream()
            .max(Map.Entry.comparingByValue());
        String leaderStr = leader.map(e -> {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(e.getKey());
            return p != null ? p.getName().getString() + " §a" + e.getValue() + "pts" : "?";
        }).orElse("§7--");
        return "§6King of the Hill §7| §eLíder: §f" + leaderStr + " §7| §fTiempo: §e" + secs + "s";
    }

    @Override
    protected float getBossBarProgress(MinecraftServer server) {
        return (float) timeRemaining / GAME_DURATION_TICKS;
    }

    // ─── PvP-KH1: kit y protecciones ─────────────────────────────────────────

    private void giveKit(MinecraftServer server, ServerPlayerEntity player) {
        player.getInventory().clear();

        ItemStack shovel = new ItemStack(Items.IRON_SHOVEL);
        shovel.set(DataComponentTypes.UNBREAKABLE, new UnbreakableComponent(false));

        var registryManager = server.getRegistryManager();
        var enchantmentRegistry = registryManager.get(RegistryKeys.ENCHANTMENT);
        var knockbackEntry = enchantmentRegistry.getEntry(Enchantments.KNOCKBACK);
        knockbackEntry.ifPresent(enc ->
            shovel.addEnchantment(enc, 2)
        );

        player.getInventory().insertStack(shovel);
        player.currentScreenHandler.sendContentUpdates();
    }

    private void applyProtectionEffects(ServerPlayerEntity player) {
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.RESISTANCE, 140, 4, false, false, false));  
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.SATURATION, 140, 9, false, false, false));
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.REGENERATION, 140, 0, false, false, false));
    }

    // ─── GLOW-KH2: Glowing en jugadores dentro de la colina ──────────────────

    private void updateHillGlowing(MinecraftServer server, List<ServerPlayerEntity> active) {
        var scoreboard = server.getScoreboard();

        var teamHill = scoreboard.getTeam(teamHillName);
        if (teamHill == null) {
            teamHill = scoreboard.addTeam(teamHillName);
            teamHill.setColor(net.minecraft.util.Formatting.GOLD);
        }

        for (ServerPlayerEntity player : active) {
            boolean inHill = arena.isInHillZone(player.getBlockPos());
            String name    = player.getName().getString();

            if (inHill) {
                scoreboard.addScoreHolderToTeam(name, teamHill);
                // Glowing invisible sin partículas, solo da el contorno (ambient=false, showParticles=false, showIcon=false)
                player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.GLOWING, 25, 0, false, false, false));
            } else {
                if (teamHill.getPlayerList().contains(name)) {
                    scoreboard.removeScoreHolderFromTeam(name, teamHill);
                }
                player.removeStatusEffect(StatusEffects.GLOWING);
            }
        }
    }

    private void cleanupScoreboardTeam(MinecraftServer server) {
        var scoreboard = server.getScoreboard();
        var team = scoreboard.getTeam(teamHillName);
        if (team != null) scoreboard.removeTeam(team);
    }

    // ─── MEJORA-KH5: Leaderboard en action bar ───────────────────────────────

    private void sendLeaderboardActionBar(MinecraftServer server, List<ServerPlayerEntity> active) {
        List<Map.Entry<UUID, Integer>> top = scores.entrySet().stream()
            .sorted(Map.Entry.<UUID, Integer>comparingByValue().reversed())
            .limit(3)
            .toList();

        StringBuilder bar = new StringBuilder("§6Top: ");
        int i = 1;
        for (Map.Entry<UUID, Integer> e : top) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(e.getKey());
            String name = p != null ? p.getName().getString() : "?";
            String col  = switch (i) { case 1 -> "§6"; case 2 -> "§7"; default -> "§c"; };
            bar.append(col).append(name).append(" §a").append(e.getValue()).append("§7  ");
            i++;
        }
        String barStr = bar.toString().stripTrailing();

        for (ServerPlayerEntity player : active) {
            boolean inHill = arena.isInHillZone(player.getBlockPos());
            String myScore = "§7(Tú: §e" + scores.getOrDefault(player.getUuid(), 0) + "pts§7)";
            String zoneStr = inHill ? "  §a[EN LA COLINA +pts]" : "  §c[Fuera]";
            AnnouncementSystem.announceActionBarTo(player,
                barStr + "  " + myScore + zoneStr);
        }
    }
}
