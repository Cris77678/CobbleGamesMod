package com.cobblegames.arena;

import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Datos de configuración de una arena — v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-ARENA-1: Eliminados métodos duplicados de Color Floor y King of the Hill
 *    que causaban errores de compilación (duplicate method).
 *  - FIX-ARENA-2: isInBounds() ahora ignora Y para permitir jugadores en alturas
 *    distintas dentro del área XZ de la arena (comportamiento más natural).
 *  - FIX-ARENA-3: getWorldKey() valida el formato del worldId antes de llamar
 *    Identifier.of() para evitar InvalidIdentifierException en arenas mal configuradas.
 */
public class Arena {

    private final String id;
    private String displayName;
    private String worldId;
    private BlockPos lobbyPos;
    private final List<BlockPos> spawnPoints    = new ArrayList<>();
    private final List<BlockPos> checkpoints    = new ArrayList<>();
    private final List<BlockPos> boostPositions = new ArrayList<>();

    // ── King of the Hill ─────────────────────────────────────────────────────
    private BlockPos hillCenter;
    private double   hillRadius = 5.0;

    // ── Meta (carreras / Red Light) ───────────────────────────────────────────
    private BlockPos finishLine;

    // ── Límites de arena ──────────────────────────────────────────────────────
    private BlockPos boundsMin;
    private BlockPos boundsMax;

    // ── Puntos de spawn de monedas (Coin Collector) ───────────────────────────
    private final List<BlockPos> coinSpawnPoints = new ArrayList<>();

    // ── Color Floor ────────────────────────────────────────────────────────────
    /** Tamaño de cada tile de color en bloques (por defecto 4). Mínimo 2. */
    private int colorFloorTileSize = 4;
    /**
     * Y del suelo de lana para Color Floor.
     * Si es null se usa boundsMin.getY().
     */
    private Integer colorFloorY = null;

    public Arena(String id) {
        this.id          = id;
        this.displayName = id;
        this.worldId     = "minecraft:overworld";
    }

    // ─── Getters / Setters básicos ────────────────────────────────────────────

    public String getId()          { return id; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String v) { this.displayName = v; }

    /**
     * FIX-ARENA-3: valida el formato antes de construir el Identifier.
     * Si el worldId no tiene el formato "namespace:path" usa overworld como fallback.
     */
    public RegistryKey<World> getWorldKey() {
        String safe = (worldId != null && worldId.contains(":")) ? worldId : "minecraft:overworld";
        return RegistryKey.of(RegistryKeys.WORLD, Identifier.of(safe));
    }
    public String getWorldId()       { return worldId; }
    public void setWorldId(String v) { this.worldId = v; }

    public BlockPos getLobbyPos()        { return lobbyPos != null ? lobbyPos : BlockPos.ORIGIN; }
    public void setLobbyPos(BlockPos v)  { this.lobbyPos = v; }

    // ─── Spawns ───────────────────────────────────────────────────────────────

    public List<BlockPos> getSpawnPoints()  { return Collections.unmodifiableList(spawnPoints); }
    public void addSpawnPoint(BlockPos pos) { spawnPoints.add(pos); }
    public void clearSpawnPoints()          { spawnPoints.clear(); }
    public boolean removeSpawnPoint(int index) {
        if (index < 0 || index >= spawnPoints.size()) return false;
        spawnPoints.remove(index); return true;
    }

    // ─── Checkpoints de vuelta (carrera) ──────────────────────────────────────

    public void addCheckpoint(BlockPos pos)  { checkpoints.add(pos); }
    public List<BlockPos> getCheckpoints()   { return Collections.unmodifiableList(checkpoints); }
    public void clearCheckpoints()           { checkpoints.clear(); }
    public boolean removeCheckpoint(int index) {
        if (index < 0 || index >= checkpoints.size()) return false;
        checkpoints.remove(index); return true;
    }

    // ─── Boost pads (carrera) ─────────────────────────────────────────────────

    public void addBoostPosition(BlockPos pos)  { boostPositions.add(pos); }
    public List<BlockPos> getBoostPositions()   { return Collections.unmodifiableList(boostPositions); }
    public void clearBoostPositions()           { boostPositions.clear(); }
    public boolean removeBoostPosition(int index) {
        if (index < 0 || index >= boostPositions.size()) return false;
        boostPositions.remove(index); return true;
    }

    // ─── Color Floor ─────────────────────────────────────────────────────────

    /** Tamaño de tile de Color Floor en bloques (el suelo se divide en tiles de NxN). Mínimo 2. */
    public int getColorFloorTileSize()       { return Math.max(2, colorFloorTileSize); }
    public void setColorFloorTileSize(int v) { this.colorFloorTileSize = Math.max(2, v); }

    /**
     * Y del suelo de lana. Si no fue definido explícitamente, usa boundsMin.getY().
     * Retorna null si no hay bounds ni floorY definido.
     */
    public Integer getColorFloorY() {
        if (colorFloorY != null) return colorFloorY;
        return boundsMin != null ? boundsMin.getY() : null;
    }
    public void setColorFloorY(int y)  { this.colorFloorY = y; }
    public void clearColorFloorY()     { this.colorFloorY = null; }
    public boolean hasExplicitColorFloorY() { return colorFloorY != null; }

    // ─── King of the Hill ─────────────────────────────────────────────────────

    public BlockPos getHillCenter()       { return hillCenter; }
    public void setHillCenter(BlockPos v) { this.hillCenter = v; }
    public double getHillRadius()         { return hillRadius; }
    public void setHillRadius(double v)   { this.hillRadius = v; }

    /** Verifica si un jugador está en la zona de King of the Hill (solo XZ). */
    public boolean isInHillZone(BlockPos pos) {
        if (hillCenter == null) return false;
        double dx = pos.getX() - hillCenter.getX();
        double dz = pos.getZ() - hillCenter.getZ();
        return Math.sqrt(dx * dx + dz * dz) <= hillRadius;
    }

    // ─── Meta ─────────────────────────────────────────────────────────────────

    public BlockPos getFinishLine()       { return finishLine; }
    public void setFinishLine(BlockPos v) { this.finishLine = v; }

    // ─── Límites (bounds) ─────────────────────────────────────────────────────

    public BlockPos getBoundsMin()       { return boundsMin; }
    public void setBoundsMin(BlockPos v) { this.boundsMin = v; }
    public BlockPos getBoundsMax()       { return boundsMax; }
    public void setBoundsMax(BlockPos v) { this.boundsMax = v; }

    /**
     * Establece ambos extremos a la vez, normalizando automáticamente
     * para que min siempre tenga las coordenadas menores.
     */
    public void setBounds(BlockPos a, BlockPos b) {
        this.boundsMin = new BlockPos(
            Math.min(a.getX(), b.getX()),
            Math.min(a.getY(), b.getY()),
            Math.min(a.getZ(), b.getZ()));
        this.boundsMax = new BlockPos(
            Math.max(a.getX(), b.getX()),
            Math.max(a.getY(), b.getY()),
            Math.max(a.getZ(), b.getZ()));
    }

    /** true si los bounds están configurados. */
    public boolean hasBounds() { return boundsMin != null && boundsMax != null; }

    /** Elimina los bounds completamente. */
    public void clearBounds() { this.boundsMin = null; this.boundsMax = null; }

    /**
     * FIX-ARENA-2: true si la posición XZ está dentro de los límites.
     * La coordenada Y no se verifica para permitir jugadores a distintas alturas.
     * Si no hay bounds, devuelve true.
     */
    public boolean isInBounds(BlockPos pos) {
        if (!hasBounds()) return true;
        return pos.getX() >= boundsMin.getX() && pos.getX() <= boundsMax.getX()
            && pos.getZ() >= boundsMin.getZ() && pos.getZ() <= boundsMax.getZ();
    }

    /** Tamaño en bloques de la arena en cada eje (0 si no hay bounds). */
    public int boundsWidth()  { return hasBounds() ? boundsMax.getX() - boundsMin.getX() + 1 : 0; }
    public int boundsHeight() { return hasBounds() ? boundsMax.getY() - boundsMin.getY() + 1 : 0; }
    public int boundsDepth()  { return hasBounds() ? boundsMax.getZ() - boundsMin.getZ() + 1 : 0; }

    /**
     * FIX-ARENA-4: Alias de isInBounds() para compatibilidad con código que llama arena.contains().
     * Verifica si una posición está dentro de los límites (XZ) de la arena.
     */
    public boolean contains(BlockPos pos) { return isInBounds(pos); }

    // ─── Monedas ──────────────────────────────────────────────────────────────

    public List<BlockPos> getCoinSpawnPoints()  { return Collections.unmodifiableList(coinSpawnPoints); }
    public void addCoinSpawnPoint(BlockPos pos) { coinSpawnPoints.add(pos); }
    public void clearCoinSpawnPoints()          { coinSpawnPoints.clear(); }
    public boolean removeCoinSpawnPoint(int index) {
        if (index < 0 || index >= coinSpawnPoints.size()) return false;
        coinSpawnPoints.remove(index); return true;
    }
}
