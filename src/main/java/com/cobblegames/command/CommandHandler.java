package com.cobblegames.command;

import com.cobblegames.arena.Arena;
import com.cobblegames.arena.ArenaManager;
import com.cobblegames.core.CobbleGames;
import com.cobblegames.minigame.EndReason;
import com.cobblegames.minigame.GameManager;
import com.cobblegames.minigame.Minigame;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.UUID;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

/**
 * Registro centralizado de comandos — v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-CMD-1: cmdJoin() usa el nuevo GameManager.joinGame(player, arena, gameType)
 *    en lugar del par createGame+joinGame anterior.
 *  - FIX-CMD-2: cmdStart() usa GameManager.forceStart() que retorna un String descriptivo.
 *  - FIX-CMD-3: pendingBoundsPos1 usa TTL con limpieza en cada llamada.
 *  - FIX-CMD-4: Añadido /cg arena delete <id> para eliminar arenas.
 *  - FIX-CMD-5: Todos los comandos que modifican la arena guardan con save() (ya estaba).
 *  - FIX-CMD-6: cmdArenaInfo muestra colorFloorY y tileSize si están definidos.
 */
public class CommandHandler {

    // Mapa de pos1 pendiente para setbounds — con timestamp para TTL de 5 min
    private static final java.util.Map<UUID, long[]> pendingBoundsPos1 = new java.util.HashMap<>();
    private static final long BOUNDS_TTL_MS = 5 * 60 * 1000L;

    private static void storePendingPos1(UUID uuid, BlockPos pos) {
        long now = System.currentTimeMillis();
        pendingBoundsPos1.entrySet().removeIf(e -> now - e.getValue()[3] > BOUNDS_TTL_MS);
        pendingBoundsPos1.put(uuid, new long[]{ pos.getX(), pos.getY(), pos.getZ(), now });
    }

    private static BlockPos consumePendingPos1(UUID uuid) {
        long[] data = pendingBoundsPos1.remove(uuid);
        if (data == null) return null;
        if (System.currentTimeMillis() - data[3] > BOUNDS_TTL_MS) return null;
        return new BlockPos((int) data[0], (int) data[1], (int) data[2]);
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(
                literal("cg")
                    // ── Jugador ────────────────────────────────────────────────
                    .then(literal("join")
                        .then(argument("arenaId", StringArgumentType.word())
                        .then(argument("gameType", StringArgumentType.word())
                        .executes(ctx -> cmdJoin(ctx.getSource(),
                            StringArgumentType.getString(ctx, "arenaId"),
                            StringArgumentType.getString(ctx, "gameType"))))))

                    .then(literal("leave")
                        .executes(ctx -> cmdLeave(ctx.getSource())))

                    .then(literal("list")
                        .executes(ctx -> cmdList(ctx.getSource())))

                    .then(literal("games")
                        .executes(ctx -> cmdGames(ctx.getSource())))

                    // ── Admin ──────────────────────────────────────────────────
                    .then(literal("start")
                        .requires(s -> s.hasPermissionLevel(2))
                        .then(argument("instanceId", StringArgumentType.greedyString())
                        .executes(ctx -> cmdStart(ctx.getSource(),
                            StringArgumentType.getString(ctx, "instanceId")))))

                    .then(literal("stop")
                        .requires(s -> s.hasPermissionLevel(2))
                        .then(argument("instanceId", StringArgumentType.greedyString())
                        .executes(ctx -> cmdStop(ctx.getSource(),
                            StringArgumentType.getString(ctx, "instanceId")))))

                    // ── Arena ──────────────────────────────────────────────────
                    .then(literal("arena")

                        .then(literal("create")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("id", StringArgumentType.word())
                            .executes(ctx -> cmdArenaCreate(ctx.getSource(),
                                StringArgumentType.getString(ctx, "id")))))

                        .then(literal("delete")
                            .requires(s -> s.hasPermissionLevel(4))
                            .then(argument("id", StringArgumentType.word())
                            .executes(ctx -> cmdArenaDelete(ctx.getSource(),
                                StringArgumentType.getString(ctx, "id")))))

                        .then(literal("list")
                            .executes(ctx -> cmdArenaList(ctx.getSource())))

                        .then(literal("info")
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdArenaInfo(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("setlobby")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdSetLobby(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("setworld")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .then(argument("worldId", StringArgumentType.word())
                            .executes(ctx -> cmdSetWorld(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId"),
                                StringArgumentType.getString(ctx, "worldId"))))))

                        // ── Spawns ─────────────────────────────────────────────
                        .then(literal("addspawn")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdAddSpawn(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("clearspawns")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdClearSpawns(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        // ── Bounds ─────────────────────────────────────────────
                        .then(literal("setbounds")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .then(literal("pos1")
                            .executes(ctx -> cmdBoundsPos1(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId"))))
                            .then(literal("pos2")
                            .executes(ctx -> cmdBoundsPos2(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId"))))))

                        .then(literal("clearbounds")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdClearBounds(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("showbounds")
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdShowBounds(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        // ── Monedas ────────────────────────────────────────────
                        .then(literal("addcoin")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdAddCoin(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("clearcoin")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdClearCoin(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        // ── Checkpoints ────────────────────────────────────────
                        .then(literal("addcheckpoint")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdAddCheckpoint(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("removecheckpoint")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .then(argument("number", IntegerArgumentType.integer(1))
                            .executes(ctx -> cmdRemoveCheckpoint(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId"),
                                IntegerArgumentType.getInteger(ctx, "number"))))))

                        .then(literal("clearcheckpoints")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdClearCheckpoints(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("listcheckpoints")
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdListCheckpoints(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        // ── Boost pads ─────────────────────────────────────────
                        .then(literal("addboost")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdAddBoost(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("removeboost")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .then(argument("number", IntegerArgumentType.integer(1))
                            .executes(ctx -> cmdRemoveBoost(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId"),
                                IntegerArgumentType.getInteger(ctx, "number"))))))

                        .then(literal("clearboosts")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdClearBoosts(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("listboosts")
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdListBoosts(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        // ── King of the Hill ───────────────────────────────────
                        .then(literal("sethill")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdSetHill(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("sethillradius")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .then(argument("radius", DoubleArgumentType.doubleArg(1.0, 50.0))
                            .executes(ctx -> cmdSetHillRadius(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId"),
                                DoubleArgumentType.getDouble(ctx, "radius"))))))

                        // ── Meta ───────────────────────────────────────────────
                        .then(literal("setfinish")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdSetFinish(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        // ── Color Floor ────────────────────────────────────────
                        .then(literal("setfloor")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .executes(ctx -> cmdSetFloor(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId")))))

                        .then(literal("settilesize")
                            .requires(s -> s.hasPermissionLevel(2))
                            .then(argument("arenaId", StringArgumentType.word())
                            .then(argument("size", IntegerArgumentType.integer(2, 16))
                            .executes(ctx -> cmdSetTileSize(ctx.getSource(),
                                StringArgumentType.getString(ctx, "arenaId"),
                                IntegerArgumentType.getInteger(ctx, "size"))))))
                    )
            )
        );
    }

    // ═══ Comandos de jugador ══════════════════════════════════════════════════

    private static int cmdJoin(ServerCommandSource src, String arenaId, String gameType) {
        ServerPlayerEntity player = src.getPlayer();
        if (player == null) { src.sendMessage(Text.literal("§cSolo jugadores.")); return 0; }
        // FIX-CMD-1: una sola llamada que crea+une
        String result = CobbleGames.getInstance().getGameManager().joinGame(player, arenaId, gameType);
        player.sendMessage(Text.literal(result), false);
        return result.startsWith("§a") ? 1 : 0;
    }

    private static int cmdLeave(ServerCommandSource src) {
        ServerPlayerEntity player = src.getPlayer();
        if (player == null) { src.sendMessage(Text.literal("§cSolo jugadores.")); return 0; }
        src.sendMessage(Text.literal(
            CobbleGames.getInstance().getGameManager().leaveGame(player)));
        return 1;
    }

    private static int cmdList(ServerCommandSource src) {
        GameManager gm = CobbleGames.getInstance().getGameManager();
        if (gm.getActiveGames().isEmpty()) {
            src.sendMessage(Text.literal("§7No hay partidas activas. Únete con §e/cg join <arena> <tipo>§7."));
            return 1;
        }
        src.sendMessage(Text.literal("§6═══ Partidas activas ═══"));
        gm.getActiveGames().forEach((id, g) -> {
            String estado = switch (g.getState()) {
                case WAITING  -> "§7⏳ Esperando";
                case STARTING -> "§e⏱ Iniciando";
                case INGAME   -> "§a▶ En juego";
                case ENDING   -> "§c⏹ Terminando";
            };
            src.sendMessage(Text.literal(
                "§e " + id + "\n§8  └ " + estado + " §8│ §f" + g.getPlayers().size() + " jug."));
        });
        return 1;
    }

    private static int cmdGames(ServerCommandSource src) {
        src.sendMessage(Text.literal("§6═══ Tipos de minijuego ═══"));
        CobbleGames.getInstance().getGameManager().getRegisteredGameIds()
            .forEach(id -> src.sendMessage(Text.literal("§8  ● §e" + id)));
        src.sendMessage(Text.literal("§7Usa: §e/cg join <arena> <tipo>"));
        return 1;
    }

    private static int cmdStart(ServerCommandSource src, String instanceId) {
        // FIX-CMD-2: mensaje descriptivo
        String msg = CobbleGames.getInstance().getGameManager()
            .forceStart(instanceId, src.getServer());
        src.sendMessage(Text.literal(msg));
        return msg.startsWith("§a") ? 1 : 0;
    }

    private static int cmdStop(ServerCommandSource src, String instanceId) {
        Minigame g = CobbleGames.getInstance().getGameManager().getGame(instanceId);
        if (g == null) { src.sendMessage(Text.literal("§cNo existe esa partida.")); return 0; }
        g.onEnd(src.getServer(), EndReason.ADMIN_STOP);
        src.sendMessage(Text.literal("§aPartida §e" + instanceId + " §adetenida por admin."));
        return 1;
    }

    // ═══ Arena — básico ═══════════════════════════════════════════════════════

    private static int cmdArenaCreate(ServerCommandSource src, String id) {
        ArenaManager am = CobbleGames.getInstance().getArenaManager();
        if (am.exists(id)) {
            src.sendMessage(Text.literal("§cYa existe una arena con id '§e" + id + "§c'."));
            return 0;
        }
        Arena arena = new Arena(id);
        am.registerArena(arena);
        CobbleGames.getInstance().getConfigLoader().saveArena(arena);
        src.sendMessage(Text.literal(
            "§aArena '§e" + id + "§a' creada.\n" +
            "§7Configura el lobby con §e/cg arena setlobby " + id + "\n" +
            "§7y añade spawns con §e/cg arena addspawn " + id));
        return 1;
    }

    private static int cmdArenaDelete(ServerCommandSource src, String id) {
        ArenaManager am = CobbleGames.getInstance().getArenaManager();
        if (!am.exists(id)) {
            src.sendMessage(Text.literal("§cArena '§e" + id + "§c' no existe."));
            return 0;
        }
        am.unregisterArena(id);
        // Borrar archivo JSON
        try {
            java.nio.file.Path file = src.getServer().getRunDirectory()
                .resolve("config").resolve("cobblegames").resolve("arenas").resolve(id + ".json");
            java.nio.file.Files.deleteIfExists(file);
        } catch (java.io.IOException e) {
            src.sendMessage(Text.literal("§c[Advertencia] No se pudo borrar el archivo JSON: " + e.getMessage()));
        }
        src.sendMessage(Text.literal("§aArena '§e" + id + "§a' eliminada."));
        return 1;
    }

    private static int cmdArenaList(ServerCommandSource src) {
        ArenaManager am = CobbleGames.getInstance().getArenaManager();
        src.sendMessage(Text.literal("§6═══ Arenas (" + am.getArenaCount() + ") ═══"));
        am.getAllArenas().forEach(a -> {
            String bounds = a.hasBounds() ? "§a✔" : "§c✘";
            String lobby  = !a.getLobbyPos().equals(net.minecraft.util.math.BlockPos.ORIGIN) ? "§a✔" : "§c✘";
            src.sendMessage(Text.literal(
                "§e " + a.getId() + " §8│ §7Lobby:" + lobby +
                " §7Bounds:" + bounds +
                " §7Spawns:§f" + a.getSpawnPoints().size() +
                " §7CPs:§f" + a.getCheckpoints().size()));
        });
        return 1;
    }

    private static int cmdArenaInfo(ServerCommandSource src, String arenaId) {
        Arena a = getArenaOrFail(src, arenaId);
        if (a == null) return 0;
        String boundsStr = a.hasBounds()
            ? posStr(a.getBoundsMin()) + " §7→ " + posStr(a.getBoundsMax()) +
              " §8(" + a.boundsWidth() + "×" + a.boundsHeight() + "×" + a.boundsDepth() + ")"
            : "§cNo definidos";
        // FIX-CMD-6: mostrar colorFloorY y tileSize
        String floorY   = a.getColorFloorY() != null ? "§f" + a.getColorFloorY() : "§8no definido";
        src.sendMessage(Text.literal(
            "§6═══ Arena: " + a.getId() + " ═══\n" +
            "§7  Nombre:    §f" + a.getDisplayName() + "\n" +
            "§7  Mundo:     §f" + a.getWorldId() + "\n" +
            "§7  Lobby:     §f" + posStr(a.getLobbyPos()) + "\n" +
            "§7  Spawns:    §f" + a.getSpawnPoints().size() + "\n" +
            "§7  Bounds:    " + boundsStr + "\n" +
            "§7  CPs:       §f" + a.getCheckpoints().size() + "\n" +
            "§7  Boosts:    §f" + a.getBoostPositions().size() + "\n" +
            "§7  Monedas:   §f" + a.getCoinSpawnPoints().size() + "\n" +
            "§7  Colina:    §f" + posStr(a.getHillCenter()) + " §7r=§f" + a.getHillRadius() + "\n" +
            "§7  Meta:      §f" + posStr(a.getFinishLine()) + "\n" +
            "§7  FloorY:    " + floorY + "\n" +
            "§7  TileSize:  §f" + a.getColorFloorTileSize() + "×" + a.getColorFloorTileSize()
        ));
        return 1;
    }

    private static int cmdSetLobby(ServerCommandSource src, String arenaId) {
        return withPlayerArena(src, arenaId, (player, arena) -> {
            arena.setLobbyPos(player.getBlockPos());
            src.sendMessage(Text.literal("§aLobby en " + posStr(player.getBlockPos())));
            save(arena);
        });
    }

    private static int cmdSetWorld(ServerCommandSource src, String arenaId, String worldId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        arena.setWorldId(worldId);
        save(arena);
        src.sendMessage(Text.literal("§aMundo de '§e" + arenaId + "§a' → §e" + worldId));
        return 1;
    }

    // ═══ Spawns ═══════════════════════════════════════════════════════════════

    private static int cmdAddSpawn(ServerCommandSource src, String arenaId) {
        return withPlayerArena(src, arenaId, (player, arena) -> {
            arena.addSpawnPoint(player.getBlockPos());
            src.sendMessage(Text.literal("§aSpawn §e#" + arena.getSpawnPoints().size() +
                " §aen " + posStr(player.getBlockPos())));
            save(arena);
        });
    }

    private static int cmdClearSpawns(ServerCommandSource src, String arenaId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        int n = arena.getSpawnPoints().size();
        arena.clearSpawnPoints();
        save(arena);
        src.sendMessage(Text.literal("§a" + n + " spawns eliminados de §e" + arenaId));
        return 1;
    }

    // ═══ Bounds ═══════════════════════════════════════════════════════════════

    private static int cmdBoundsPos1(ServerCommandSource src, String arenaId) {
        ServerPlayerEntity player = src.getPlayer();
        if (player == null) { src.sendMessage(Text.literal("§cSolo jugadores.")); return 0; }
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        storePendingPos1(player.getUuid(), player.getBlockPos());
        src.sendMessage(Text.literal(
            "§aPosición 1: §e" + posStr(player.getBlockPos()) + "\n" +
            "§7Ve a la esquina opuesta y usa §e/cg arena setbounds " + arenaId + " pos2\n" +
            "§8(Expira en 5 min)"));
        return 1;
    }

    private static int cmdBoundsPos2(ServerCommandSource src, String arenaId) {
        ServerPlayerEntity player = src.getPlayer();
        if (player == null) { src.sendMessage(Text.literal("§cSolo jugadores.")); return 0; }
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        BlockPos pos1 = consumePendingPos1(player.getUuid());
        if (pos1 == null) {
            src.sendMessage(Text.literal("§cPrimero define pos1 con §e/cg arena setbounds " + arenaId + " pos1"));
            return 0;
        }
        arena.setBounds(pos1, player.getBlockPos());
        save(arena);
        src.sendMessage(Text.literal(
            "§aBounds definidos:\n" +
            "§7  Mín: §e" + posStr(arena.getBoundsMin()) + "\n" +
            "§7  Máx: §e" + posStr(arena.getBoundsMax()) + "\n" +
            "§7  Tamaño: §e" + arena.boundsWidth() + "×" + arena.boundsHeight() + "×" + arena.boundsDepth() + " §7bloques"));
        return 1;
    }

    private static int cmdClearBounds(ServerCommandSource src, String arenaId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        arena.clearBounds();
        save(arena);
        src.sendMessage(Text.literal("§aBounds eliminados de §e" + arenaId));
        return 1;
    }

    private static int cmdShowBounds(ServerCommandSource src, String arenaId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        if (!arena.hasBounds()) {
            src.sendMessage(Text.literal("§7Arena §e" + arenaId + " §7no tiene bounds definidos."));
        } else {
            src.sendMessage(Text.literal(
                "§6Bounds de §e" + arenaId + ":\n" +
                "§7  Mín: §e" + posStr(arena.getBoundsMin()) + "\n" +
                "§7  Máx: §e" + posStr(arena.getBoundsMax()) + "\n" +
                "§7  Tamaño: §a" + arena.boundsWidth() + "×" + arena.boundsHeight() + "×" + arena.boundsDepth() + " §7bloques"));
        }
        return 1;
    }

    // ═══ Monedas ══════════════════════════════════════════════════════════════

    private static int cmdAddCoin(ServerCommandSource src, String arenaId) {
        return withPlayerArena(src, arenaId, (player, arena) -> {
            arena.addCoinSpawnPoint(player.getBlockPos());
            src.sendMessage(Text.literal("§aMoneda §e#" + arena.getCoinSpawnPoints().size() +
                " §aen " + posStr(player.getBlockPos())));
            save(arena);
        });
    }

    private static int cmdClearCoin(ServerCommandSource src, String arenaId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        int n = arena.getCoinSpawnPoints().size();
        arena.clearCoinSpawnPoints();
        save(arena);
        src.sendMessage(Text.literal("§a" + n + " spawn(s) de monedas eliminados de §e" + arenaId));
        return 1;
    }

    // ═══ Checkpoints ══════════════════════════════════════════════════════════

    private static int cmdAddCheckpoint(ServerCommandSource src, String arenaId) {
        return withPlayerArena(src, arenaId, (player, arena) -> {
            arena.addCheckpoint(player.getBlockPos());
            int n = arena.getCheckpoints().size();
            src.sendMessage(Text.literal("§aCheckpoint §e#" + n +
                " §aen " + posStr(player.getBlockPos()) + "\n" +
                "§8Orden: #1 → #2 → … → #" + n + " (vuelta completa)"));
            save(arena);
        });
    }

    private static int cmdRemoveCheckpoint(ServerCommandSource src, String arenaId, int number) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        if (!arena.removeCheckpoint(number - 1)) {
            src.sendMessage(Text.literal("§cCheckpoint #" + number +
                " no existe. Total: " + arena.getCheckpoints().size()));
            return 0;
        }
        save(arena);
        src.sendMessage(Text.literal("§aCheckpoint #" + number + " eliminado. Quedan: §e" + arena.getCheckpoints().size()));
        return 1;
    }

    private static int cmdClearCheckpoints(ServerCommandSource src, String arenaId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        int n = arena.getCheckpoints().size();
        arena.clearCheckpoints();
        save(arena);
        src.sendMessage(Text.literal("§a" + n + " checkpoint(s) eliminados de §e" + arenaId));
        return 1;
    }

    private static int cmdListCheckpoints(ServerCommandSource src, String arenaId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        var cps = arena.getCheckpoints();
        if (cps.isEmpty()) { src.sendMessage(Text.literal("§7Sin checkpoints en §e" + arenaId)); return 1; }
        src.sendMessage(Text.literal("§6Checkpoints de §e" + arenaId + " §8(" + cps.size() + "):"));
        for (int i = 0; i < cps.size(); i++) {
            String label = i == 0 ? "§aINICIO" : (i == cps.size() - 1 ? "§eMETA" : "§7#" + (i + 1));
            src.sendMessage(Text.literal("  " + label + " §8→ §f" + posStr(cps.get(i))));
        }
        return 1;
    }

    // ═══ Boost pads ═══════════════════════════════════════════════════════════

    private static int cmdAddBoost(ServerCommandSource src, String arenaId) {
        return withPlayerArena(src, arenaId, (player, arena) -> {
            arena.addBoostPosition(player.getBlockPos());
            src.sendMessage(Text.literal("§6⚡ Boost §e#" + arena.getBoostPositions().size() +
                " §aen " + posStr(player.getBlockPos())));
            save(arena);
        });
    }

    private static int cmdRemoveBoost(ServerCommandSource src, String arenaId, int number) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        if (!arena.removeBoostPosition(number - 1)) {
            src.sendMessage(Text.literal("§cBoost #" + number +
                " no existe. Total: " + arena.getBoostPositions().size()));
            return 0;
        }
        save(arena);
        src.sendMessage(Text.literal("§aBoost #" + number + " eliminado. Quedan: §e" + arena.getBoostPositions().size()));
        return 1;
    }

    private static int cmdClearBoosts(ServerCommandSource src, String arenaId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        int n = arena.getBoostPositions().size();
        arena.clearBoostPositions();
        save(arena);
        src.sendMessage(Text.literal("§a" + n + " boost(s) eliminados de §e" + arenaId));
        return 1;
    }

    private static int cmdListBoosts(ServerCommandSource src, String arenaId) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        var boosts = arena.getBoostPositions();
        if (boosts.isEmpty()) { src.sendMessage(Text.literal("§7Sin boost pads en §e" + arenaId)); return 1; }
        src.sendMessage(Text.literal("§6⚡ Boost pads de §e" + arenaId + " §8(" + boosts.size() + "):"));
        for (int i = 0; i < boosts.size(); i++)
            src.sendMessage(Text.literal("  §e#" + (i + 1) + " §8→ §f" + posStr(boosts.get(i))));
        return 1;
    }

    // ═══ KotH / Finish ════════════════════════════════════════════════════════

    private static int cmdSetHill(ServerCommandSource src, String arenaId) {
        return withPlayerArena(src, arenaId, (player, arena) -> {
            arena.setHillCenter(player.getBlockPos());
            src.sendMessage(Text.literal("§aColina en " + posStr(player.getBlockPos()) +
                " §8(radio: §e" + arena.getHillRadius() + "§8)"));
            save(arena);
        });
    }

    private static int cmdSetHillRadius(ServerCommandSource src, String arenaId, double radius) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        arena.setHillRadius(radius);
        save(arena);
        src.sendMessage(Text.literal("§aRadio de colina: §e" + radius + " §7bloques"));
        return 1;
    }

    private static int cmdSetFinish(ServerCommandSource src, String arenaId) {
        return withPlayerArena(src, arenaId, (player, arena) -> {
            arena.setFinishLine(player.getBlockPos());
            src.sendMessage(Text.literal("§aMeta en " + posStr(player.getBlockPos())));
            save(arena);
        });
    }

    // ═══ Color Floor ══════════════════════════════════════════════════════════

    private static int cmdSetFloor(ServerCommandSource src, String arenaId) {
        return withPlayerArena(src, arenaId, (player, arena) -> {
            int y = player.getBlockPos().getY();
            arena.setColorFloorY(y);
            save(arena);
            src.sendMessage(Text.literal(
                "§aY del suelo Color Floor: §e" + y + "\n" +
                "§7Los tiles de lana se generarán en Y=" + y + ".\n" +
                "§7Tamaño de tile: §e" + arena.getColorFloorTileSize() + "×" + arena.getColorFloorTileSize() +
                " §7— cámbialo con §e/cg arena settilesize " + arenaId + " <n>"));
        });
    }

    private static int cmdSetTileSize(ServerCommandSource src, String arenaId, int size) {
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        arena.setColorFloorTileSize(size);
        save(arena);
        int tilesX = arena.boundsWidth() > 0  ? (int) Math.ceil((double) arena.boundsWidth() / size)  : 0;
        int tilesZ = arena.boundsDepth() > 0  ? (int) Math.ceil((double) arena.boundsDepth() / size)  : 0;
        String tileInfo = tilesX > 0
            ? "→ §e" + tilesX + "×" + tilesZ + " §7tiles (~§e" + (tilesX * tilesZ) + " §7en total)"
            : "§8(Define bounds para calcular tiles)";
        Integer floorY = arena.getColorFloorY();
        src.sendMessage(Text.literal(
            "§aTamaño de tile: §e" + size + "×" + size + " §7bloques. " + tileInfo +
            (floorY == null ? "\n§c¡Recuerda definir el Y del suelo con /cg arena setfloor " + arenaId + "!" : "")));
        return 1;
    }

    // ═══ Utilidades ═══════════════════════════════════════════════════════════

    @FunctionalInterface
    private interface PlayerArenaAction {
        void execute(ServerPlayerEntity player, Arena arena);
    }

    private static int withPlayerArena(ServerCommandSource src, String arenaId, PlayerArenaAction action) {
        ServerPlayerEntity player = src.getPlayer();
        if (player == null) { src.sendMessage(Text.literal("§cSolo jugadores.")); return 0; }
        Arena arena = getArenaOrFail(src, arenaId);
        if (arena == null) return 0;
        action.execute(player, arena);
        return 1;
    }

    private static Arena getArenaOrFail(ServerCommandSource src, String arenaId) {
        Arena arena = CobbleGames.getInstance().getArenaManager().getArena(arenaId);
        if (arena == null)
            src.sendMessage(Text.literal("§cArena '§e" + arenaId + "§c' no encontrada. Usa §e/cg arena list"));
        return arena;
    }

    private static void save(Arena arena) {
        CobbleGames.getInstance().getConfigLoader().saveArena(arena);
    }

    private static String posStr(BlockPos pos) {
        if (pos == null || pos.equals(net.minecraft.util.math.BlockPos.ORIGIN)) return "§8no definida";
        return "§f(" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ")";
    }
}
