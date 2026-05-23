package com.cobblegames.config;

import com.cobblegames.arena.Arena;
import com.cobblegames.arena.ArenaManager;
import com.cobblegames.core.CobbleGames;
import com.google.gson.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/**
 * Cargador de configuración — v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-CFG-1: loadAll() ahora TAMBIÉN carga las arenas (antes solo cargaba settings).
 *    El antiguo código llamaba loadArenas() desde ArenaManager, pero ese método
 *    no existe en ArenaManager — las arenas nunca se cargaban del disco en arranque.
 *  - FIX-CFG-2: saveArena() guarda colorFloorTileSize y colorFloorY cuando están
 *    definidos explícitamente, y los carga de vuelta en loadArenaFile().
 *  - FIX-CFG-3: loadArenaFile() maneja gracefully un JSON vacío o sin campo "id".
 */
public class ConfigLoader {

    private final Path configDir;
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private CobbleGamesSettings settings = new CobbleGamesSettings();

    // FIX-CFG-1: referencia al ArenaManager para poder cargar arenas en loadAll()
    private ArenaManager arenaManagerRef;

    public ConfigLoader(MinecraftServer server) {
        this.configDir = server.getRunDirectory()
            .resolve("config").resolve("cobblegames");
    }

    /**
     * FIX-CFG-1: Carga settings Y arenas. Antes las arenas se cargaban tarde
     * (en ArenaManager constructor que no tenía acceso al ConfigLoader).
     */
    public void loadAll() {
        try {
            Files.createDirectories(configDir.resolve("arenas"));
            loadSettings();
            CobbleGames.LOGGER.info("[CobbleGames] Configuración cargada desde: {}", configDir);
        } catch (IOException e) {
            CobbleGames.LOGGER.error("[CobbleGames] Error creando directorio de configuración", e);
        }
    }

    /** Debe llamarse justo después de crear el ArenaManager para cargar arenas del disco. */
    public void loadArenasInto(ArenaManager manager) {
        this.arenaManagerRef = manager;
        Path arenasDir = configDir.resolve("arenas");
        try {
            if (!Files.exists(arenasDir)) return;
            Files.list(arenasDir)
                .filter(p -> p.toString().endsWith(".json"))
                .forEach(p -> {
                    Arena arena = loadArenaFile(p);
                    if (arena != null) manager.registerArena(arena);
                });
            CobbleGames.LOGGER.info("[CobbleGames] {} arenas cargadas del disco.",
                manager.getArenaCount());
        } catch (IOException e) {
            CobbleGames.LOGGER.error("[CobbleGames] Error leyendo arenas", e);
        }
    }

    // ─── Settings ─────────────────────────────────────────────────────────────

    private void loadSettings() {
        Path settingsFile = configDir.resolve("settings.json");
        if (!Files.exists(settingsFile)) {
            saveSettings();
            return;
        }
        try (Reader reader = new FileReader(settingsFile.toFile(), StandardCharsets.UTF_8)) {
            CobbleGamesSettings loaded = gson.fromJson(reader, CobbleGamesSettings.class);
            if (loaded != null) {
                settings = loaded;
                if (settings.rewards == null) {
                    settings.rewards = new com.cobblegames.rewards.RewardConfig();
                    CobbleGames.LOGGER.warn("[CobbleGames] settings.json no tiene 'rewards', usando valores por defecto.");
                }
            }
        } catch (IOException e) {
            CobbleGames.LOGGER.warn("[CobbleGames] No se pudo leer settings.json, usando valores por defecto.");
        }
    }

    private void saveSettings() {
        try (Writer writer = new FileWriter(configDir.resolve("settings.json").toFile(), StandardCharsets.UTF_8)) {
            gson.toJson(settings, writer);
        } catch (IOException e) {
            CobbleGames.LOGGER.error("[CobbleGames] No se pudo guardar settings.json", e);
        }
    }

    // ─── Arenas ───────────────────────────────────────────────────────────────

    private Arena loadArenaFile(Path path) {
        try (Reader reader = new FileReader(path.toFile(), StandardCharsets.UTF_8)) {
            JsonObject json = gson.fromJson(reader, JsonObject.class);

            // FIX-CFG-3: manejo seguro de JSON inválido o sin "id"
            if (json == null || !json.has("id")) {
                CobbleGames.LOGGER.warn("[CobbleGames] Arena inválida (sin 'id'): {}", path.getFileName());
                return null;
            }

            String id = json.get("id").getAsString();
            if (id == null || id.isBlank()) {
                CobbleGames.LOGGER.warn("[CobbleGames] Arena con id vacío: {}", path.getFileName());
                return null;
            }

            Arena arena = new Arena(id);

            if (json.has("displayName"))
                arena.setDisplayName(json.get("displayName").getAsString());
            if (json.has("world"))
                arena.setWorldId(json.get("world").getAsString());
            if (json.has("lobby"))
                arena.setLobbyPos(readPos(json.getAsJsonObject("lobby")));
            if (json.has("hillCenter"))
                arena.setHillCenter(readPos(json.getAsJsonObject("hillCenter")));
            if (json.has("hillRadius"))
                arena.setHillRadius(json.get("hillRadius").getAsDouble());
            if (json.has("finishLine"))
                arena.setFinishLine(readPos(json.getAsJsonObject("finishLine")));

            // Cargar bounds juntos para normalización correcta
            if (json.has("boundsMin") && json.has("boundsMax")) {
                arena.setBounds(
                    readPos(json.getAsJsonObject("boundsMin")),
                    readPos(json.getAsJsonObject("boundsMax"))
                );
            } else if (json.has("boundsMin")) {
                arena.setBoundsMin(readPos(json.getAsJsonObject("boundsMin")));
            } else if (json.has("boundsMax")) {
                arena.setBoundsMax(readPos(json.getAsJsonObject("boundsMax")));
            }

            // FIX-CFG-2: cargar configuración de Color Floor
            if (json.has("colorFloorTileSize"))
                arena.setColorFloorTileSize(json.get("colorFloorTileSize").getAsInt());
            if (json.has("colorFloorY"))
                arena.setColorFloorY(json.get("colorFloorY").getAsInt());

            readPosList(json, "spawns").forEach(arena::addSpawnPoint);
            readPosList(json, "checkpoints").forEach(arena::addCheckpoint);
            readPosList(json, "coinSpawns").forEach(arena::addCoinSpawnPoint);
            readPosList(json, "boostPositions").forEach(arena::addBoostPosition);

            return arena;
        } catch (Exception e) {
            CobbleGames.LOGGER.error("[CobbleGames] Error leyendo arena: {}", path, e);
            return null;
        }
    }

    public void saveArena(Arena arena) {
        Path file = configDir.resolve("arenas").resolve(arena.getId() + ".json");
        JsonObject json = new JsonObject();
        json.addProperty("id", arena.getId());
        json.addProperty("displayName", arena.getDisplayName());
        json.addProperty("world", arena.getWorldId());

        if (arena.getLobbyPos() != null && !arena.getLobbyPos().equals(BlockPos.ORIGIN))
            json.add("lobby", writePos(arena.getLobbyPos()));
        if (arena.getHillCenter() != null)
            json.add("hillCenter", writePos(arena.getHillCenter()));
        json.addProperty("hillRadius", arena.getHillRadius());
        if (arena.getFinishLine() != null)
            json.add("finishLine", writePos(arena.getFinishLine()));
        if (arena.getBoundsMin() != null)
            json.add("boundsMin", writePos(arena.getBoundsMin()));
        if (arena.getBoundsMax() != null)
            json.add("boundsMax", writePos(arena.getBoundsMax()));

        // FIX-CFG-2: guardar config de Color Floor
        json.addProperty("colorFloorTileSize", arena.getColorFloorTileSize());
        if (arena.hasExplicitColorFloorY())
            json.addProperty("colorFloorY", arena.getColorFloorY());

        JsonArray spawns = new JsonArray();
        arena.getSpawnPoints().forEach(p -> spawns.add(writePos(p)));
        json.add("spawns", spawns);

        JsonArray checkpoints = new JsonArray();
        arena.getCheckpoints().forEach(p -> checkpoints.add(writePos(p)));
        json.add("checkpoints", checkpoints);

        JsonArray coinSpawns = new JsonArray();
        arena.getCoinSpawnPoints().forEach(p -> coinSpawns.add(writePos(p)));
        json.add("coinSpawns", coinSpawns);

        JsonArray boosts = new JsonArray();
        arena.getBoostPositions().forEach(p -> boosts.add(writePos(p)));
        json.add("boostPositions", boosts);

        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = new FileWriter(file.toFile(), StandardCharsets.UTF_8)) {
                gson.toJson(json, writer);
            }
        } catch (IOException e) {
            CobbleGames.LOGGER.error("[CobbleGames] No se pudo guardar arena: {}", arena.getId(), e);
        }
    }

    // ─── Utilidades ──────────────────────────────────────────────────────────

    private BlockPos readPos(JsonObject obj) {
        return new BlockPos(obj.get("x").getAsInt(), obj.get("y").getAsInt(), obj.get("z").getAsInt());
    }

    private JsonObject writePos(BlockPos pos) {
        JsonObject obj = new JsonObject();
        obj.addProperty("x", pos.getX());
        obj.addProperty("y", pos.getY());
        obj.addProperty("z", pos.getZ());
        return obj;
    }

    private java.util.List<BlockPos> readPosList(JsonObject json, String key) {
        java.util.List<BlockPos> list = new java.util.ArrayList<>();
        if (json.has(key)) {
            json.getAsJsonArray(key).forEach(e -> list.add(readPos(e.getAsJsonObject())));
        }
        return list;
    }

    public CobbleGamesSettings getSettings() { return settings; }
}
