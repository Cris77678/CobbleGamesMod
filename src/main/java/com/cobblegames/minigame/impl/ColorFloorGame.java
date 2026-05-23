package com.cobblegames.minigame.impl;

import com.sic.music.MinigameSounds;
import com.cobblegames.announce.AnnouncementSystem;
import com.cobblegames.arena.Arena;
import com.cobblegames.minigame.AbstractMinigame;
import com.cobblegames.minigame.EndReason;
import com.cobblegames.minigame.ValidationResult;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.component.DataComponentTypes;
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
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;

import java.util.*;

/**
 * Color Floor v5.0 — Dificultad Progresiva con Modo Infernal
 *
 * CAMBIOS v5.0:
 *  - A partir de la ronda 10: solo 2 colores disponibles, ceguera + náuseas.
 *  - Safe tiles se reducen progresivamente con cada ronda hasta un mínimo de 3 bloques.
 *  - Tiempo de movimiento se reduce por ronda pero con mínimo jugable (3.5 s).
 *  - Náuseas con amplificador suave para no bloquear el movimiento.
 *  - Efectos se reaplican cada ronda según el número actual.
 */
public class ColorFloorGame extends AbstractMinigame {

    // ─── Colores disponibles ──────────────────────────────────────────────────
    private static final List<Block> ALL_COLORS = List.of(
        Blocks.WHITE_WOOL,
        Blocks.ORANGE_WOOL,
        Blocks.MAGENTA_WOOL,
        Blocks.LIGHT_BLUE_WOOL,
        Blocks.YELLOW_WOOL,
        Blocks.LIME_WOOL,
        Blocks.PINK_WOOL,
        Blocks.CYAN_WOOL
    );

    private static final String[] COLOR_NAMES = {
        "§fBLANCO",
        "§6NARANJA",
        "§5MAGENTA",
        "§bAZUL CLARO",
        "§eAMARILLO",
        "§aVERDE LIMA",
        "§dROSA",
        "§3CYAN"
    };

    // ─── Tiempos base ─────────────────────────────────────────────────────────
    // Ronda 1 = 5s (100 ticks), se reduce 5 ticks/ronda, mínimo jugable = 70 ticks (3.5s)
    private static final int GREEN_TIME_BASE    = 80;   // 4s iniciales
    private static final int GREEN_TIME_MIN     = 45;   // 2.25 s — mínimo
    private static final int GREEN_TIME_STEP    = 7;    // ticks menos por ronda
    private static final int WARNING_TICKS      = 20;   // 1 s aviso
    private static final int FALL_TICKS         = 30;   // 1.5 s física
    private static final int REGEN_PAUSE_TICKS  = 40;   // 2 s entre rondas

    // ─── Umbral de modo infernal ──────────────────────────────────────────────
    private static final int HELL_ROUND         = 7;    // a partir de esta ronda: 2 colores + efectos

    // ─── Estado del juego ─────────────────────────────────────────────────────
    private List<Block>              availableColors;
    private Block                    safeColor;
    private boolean                  floorGenerated = false;
    private int                      tileSize;
    private int                      floorY;

    private enum Phase { ANNOUNCING, WARNING, DROPPING, CHECK, REGENERATING }
    private Phase phase      = Phase.ANNOUNCING;
    private int   phaseTimer = 0;
    private int   round      = 0;

    private final Map<Block, List<BlockPos>> floorTiles  = new LinkedHashMap<>();
    private final Set<Long>                  safeTileSet = new HashSet<>();

    private final Random random = new Random();

    // ─── Constructor ──────────────────────────────────────────────────────────

    public ColorFloorGame(Arena arena) {
        super(arena);
        setMusic(MinigameSounds.MUSIC_COIN_COLLECTOR, 20 * 120);
    }

    @Override public String getId()          { return "color_floor"; }
    @Override public String getDisplayName() { return "Color Floor"; }
    @Override public int getMinPlayers()     { return 2; }
    @Override public int getMaxPlayers()     { return 16; }

    // ─── Desactivar Vuelo ────────────────────────────────────────────────────
    public void disableFlight(ServerPlayerEntity player) {
        if (player.getAbilities().allowFlying || player.getAbilities().flying) {
            player.getAbilities().allowFlying = false;
            player.getAbilities().flying = false;
            player.sendAbilitiesUpdate();
        }
    }

    // ─── Validación ───────────────────────────────────────────────────────────

    @Override
    protected void validate(ValidationResult result) {
        super.validate(result);
        if (!arena.hasBounds())
            result.addError("Color Floor requiere bounds (boundsMin+boundsMax).");
        if (arena.getColorFloorY() == null)
            result.addError("No hay Y de suelo definido. Usa /cg arena setfloor <arena>.");
    }

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    @Override
    protected void onGameStart(MinecraftServer server) {
        availableColors = new ArrayList<>(ALL_COLORS);
        floorTiles.clear();
        safeTileSet.clear();
        floorGenerated = false;
        round    = 0;
        tileSize = arena.getColorFloorTileSize();
        floorY   = arena.getColorFloorY();

        ServerWorld world = server.getWorld(arena.getWorldKey());
        if (world != null) scanOrGenerateFloor(world);

        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p == null) continue;
            p.changeGameMode(GameMode.SURVIVAL);
            disableFlight(p);
            applyProtectionEffects(p);

            ItemStack feather = new ItemStack(Items.FEATHER);
            feather.set(DataComponentTypes.CUSTOM_NAME,
                net.minecraft.text.Text.literal("§bPluma de Doble Salto"));
            p.getInventory().setStack(4, feather);
        }

        AnnouncementSystem.announce(server, players,
            "§eColor Floor §7| Tiles: §a" + tileSize + "×" + tileSize
            + " §7| §b¡Usa la Pluma para saltar! §7Cooldown: §a8s"
            + " §7| §c¡Puedes empujar a otros jugadores!");

        startNextRound(server);
    }

    @Override
    protected void onGameTick(MinecraftServer server) {
        phaseTimer--;
        ServerWorld world = server.getWorld(arena.getWorldKey());

        switch (phase) {
            case ANNOUNCING -> {
                if (world != null && phaseTimer % 10 == 0 && safeColor != null) {
                    spawnSafeZoneParticles(world);
                }
                if (phaseTimer <= 0) {
                    phase      = Phase.WARNING;
                    phaseTimer = WARNING_TICKS;
                    AnnouncementSystem.announceTitle(server, players,
                        "§c⚠ ¡El suelo cae en §f" + (WARNING_TICKS / 20) + "s§c!", "");
                    if (getBossBar() != null) getBossBar().setColor(BossBar.Color.RED);
                }
            }

            case WARNING -> {
                if (phaseTimer <= 0) {
                    dropUnsafeFloor(server, world);
                    phase      = Phase.DROPPING;
                    phaseTimer = FALL_TICKS;
                }
            }

            case DROPPING -> {
                if (phaseTimer <= 0) {
                    phase      = Phase.CHECK;
                    phaseTimer = 5;
                }
            }

            case CHECK -> {
                if (phaseTimer <= 0) {
                    eliminateUnsafePlayers(server);
                    phase      = Phase.REGENERATING;
                    phaseTimer = REGEN_PAUSE_TICKS;
                }
            }

            case REGENERATING -> {
                if (phaseTimer <= 0) {
                    List<ServerPlayerEntity> active = getActivePlayers(server);
                    if (active.size() <= 1) {
                        onEnd(server, active.isEmpty() ? EndReason.TIME_OVER : EndReason.WINNER_FOUND);
                        return;
                    }
                    startNextRound(server);
                }
            }
        }
    }

    @Override
    protected void onGameEnd(MinecraftServer server, EndReason reason) {
        // FIX-CF-1: Capturar al ganador ANTES de limpiar el mundo/inventarios.
        // getActivePlayers() puede devolver vacío si el último jugador acaba de
        // ser eliminado en el mismo tick (ej. todos caen a la vez en la última ronda).
        // En ese caso buscamos al último jugador que quedaba activo mirando
        // quién NO está en eliminatedPlayers.
        List<ServerPlayerEntity> survivors = getActivePlayers(server);
        ServerPlayerEntity winner = null;

        if (!survivors.isEmpty()) {
            winner = survivors.get(0);
        } else if (reason == EndReason.WINNER_FOUND) {
            // Último superviviente ya eliminado por timing — buscarlo en la lista
            // de todos los jugadores excluyendo los que se eliminaron antes del último tick
            // (el que se acaba de eliminar para llegar a 0 activos ES el ganador)
            for (UUID uuid : players) {
                ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
                if (p != null && !eliminatedPlayers.contains(uuid)) {
                    winner = p;
                    break;
                }
            }
            // Si eliminatedPlayers ya los tiene a todos (mismo tick), el ganador es
            // el último en entrar a eliminatedPlayers — no podemos saberlo, así que
            // tomamos al último jugador de la lista como referencia de desempate
            if (winner == null && !players.isEmpty()) {
                // Buscar al último eliminado (el que tenía más tiempo en juego)
                // como ganador honorífico en caso de caída simultánea
                UUID lastEliminated = null;
                for (UUID uuid : players) {
                    lastEliminated = uuid;  // iteramos en orden de inserción
                }
                if (lastEliminated != null) {
                    winner = server.getPlayerManager().getPlayer(lastEliminated);
                }
            }
        }

        // ── Limpiar mundo e inventarios ───────────────────────────────────────
        ServerWorld world = server.getWorld(arena.getWorldKey());
        if (world != null) removeAllFloors(world);

        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) {
                p.changeGameMode(GameMode.ADVENTURE);
                p.removeStatusEffect(StatusEffects.BLINDNESS);
                p.removeStatusEffect(StatusEffects.NAUSEA);
                p.removeStatusEffect(StatusEffects.LEVITATION);
                p.getInventory().clear();
            }
        }

        // ── Anunciar resultado ────────────────────────────────────────────────
        if (winner != null) {
            AnnouncementSystem.announceTitle(server, players,
                "§a¡" + winner.getName().getString() + " ganó!",
                "§7Sobrevivió §e" + round + " §7rondas de Color Floor");
            rewardSystem.giveRewards(server, List.of(winner.getUuid()), getDisplayName());
            rewardSystem.giveParticipationRewards(server, players,
                List.of(winner.getUuid()), getDisplayName());
        } else {
            AnnouncementSystem.announce(server, players, "§7Empate — todos cayeron.");
            rewardSystem.giveParticipationRewards(server, players, List.of(), getDisplayName());
        }
    }

    // ─── BossBar ─────────────────────────────────────────────────────────────

    @Override
    protected String getBossBarTitle(MinecraftServer server) {
        String safeStr = safeColor != null
            ? COLOR_NAMES[ALL_COLORS.indexOf(safeColor)]
            : "§7?";
        int alive = getActivePlayers(server).size();
        String phaseStr = switch (phase) {
            case ANNOUNCING   -> "§7Ir a: " + safeStr;
            case WARNING      -> "§c¡Cae en " + Math.max(0, phaseTimer / 20) + "s!";
            case DROPPING     -> "§c¡CAYENDO!";
            case CHECK        -> "§c¡Comprobando!";
            case REGENERATING -> "§7Siguiente ronda...";
        };
        return "§eColor Floor §7| §fRonda: §e" + round
            + " §7| " + phaseStr + " §7| §fVivos: §e" + alive;
    }

    @Override
    protected float getBossBarProgress(MinecraftServer server) {
        int total = switch (phase) {
            case ANNOUNCING   -> GREEN_TIME_BASE;
            case WARNING      -> WARNING_TICKS;
            case DROPPING     -> FALL_TICKS;
            default           -> REGEN_PAUSE_TICKS;
        };
        return Math.max(0f, Math.min(1f, (float) phaseTimer / Math.max(1, total)));
    }

    // ─── Mecánicas de ronda ───────────────────────────────────────────────────

    /**
     * Calcula el tiempo de movimiento para la ronda actual.
     * Ronda 1  = 5.0s (100 ticks)
     * Ronda 7  = 3.5s (70 ticks)  ← mínimo, se estabiliza aquí
     * Ronda 10+ = mismo mínimo pero con efectos de ceguera/náuseas
     */
    private int getGreenTicksForRound(int r) {
        return Math.max(GREEN_TIME_MIN, GREEN_TIME_BASE - (r - 1) * GREEN_TIME_STEP);
    }

    /**
     * Calcula cuántos tiles seguros aparecen en esta ronda.
     * Ronda 1-5  : se reduce gradualmente desde totalTiles/colores hasta ~10
     * Ronda 6+   : se reduce 1 tile por ronda hasta mínimo de 3
     */
    private int getSafeTilesForRound(int r, int totalTiles, int colorCount) {
        int base = Math.max(3, totalTiles / Math.max(1, colorCount));
        // Reducción agresiva: -2 tiles por ronda, mínimo absoluto 2
        int count = Math.max(2, base - (r - 1) * 2);
        return count;
    }

    private void startNextRound(MinecraftServer server) {
        round++;
        ServerWorld world = server.getWorld(arena.getWorldKey());

        // ── MODO INFERNAL: a partir de ronda 10, solo 2 colores ──────────────
        if (round == HELL_ROUND) {
            // Reducir a exactamente 2 colores: el color seguro actual + uno aleatorio
            reduceToTwoColors(server);
            AnnouncementSystem.announce(server, players,
                "§4§l¡MODO INFERNAL ACTIVADO! §cSolo quedan §f2 colores§c. §8¡Buena suerte...");
        } else if (round > HELL_ROUND && availableColors.size() > 2) {
            // Por si hubiera más de 2 (no debería pasar, pero safety check)
            reduceToTwoColors(server);
        } else if (round > 1 && round < HELL_ROUND && availableColors.size() > 2) {
            // Cada ronda antes del umbral: quitar un color
            List<Block> removable = new ArrayList<>(availableColors);
            if (safeColor != null) removable.remove(safeColor);
            if (!removable.isEmpty()) {
                Block removed = removable.get(random.nextInt(removable.size()));
                availableColors.remove(removed);
                AnnouncementSystem.announce(server, players,
                    "§8¡El color " + COLOR_NAMES[ALL_COLORS.indexOf(removed)]
                    + " §8ya no estará disponible!");
            }
        }

        // ── Elegir nuevo color seguro ─────────────────────────────────────────
        List<Block> candidates = new ArrayList<>(availableColors);
        if (candidates.size() > 1 && safeColor != null) candidates.remove(safeColor);
        safeColor = candidates.get(random.nextInt(candidates.size()));

        // ── Regenerar suelo ───────────────────────────────────────────────────
        if (round > 1 && world != null) {
            regenerateDynamicFloor(world);
        } else {
            safeTileSet.clear();
            for (BlockPos p : floorTiles.getOrDefault(safeColor, List.of())) {
                safeTileSet.add(packXZ(p.getX(), p.getZ()));
            }
        }

        int currentGreenTicks = getGreenTicksForRound(round);
        String colorName = COLOR_NAMES[ALL_COLORS.indexOf(safeColor)];
        int safeCount    = safeTileSet.size();

        phase      = Phase.ANNOUNCING;
        phaseTimer = currentGreenTicks;

        AnnouncementSystem.announceTitle(server, players,
            "§eRonda " + round + " — Ve al color:", colorName);
        AnnouncementSystem.announce(server, players,
            "§7¡Tienes §a" + String.format("%.1f", currentGreenTicks / 20.0) + "s §7para pararte en "
            + colorName + "§7! §8(Tiles seguros: " + safeCount
            + " | Colores: " + availableColors.size() + ")");
        AnnouncementSystem.announceSound(server, players,
            SoundEvents.BLOCK_NOTE_BLOCK_PLING.value(), 1f, 1.2f);

        if (getBossBar() != null) getBossBar().setColor(BossBar.Color.GREEN);

        // ── Efectos de modo infernal (ronda 10+) ─────────────────────────────
        if (round >= HELL_ROUND) {
            for (ServerPlayerEntity p : getActivePlayers(server)) {
                applyHellEffects(p, currentGreenTicks);
            }
            if (round == HELL_ROUND) {
                // El mensaje ya se mostró arriba al activarse
            } else {
                AnnouncementSystem.announce(server, players,
                    "§8§k|§r §4¡Visión reducida + Náuseas! §8§k|");
            }
        }
    }

    /**
     * Aplica ceguera y náuseas durante el tiempo de la fase ANNOUNCING.
     * - Ceguera: amplificador 0 (oscuridad parcial, se puede jugar pero incomoda)
     * - Náuseas:  amplificador 0 (leve tambaleo visual, NO bloquea el movimiento)
     *   Duración: solo el tiempo de movimiento + WARNING para que desaparezca
     *   al caer el suelo.
     */
    private void applyHellEffects(ServerPlayerEntity player, int durationTicks) {
        int dur = durationTicks + WARNING_TICKS + 10; // un poco extra para solape
        // Blindness amplifier 1 = oscuridad casi total
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.BLINDNESS, dur, 1, false, false, false));
        // Nausea amplifier 1 = tambaleo fuerte pero sin bloquear movimiento
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.NAUSEA, dur, 1, false, false, false));
        // Levitación leve: hace que sea más difícil mantenerse en el suelo
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.LEVITATION, dur, 0, false, false, false));
    }

    /**
     * Reduce la lista de colores disponibles a exactamente 2:
     * el color seguro actual + el siguiente más frecuente en el suelo.
     */
    private void reduceToTwoColors(MinecraftServer server) {
        if (availableColors.size() <= 2) return;

        // Mantener safeColor + un color aleatorio distinto
        List<Block> others = new ArrayList<>(availableColors);
        if (safeColor != null) others.remove(safeColor);

        // Escoger uno al azar para conservar
        Block keep = others.get(random.nextInt(others.size()));

        // Construir nueva lista con solo esos 2
        availableColors = new ArrayList<>();
        if (safeColor != null) availableColors.add(safeColor);
        if (!availableColors.contains(keep)) availableColors.add(keep);

        // Anunciar los colores que quedan
        StringBuilder msg = new StringBuilder("§4Colores restantes: ");
        for (Block b : availableColors) {
            msg.append(COLOR_NAMES[ALL_COLORS.indexOf(b)]).append("§8, ");
        }
        AnnouncementSystem.announce(server, players, msg.toString());
    }

    private void dropUnsafeFloor(MinecraftServer server, ServerWorld world) {
        if (world == null) return;

        BlockPos min = arena.getBoundsMin();
        BlockPos max = arena.getBoundsMax();
        int xMax = Math.max(min.getX(), max.getX());
        int zMax = Math.max(min.getZ(), max.getZ());

        int dropped = 0;

        for (Map.Entry<Block, List<BlockPos>> entry : floorTiles.entrySet()) {
            if (entry.getKey() == safeColor) continue;
            for (BlockPos pos : entry.getValue()) {
                int endX = Math.min(pos.getX() + tileSize - 1, xMax);
                int endZ = Math.min(pos.getZ() + tileSize - 1, zMax);
                for (int x = pos.getX(); x <= endX; x++) {
                    for (int z = pos.getZ(); z <= endZ; z++) {
                        world.setBlockState(new BlockPos(x, floorY, z), Blocks.AIR.getDefaultState(), 3);
                    }
                }
                dropped++;
            }
        }

        AnnouncementSystem.announceSound(server, players, SoundEvents.BLOCK_WOOL_BREAK, 1f, 0.8f);
        AnnouncementSystem.announce(server, players, "§c¡" + dropped + " tiles de suelo cayeron!");
    }

    private void eliminateUnsafePlayers(MinecraftServer server) {
        List<ServerPlayerEntity> active = new ArrayList<>(getActivePlayers(server));
        // Primero identificar quiénes están en color seguro y quiénes no
        List<ServerPlayerEntity> toEliminate = new ArrayList<>();
        List<ServerPlayerEntity> safe = new ArrayList<>();
        for (ServerPlayerEntity player : active) {
            if (isOnSafeColor(player)) safe.add(player);
            else toEliminate.add(player);
        }
        // FIX-CF-2: Si todos cayeron a la vez, el último en la lista de seguros
        // (si los hay) gana. Si nadie está seguro, eliminar a todos — onEnd
        // detectará WINNER_FOUND con 0 activos y buscará al "último" jugador.
        for (ServerPlayerEntity player : toEliminate) {
            eliminatePlayer(server, player,
                "§c¡No estabas en el color seguro! Eliminado de Color Floor.");
            // Si ya se activó el fin del juego, dejar de procesar
            if (getState() == com.cobblegames.minigame.GameState.ENDING) return;
        }
    }

    // ─── Hitbox para colisiones ───────────────────────────────────────────────
    private boolean isOnSafeColor(ServerPlayerEntity player) {
        if (player.getY() < floorY - 1) return false;

        net.minecraft.util.math.Box box = player.getBoundingBox();
        int minX = net.minecraft.util.math.MathHelper.floor(box.minX);
        int maxX = net.minecraft.util.math.MathHelper.floor(box.maxX);
        int minZ = net.minecraft.util.math.MathHelper.floor(box.minZ);
        int maxZ = net.minecraft.util.math.MathHelper.floor(box.maxZ);

        ServerWorld world = (ServerWorld) player.getWorld();

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (world.getBlockState(new BlockPos(x, floorY, z)).isOf(safeColor)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void scanOrGenerateFloor(ServerWorld world) {
        BlockPos min = arena.getBoundsMin();
        BlockPos max = arena.getBoundsMax();
        if (min == null || max == null) return;

        int xMin = Math.min(min.getX(), max.getX());
        int xMax = Math.max(min.getX(), max.getX());
        int zMin = Math.min(min.getZ(), max.getZ());
        int zMax = Math.max(min.getZ(), max.getZ());

        floorTiles.clear();

        for (int x = xMin; x <= xMax; x++) {
            for (int z = zMin; z <= zMax; z++) {
                BlockPos pos  = new BlockPos(x, floorY, z);
                Block    block = world.getBlockState(pos).getBlock();
                if (ALL_COLORS.contains(block)) {
                    floorTiles.computeIfAbsent(block, k -> new ArrayList<>()).add(pos);
                    floorGenerated = true;
                }
            }
        }

        if (floorGenerated) {
            availableColors.removeIf(c -> !floorTiles.containsKey(c));
        } else {
            generateFloor(world, xMin, xMax, zMin, zMax);
        }
    }

    private void generateFloor(ServerWorld world, int xMin, int xMax, int zMin, int zMax) {
        int xSize = xMax - xMin + 1;
        int zSize = zMax - zMin + 1;

        int effectiveTile = tileSize;
        while (effectiveTile > 2 && (xSize / effectiveTile < 2 || zSize / effectiveTile < 2)) {
            effectiveTile--;
        }
        if (effectiveTile < 2) effectiveTile = 2;
        this.tileSize = effectiveTile;

        int tilesX = (int) Math.ceil((double) xSize / effectiveTile);
        int tilesZ = (int) Math.ceil((double) zSize / effectiveTile);

        List<int[]> tileCoords = new ArrayList<>();
        for (int tx = 0; tx < tilesX; tx++)
            for (int tz = 0; tz < tilesZ; tz++)
                tileCoords.add(new int[]{tx, tz});
        Collections.shuffle(tileCoords, random);

        int colorCount = availableColors.size();
        int colorIdx   = 0;

        for (int[] coord : tileCoords) {
            int tx = coord[0]; int tz = coord[1];
            Block color = availableColors.get(colorIdx % colorCount);
            colorIdx++;

            int x0 = xMin + tx * effectiveTile;
            int z0 = zMin + tz * effectiveTile;
            int x1 = Math.min(x0 + effectiveTile - 1, xMax);
            int z1 = Math.min(z0 + effectiveTile - 1, zMax);

            BlockPos tileOrigin = new BlockPos(x0, floorY, z0);
            floorTiles.computeIfAbsent(color, k -> new ArrayList<>()).add(tileOrigin);

            for (int x = x0; x <= x1; x++)
                for (int z = z0; z <= z1; z++)
                    world.setBlockState(new BlockPos(x, floorY, z), color.getDefaultState(), 3);
        }

        availableColors.removeIf(c -> !floorTiles.containsKey(c));
        floorGenerated = true;
    }

    /**
     * Regenera el suelo con la proporción correcta de tiles seguros.
     *
     * La clave del sistema de dificultad progresiva:
     *   - safeTilesForRound() devuelve cada vez menos tiles seguros
     *   - Mínimo absoluto: 3 tiles del color seguro (siempre jugable)
     *   - El resto del suelo se rellena con los otros colores disponibles
     */
    private void regenerateDynamicFloor(ServerWorld world) {
        BlockPos min = arena.getBoundsMin();
        BlockPos max = arena.getBoundsMax();
        if (min == null || max == null) return;

        int xMin = Math.min(min.getX(), max.getX());
        int xMax = Math.max(min.getX(), max.getX());
        int zMin = Math.min(min.getZ(), max.getZ());
        int zMax = Math.max(min.getZ(), max.getZ());

        int xSize = xMax - xMin + 1;
        int zSize = zMax - zMin + 1;

        int effectiveTile = tileSize;
        while (effectiveTile > 2 && (xSize / effectiveTile < 2 || zSize / effectiveTile < 2)) {
            effectiveTile--;
        }
        if (effectiveTile < 2) effectiveTile = 2;
        this.tileSize = effectiveTile;

        int tilesX     = (int) Math.ceil((double) xSize / effectiveTile);
        int tilesZ     = (int) Math.ceil((double) zSize / effectiveTile);
        int totalTiles = tilesX * tilesZ;

        // ── Calcular tiles seguros para esta ronda ────────────────────────────
        int safeTilesCount = getSafeTilesForRound(round, totalTiles, availableColors.size());

        List<Block> colorPool = new ArrayList<>();
        for (int i = 0; i < safeTilesCount; i++) {
            colorPool.add(safeColor);
        }

        List<Block> otherColors = new ArrayList<>(availableColors);
        otherColors.remove(safeColor);
        if (otherColors.isEmpty()) otherColors.add(safeColor);

        for (int i = safeTilesCount; i < totalTiles; i++) {
            colorPool.add(otherColors.get(random.nextInt(otherColors.size())));
        }

        Collections.shuffle(colorPool, random);

        floorTiles.clear();
        safeTileSet.clear();

        int poolIdx = 0;
        for (int tx = 0; tx < tilesX; tx++) {
            for (int tz = 0; tz < tilesZ; tz++) {
                Block color = (poolIdx < colorPool.size())
                    ? colorPool.get(poolIdx++)
                    : otherColors.get(random.nextInt(otherColors.size()));

                int x0 = xMin + tx * effectiveTile;
                int z0 = zMin + tz * effectiveTile;
                int x1 = Math.min(x0 + effectiveTile - 1, xMax);
                int z1 = Math.min(z0 + effectiveTile - 1, zMax);

                BlockPos tileOrigin = new BlockPos(x0, floorY, z0);
                floorTiles.computeIfAbsent(color, k -> new ArrayList<>()).add(tileOrigin);

                if (color == safeColor) {
                    safeTileSet.add(packXZ(tileOrigin.getX(), tileOrigin.getZ()));
                }

                for (int x = x0; x <= x1; x++)
                    for (int z = z0; z <= z1; z++)
                        world.setBlockState(new BlockPos(x, floorY, z), color.getDefaultState(), 3);
            }
        }
    }

    private void removeAllFloors(ServerWorld world) {
        BlockPos min = arena.getBoundsMin();
        BlockPos max = arena.getBoundsMax();
        if (min == null || max == null) return;

        int xMin = Math.min(min.getX(), max.getX());
        int xMax = Math.max(min.getX(), max.getX());
        int zMin = Math.min(min.getZ(), max.getZ());
        int zMax = Math.max(min.getZ(), max.getZ());

        for (int x = xMin; x <= xMax; x++)
            for (int z = zMin; z <= zMax; z++)
                world.setBlockState(new BlockPos(x, floorY, z), Blocks.AIR.getDefaultState(), 3);
    }

    private void applyProtectionEffects(ServerPlayerEntity player) {
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.RESISTANCE, Integer.MAX_VALUE, 4, false, false, false));
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.SATURATION, Integer.MAX_VALUE, 9, false, false, false));
    }

    private void spawnSafeZoneParticles(ServerWorld world) {
        if (safeColor == null) return;
        List<BlockPos> safeTiles = floorTiles.getOrDefault(safeColor, List.of());
        int shown = 0;
        for (BlockPos tile : safeTiles) {
            double cx = tile.getX() + tileSize / 2.0;
            double cz = tile.getZ() + tileSize / 2.0;
            world.spawnParticles(net.minecraft.particle.ParticleTypes.END_ROD,
                cx, floorY + 1.5, cz, 1, 0, 0.2, 0, 0.01);
            if (++shown >= 20) break;
        }
    }

    private static long packXZ(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }
}
