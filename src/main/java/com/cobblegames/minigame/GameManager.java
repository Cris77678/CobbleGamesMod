package com.cobblegames.minigame;

import com.cobblegames.arena.Arena;
import com.cobblegames.arena.ArenaManager;
import com.cobblegames.core.CobbleGames;
import com.cobblegames.minigame.impl.*;
import com.cobblegames.minigame.impl.race.RaceGame;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Gestiona el ciclo de vida de todas las partidas activas.
 *
 * CORRECCIONES v2.2:
 *  - FIX-GM-1: joinGame() crea la partida si no existe en lugar de fallar silenciosamente.
 *  - FIX-GM-2: tick() usa Iterator para evitar ConcurrentModificationException al
 *    eliminar partidas terminadas durante la iteración.
 *  - FIX-GM-3: shutdownAll() usa CobbleGames.getServer() con null-check en lugar de
 *    recibir el server como parámetro (coherencia con el resto del mod).
 *  - FIX-GM-4: forceStart() retorna un mensaje de error descriptivo en lugar de boolean.
 *  - FIX-GM-5: leaveGame() notifica al jugador aunque el juego ya no exista.
 */
public class GameManager {

    private final ArenaManager arenaManager;
    private final Map<String, Minigame> activeGames   = new ConcurrentHashMap<>();
    private final Map<UUID, String>     playerGameMap = new ConcurrentHashMap<>();
    private final Map<String, Function<Arena, Minigame>> gameRegistry = new LinkedHashMap<>();

    public GameManager(ArenaManager arenaManager) {
        this.arenaManager = arenaManager;
        registerDefaultGames();
    }

    private void registerDefaultGames() {
        gameRegistry.put("race_ground",    arena -> new RaceGame(arena, RaceGame.RaceType.GROUND));
        gameRegistry.put("race_flying",    arena -> new RaceGame(arena, RaceGame.RaceType.FLYING));
        gameRegistry.put("hot_potato",     HotPotatoGame::new);
        gameRegistry.put("king_of_hill",   KingOfHillGame::new);
        gameRegistry.put("coin_collector", CoinCollectorGame::new);
        gameRegistry.put("freeze_tag",     FreezeTagGame::new);
        gameRegistry.put("red_light",      RedLightGame::new);
        gameRegistry.put("bomb_tag",       BombTagGame::new);
        gameRegistry.put("survival_arena", SurvivalArenaGame::new);
        gameRegistry.put("color_floor",    ColorFloorGame::new);
    }

    /** Registra un minijuego externo (API pública). */
    public void registerGame(String id, Function<Arena, Minigame> factory) {
        gameRegistry.put(id, factory);
        CobbleGames.LOGGER.info("[CobbleGames] Minijuego externo registrado: {}", id);
    }

    /**
     * Crea una instancia de juego. Retorna null si la arena o tipo no existen,
     * o si ya hay una instancia activa para ese par arena:gameId.
     */
    public Minigame createGame(String gameId, String arenaId) {
        Arena arena = arenaManager.getArena(arenaId);
        if (arena == null) return null;
        Function<Arena, Minigame> factory = gameRegistry.get(gameId);
        if (factory == null) return null;
        String instanceId = arenaId + ":" + gameId;
        if (activeGames.containsKey(instanceId)) return activeGames.get(instanceId);
        Minigame game = factory.apply(arena);
        activeGames.put(instanceId, game);
        return game;
    }

    /**
     * FIX-GM-1: une al jugador creando la partida si no existía.
     * Retorna un mensaje de resultado para el jugador.
     */
    public String joinGame(ServerPlayerEntity player, String arenaId, String gameType) {
        if (playerGameMap.containsKey(player.getUuid()))
            return "§cYa estás en una partida. Sal primero con §e/cg leave§c.";

        if (!arenaManager.exists(arenaId))
            return "§cArena '§e" + arenaId + "§c' no existe. Usa §e/cg arena list§c.";

        if (!gameRegistry.containsKey(gameType))
            return "§cTipo '§e" + gameType + "§c' inválido. Usa §e/cg games§c.";

        String instanceId = arenaId + ":" + gameType;
        Minigame game = activeGames.computeIfAbsent(instanceId,
            id -> gameRegistry.get(gameType).apply(arenaManager.getArena(arenaId)));

        if (game == null)
            return "§cNo se pudo crear la partida. Revisa la configuración de la arena.";

        if (game.onPlayerJoin(player)) {
            playerGameMap.put(player.getUuid(), instanceId);
            return "§aUnido a §e" + game.getDisplayName() + " §7[" + arenaId + "]";
        }
        return "§cNo se pudo unir a la partida (llena o en curso).";
    }

    /** Saca al jugador de su partida actual. */
    public String leaveGame(ServerPlayerEntity player) {
        String instanceId = playerGameMap.remove(player.getUuid());
        if (instanceId == null) return "§cNo estás en ninguna partida.";
        Minigame game = activeGames.get(instanceId);
        if (game != null) game.onPlayerLeave(player);
        return "§7Saliste de §e" + (game != null ? game.getDisplayName() : "la partida") + "§7.";
    }

    /** Fuerza el inicio de una partida en WAITING. Retorna mensaje de resultado. */
    public String forceStart(String instanceId, MinecraftServer server) {
        Minigame game = activeGames.get(instanceId);
        if (game == null) return "§cPartida '§e" + instanceId + "§c' no encontrada.";
        if (game.getState() != GameState.WAITING)
            return "§cLa partida no está en WAITING (estado actual: " + game.getState() + ").";
        if (game.getPlayers().isEmpty())
            return "§cNo hay jugadores en la partida.";
        game.onStart(server);
        return "§aPartida forzada: §e" + instanceId;
    }

    /** Llamado en cada tick del servidor. */
    public void tick(MinecraftServer server) {
        Iterator<Map.Entry<String, Minigame>> it = activeGames.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Minigame> entry = it.next();
            Minigame game = entry.getValue();
            try {
                game.onTick(server);
            } catch (Exception e) {
                CobbleGames.LOGGER.error("[CobbleGames] Error en tick de '{}': {}",
                    entry.getKey(), e.getMessage(), e);
            }

            boolean ended = (game instanceof AbstractMinigame am)
                ? am.isFullyEnded()
                : game.getState() == GameState.ENDING;

            if (ended) {
                String instanceId = entry.getKey();
                playerGameMap.entrySet().removeIf(e -> instanceId.equals(e.getValue()));
                it.remove();
                CobbleGames.LOGGER.info("[CobbleGames] Partida finalizada: {}", instanceId);
            }
        }
    }

    /** Retorna el juego activo del jugador, o null si no está en ninguno. */
    public Minigame getPlayerGame(ServerPlayerEntity player) {
        String id = playerGameMap.get(player.getUuid());
        return id != null ? activeGames.get(id) : null;
    }

    /** Llamado en desconexión: limpia la entrada del mapa sin notificar al juego. */
    public void onPlayerDisconnect(UUID uuid) {
        playerGameMap.remove(uuid);
    }

    public Minigame getGame(String instanceId) { return activeGames.get(instanceId); }
    public Map<String, Minigame> getActiveGames() { return Collections.unmodifiableMap(activeGames); }
    public Set<String> getRegisteredGameIds() { return Collections.unmodifiableSet(gameRegistry.keySet()); }

    /** FIX-GM-3: termina todas las partidas activas de forma segura. */
    public void shutdownAll() {
        MinecraftServer server = CobbleGames.getServer();
        if (server == null) return;
        // 1) Terminar todas
        activeGames.values().forEach(g -> {
            if (g instanceof AbstractMinigame am && am.isFullyEnded()) return;
            try { g.onEnd(server, EndReason.ADMIN_STOP); } catch (Exception ignored) {}
        });
        // 2) Devolver jugadores al lobby
        activeGames.values().forEach(g -> {
            if (g instanceof AbstractMinigame am) {
                try { am.returnPlayersToLobby(server); } catch (Exception ignored) {}
            }
        });
        activeGames.clear();
        playerGameMap.clear();
    }
}
