package com.cobblegames.minigame.impl;

import com.sic.music.MinigameSounds;
import com.cobblegames.announce.AnnouncementSystem;
import com.cobblegames.arena.Arena;
import com.cobblegames.config.CobbleGamesSettings;
import com.cobblegames.core.CobbleGames;
import com.cobblegames.minigame.AbstractMinigame;
import com.cobblegames.minigame.EndReason;
import com.cobblegames.minigame.ValidationResult;
import net.minecraft.entity.boss.BossBar;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;

import java.util.*;

/**
 * Coin Collector v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-CC-1: generateCoinPositions() ya no puede generar una posición que ya está
 *    en activeCoins (antes podía haber duplicados causando que un coin "desapareciera"
 *    al recoger el primer duplicado sin contar el segundo).
 *  - FIX-CC-2: checkPlayerCollection() usa un iterador correcto para evitar
 *    ConcurrentModificationException al eliminar coins durante la iteración.
 *  - FIX-CC-3: replenishCoins() ahora respeta la distancia mínima entre coins
 *    (MIN_COIN_SPACING) para evitar apilarlos todos en el mismo bloque.
 *  - FIX-CC-4: onGameEnd() limpia todas las partículas de coins activas (ItemEntities
 *    del marcador) antes de volver al lobby.
 *  - FIX-CC-5: El mapa de scores se inicializa para TODOS los jugadores en onGameStart,
 *    no solo los que recogen monedas (evita NPE en getOrDefault).
 *  - MEJORA-CC-6: ActionBar con scoreboard en tiempo real cada segundo.
 *  - MEJORA-CC-7: Efectos de partícula de recogida (TOTEM) para feedback visual.
 */
public class CoinCollectorGame extends AbstractMinigame {

    private static final int    GAME_DURATION_TICKS = 20 * 120; // 2 min
    private static final double COLLECT_RADIUS      = 1.5;
    private static final double MIN_COIN_SPACING    = 3.0;      // FIX-CC-3

    private final Map<UUID, Integer>  scores     = new LinkedHashMap<>();
    private final Map<BlockPos, Long> activeCoins = new LinkedHashMap<>(); // pos → spawned tick
    private final Random random = new Random();

    private int timeRemaining;
    private int replenishTimer;
    private CobbleGamesSettings settings;

    public CoinCollectorGame(Arena arena) {
        super(arena);
        setMusic(MinigameSounds.MUSIC_COIN_COLLECTOR, 20 * 120);
    }

    @Override public String getId()          { return "coin_collector"; }
    @Override public String getDisplayName() { return "Coin Collector"; }
    @Override public int getMinPlayers()     { return 2; }
    @Override public int getMaxPlayers()     { return 10; }

    @Override
    protected void validate(ValidationResult result) {
        super.validate(result);
        if (!arena.hasBounds() && arena.getCoinSpawnPoints().isEmpty())
            result.addError("Coin Collector requiere bounds o puntos de spawn de monedas.");
    }

    @Override
    protected void onGameStart(MinecraftServer server) {
        settings      = CobbleGames.getInstance().getConfigLoader().getSettings();
        timeRemaining = GAME_DURATION_TICKS;
        replenishTimer = 0;
        activeCoins.clear();

        // FIX-CC-5: inicializar scores para todos los jugadores
        players.forEach(uuid -> scores.put(uuid, 0));

        ServerWorld world = server.getWorld(arena.getWorldKey());
        spawnInitialCoins(world, settings.coinCount);

        AnnouncementSystem.announce(server, players,
            "§e¡Recoge §6monedas§e para ganar! §7Duración: §a2 min §7| Monedas activas: §6" + settings.coinCount);
    }

    @Override
    protected void onGameTick(MinecraftServer server) {
        timeRemaining--;
        replenishTimer--;

        ServerWorld world = server.getWorld(arena.getWorldKey());

        // FIX-CC-2: checkear colección con iterador seguro
        checkPlayerCollection(server, world);

        // Partículas en monedas activas cada 10 ticks
        if (gameTick % 10 == 0 && world != null) {
            for (BlockPos pos : activeCoins.keySet()) {
                world.spawnParticles(ParticleTypes.HAPPY_VILLAGER,
                    pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5,
                    2, 0.2, 0.1, 0.2, 0.02);
            }
        }

        // Reponer monedas recogidas
        if (replenishTimer <= 0 && activeCoins.size() < settings.coinCount) {
            replenishCoins(world, settings.coinCount - activeCoins.size());
            replenishTimer = settings.coinRespawnTicks;
        }

        // Action bar con ranking cada segundo
        if (gameTick % 20 == 0) sendScoreboardActionBar(server);

        if (timeRemaining <= 0) onEnd(server, EndReason.TIME_OVER);
    }

    @Override
    protected void onGameEnd(MinecraftServer server, EndReason reason) {
        // FIX-CC-4: limpiar coins activas al terminar
        activeCoins.clear();

        List<Map.Entry<UUID, Integer>> ranking = new ArrayList<>(scores.entrySet());
        ranking.sort((a, b) -> b.getValue() - a.getValue());

        StringBuilder sb = new StringBuilder("§6=== Coin Collector — Resultados ===\n");
        int pos = 1;
        for (Map.Entry<UUID, Integer> entry : ranking) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(entry.getKey());
            String name = p != null ? p.getName().getString() : "?";
            String medal = switch (pos) {
                case 1 -> "§6🥇"; case 2 -> "§7🥈"; case 3 -> "§c🥉";
                default -> "§7" + pos + ".";
            };
            sb.append(medal).append(" §f").append(name)
              .append(" §8— §6").append(entry.getValue()).append(" monedas\n");
            pos++;
        }
        AnnouncementSystem.announce(server, players, sb.toString());

        if (!ranking.isEmpty()) {
            ServerPlayerEntity winner = server.getPlayerManager().getPlayer(ranking.get(0).getKey());
            if (winner != null)
                AnnouncementSystem.announceTitle(server, players,
                    "§6¡" + winner.getName().getString() + " ganó!",
                    "§e" + ranking.get(0).getValue() + " monedas recogidas");
        }

        List<UUID> ordered = ranking.stream().map(Map.Entry::getKey).toList();
        rewardSystem.giveRewards(server, ordered, getDisplayName());
        rewardSystem.giveParticipationRewards(server, players, ordered, getDisplayName());
    }

    @Override
    protected String getBossBarTitle(MinecraftServer server) {
        int secs = timeRemaining / 20;
        Map.Entry<UUID, Integer> leader = scores.entrySet().stream()
            .max(Map.Entry.comparingByValue()).orElse(null);
            
        String leaderStr = "§7--";
        if (leader != null) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(leader.getKey());
            leaderStr = p != null ? p.getName().getString() + " §6" + leader.getValue() : "?";
        }
        
        return "§6Coin Collector §7| §eLíder: §f" + leaderStr
            + " §7| Monedas: §a" + activeCoins.size()
            + " §7| Tiempo: §e" + secs + "s";
    }

    @Override
    protected float getBossBarProgress(MinecraftServer server) {
        return (float) timeRemaining / GAME_DURATION_TICKS;
    }

    @Override
    protected String getBossBarColorKey(MinecraftServer server) {
        return timeRemaining < GAME_DURATION_TICKS / 4 ? "red" : "yellow";
    }

    // ─── Lógica de monedas ────────────────────────────────────────────────────

    /**
     * FIX-CC-2: iterador explícito para eliminar durante la iteración sin CME.
     * MEJORA-CC-7: partículas TOTEM al recoger.
     */
    private void checkPlayerCollection(MinecraftServer server, ServerWorld world) {
        List<ServerPlayerEntity> active = getActivePlayers(server);
        if (active.isEmpty() || activeCoins.isEmpty()) return;

        Iterator<BlockPos> coinIter = activeCoins.keySet().iterator();
        while (coinIter.hasNext()) {
            BlockPos coinPos = coinIter.next();
            double cx = coinPos.getX() + 0.5;
            double cy = coinPos.getY() + 0.5;
            double cz = coinPos.getZ() + 0.5;

            for (ServerPlayerEntity player : active) {
                double dx = player.getX() - cx;
                double dy = player.getY() - cy;
                double dz = player.getZ() - cz;
                if (Math.sqrt(dx*dx + dy*dy + dz*dz) <= COLLECT_RADIUS) {
                    coinIter.remove();
                    scores.merge(player.getUuid(), 1, Integer::sum);
                    int total = scores.get(player.getUuid());

                    AnnouncementSystem.announceSoundTo(player,
                        SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f);

                    // MEJORA-CC-7: partícula de recogida
                    if (world != null) {
                        world.spawnParticles(ParticleTypes.TOTEM_OF_UNDYING,
                            cx, cy + 0.5, cz, 6, 0.3, 0.3, 0.3, 0.08);
                    }

                    // Hito cada 5 monedas
                    if (total % 5 == 0) {
                        AnnouncementSystem.announce(server, players,
                            "§6★ §e" + player.getName().getString() +
                            " §7lleva §6" + total + " §7monedas!");
                    } else {
                        AnnouncementSystem.announceActionBarTo(player,
                            "§6+1 moneda §7(Total: §e" + total + "§7)");
                    }
                    break; // solo un jugador puede recoger cada moneda
                }
            }
        }
    }

    private void spawnInitialCoins(ServerWorld world, int count) {
        List<BlockPos> candidates = generateCandidates();
        if (candidates.isEmpty()) return;
        Collections.shuffle(candidates, random);

        for (BlockPos pos : candidates) {
            if (activeCoins.size() >= count) break;
            // FIX-CC-1: verificar que no exista ya en activeCoins
            if (isValidCoinPosition(pos)) {
                activeCoins.put(pos, (long) gameTick);
            }
        }
    }

    /**
     * FIX-CC-3: respeta MIN_COIN_SPACING entre monedas al reponer.
     */
    private void replenishCoins(ServerWorld world, int needed) {
        List<BlockPos> candidates = generateCandidates();
        if (candidates.isEmpty()) return;
        Collections.shuffle(candidates, random);

        int added = 0;
        for (BlockPos pos : candidates) {
            if (added >= needed) break;
            if (isValidCoinPosition(pos) && hasMinSpacing(pos)) {
                activeCoins.put(pos, (long) gameTick);
                added++;
            }
        }
    }

    private List<BlockPos> generateCandidates() {
        List<BlockPos> candidates = new ArrayList<>(arena.getCoinSpawnPoints());
        if (candidates.isEmpty() && arena.hasBounds()) {
            BlockPos min = arena.getBoundsMin();
            BlockPos max = arena.getBoundsMax();
            int attempts = 60;
            while (candidates.size() < 40 && attempts-- > 0) {
                int x = min.getX() + random.nextInt(Math.max(1, max.getX() - min.getX()));
                int z = min.getZ() + random.nextInt(Math.max(1, max.getZ() - min.getZ()));
                int y = (min.getY() + max.getY()) / 2;
                candidates.add(new BlockPos(x, y, z));
            }
        }
        return candidates;
    }

    /** FIX-CC-1: true si la posición no existe ya en activeCoins. */
    private boolean isValidCoinPosition(BlockPos pos) {
        return !activeCoins.containsKey(pos);
    }

    /** FIX-CC-3: true si la posición está lejos de todas las coins activas. */
    private boolean hasMinSpacing(BlockPos pos) {
        for (BlockPos existing : activeCoins.keySet()) {
            double dx = pos.getX() - existing.getX();
            double dz = pos.getZ() - existing.getZ();
            if (Math.sqrt(dx*dx + dz*dz) < MIN_COIN_SPACING) return false;
        }
        return true;
    }

    // ─── MEJORA-CC-6: Action bar con ranking ──────────────────────────────────

    private void sendScoreboardActionBar(MinecraftServer server) {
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
            bar.append(col).append(name).append(" §f").append(e.getValue()).append("§7  ");
            i++;
        }
        String barStr = bar.toString().stripTrailing();

        int secs = timeRemaining / 20;
        for (ServerPlayerEntity player : getActivePlayers(server)) {
            int mine = scores.getOrDefault(player.getUuid(), 0);
            AnnouncementSystem.announceActionBarTo(player,
                barStr + "  §8│  §7Tú: §e" + mine + " §7│ ⏱ §f" + secs + "s");
        }
    }
}
