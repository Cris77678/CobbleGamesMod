package com.cobblegames.minigame;

import com.cobblegames.announce.AnnouncementSystem;
import com.cobblegames.announce.GameBossBar;
import com.cobblegames.arena.Arena;
import com.cobblegames.config.CobbleGamesSettings;
import com.cobblegames.core.CobbleGames;
import com.sic.music.MusicManager;
import com.sic.music.MinigameSounds;
import com.cobblegames.rewards.RewardSystem;
import net.minecraft.entity.boss.BossBar;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.GameMode;

import java.util.*;

/**
 * Base de todos los minijuegos — v2.5 (Con Anti-Fly Global)
 */
public abstract class AbstractMinigame implements Minigame {

    private static final int TICKS_PER_SECOND = 20;
    private static final int VICTORY_DISPLAY_TICKS = 60; // 3 segundos

    protected final Arena arena;
    protected final List<UUID> players          = new ArrayList<>();
    protected final Set<UUID>  eliminatedPlayers = new HashSet<>();
    protected GameState state    = GameState.WAITING;
    protected int       gameTick = 0;

    private int     countdownTicks;
    private int     endingTicks;
    private boolean fullyEnded = false;

    private int victoryDisplayTicks = 0;

    // Inventario / estado del jugador
    private final Map<UUID, NbtList>  savedInventories = new HashMap<>();
    private final Map<UUID, Integer>  savedExpLevels   = new HashMap<>();
    private final Map<UUID, Float>    savedExpProgress = new HashMap<>();
    private final Map<UUID, GameMode> savedGameModes   = new HashMap<>();
    private final Map<UUID, Float>    savedHealth      = new HashMap<>();
    private final Map<UUID, Integer>  savedFoodLevel   = new HashMap<>();
    private final Map<UUID, Float>    savedSaturation  = new HashMap<>();

    private GameBossBar bossBar;
    protected RewardSystem rewardSystem;

    // ── Música ────────────────────────────────────────────────────────────────
    private MusicManager gameMusic;

    private final MusicManager countdownMusic =
        new MusicManager(MinigameSounds.MUSIC_COUNTDOWN, MusicManager.AUTO_DETECT, 0.65f);

    private final MusicManager victoryMusic =
        new MusicManager(MinigameSounds.MUSIC_VICTORY, MusicManager.AUTO_DETECT, 0.8f);

    private enum MusicPhase { NONE, PLAYING_GAME, PLAYING_VICTORY }
    private MusicPhase musicPhase = MusicPhase.NONE;

    // Lista cacheada para ticks (evita new ArrayList<>() cada tick)
    private List<UUID> playersSnapshot = new ArrayList<>();

    // ─── Constructor ──────────────────────────────────────────────────────────

    protected AbstractMinigame(Arena arena) {
        this.arena = arena;
        CobbleGamesSettings s = CobbleGames.getInstance().getConfigLoader().getSettings();
        this.countdownTicks = s.countdownSeconds * TICKS_PER_SECOND;
        this.endingTicks    = s.returnToLobbyDelaySeconds * TICKS_PER_SECOND;
        this.rewardSystem   = new RewardSystem(s.rewards);
    }

    protected final void setMusic(SoundEvent sound, int trackDurationTicks) {
        this.gameMusic = new MusicManager(sound, trackDurationTicks);
    }

    // ─── Getters ──────────────────────────────────────────────────────────────

    public boolean isFullyEnded()            { return fullyEnded; }
    @Override public Arena getArena()        { return arena; }
    @Override public GameState getState()    { return state; }
    @Override public List<UUID> getPlayers() { return Collections.unmodifiableList(players); }

    // ─── Validación ───────────────────────────────────────────────────────────

    protected void validate(ValidationResult result) {
        if (arena.getLobbyPos() == null || arena.getLobbyPos().equals(BlockPos.ORIGIN))
            result.addError("Lobby pos no configurada.");
        if (arena.getSpawnPoints().isEmpty())
            result.addError("Sin puntos de spawn.");
    }

    // ─── Join / Leave ─────────────────────────────────────────────────────────

    @Override
    public boolean onPlayerJoin(ServerPlayerEntity player) {
        if (state != GameState.WAITING && state != GameState.STARTING) {
            player.sendMessage(Text.literal("§cLa partida ya está en curso."), false);
            return false;
        }
        if (players.size() >= getMaxPlayers()) {
            player.sendMessage(Text.literal("§cLa partida está llena."), false);
            return false;
        }
        players.add(player.getUuid());
        playersSnapshot = new ArrayList<>(players);

        if (bossBar != null) bossBar.addPlayer(player);
        if (state == GameState.STARTING) {
            countdownMusic.startFor(player);
            BlockPos lobby = arena.getLobbyPos();
            var world = CobbleGames.getServer().getWorld(arena.getWorldKey());
            if (world == null) world = CobbleGames.getServer().getOverworld();
            if (world != null)
                player.teleport(world, lobby.getX() + 0.5, lobby.getY(), lobby.getZ() + 0.5, 0f, 0f);
        }

        AnnouncementSystem.announce(CobbleGames.getServer(), players,
            "§a" + player.getName().getString() + " §7se unió. ("
            + players.size() + "/" + getMaxPlayers() + ")");

        if (players.size() >= getMinPlayers() && state == GameState.WAITING)
            startCountdown(CobbleGames.getServer());
        return true;
    }

    @Override
    public void onPlayerLeave(ServerPlayerEntity player) {
        UUID uuid = player.getUuid();
        players.remove(uuid);
        eliminatedPlayers.remove(uuid);
        playersSnapshot = new ArrayList<>(players);
        cleanupPlayer(player);

        if (state == GameState.STARTING) {
            if (players.size() < getMinPlayers()) cancelCountdown(CobbleGames.getServer());
        } else if (state == GameState.INGAME) {
            List<ServerPlayerEntity> stillActive = getActivePlayers(CobbleGames.getServer());
            if (stillActive.size() < getMinPlayers())
                onEnd(CobbleGames.getServer(), EndReason.NOT_ENOUGH_PLAYERS);
        }
    }

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    @Override
    public final void onStart(MinecraftServer server) {
        ValidationResult v = new ValidationResult();
        validate(v);
        if (!v.isValid()) {
            AnnouncementSystem.announce(server, players, v.formatErrors(getDisplayName()));
            state = GameState.ENDING;
            returnPlayersToLobby(server);
            return;
        }
        if (server.getWorld(arena.getWorldKey()) == null) {
            AnnouncementSystem.announce(server, players,
                "§c[" + getDisplayName() + "] Error: el mundo '" + arena.getWorldId() + "' no está cargado.");
            state = GameState.ENDING;
            returnPlayersToLobby(server);
            return;
        }

        countdownMusic.stopWithFade(server, new ArrayList<>(players));

        state    = GameState.INGAME;
        gameTick = 0;
        fullyEnded          = false;
        musicPhase          = MusicPhase.NONE;
        victoryDisplayTicks = 0;

        initBossBar(server);

        List<BlockPos> spawns   = arena.getSpawnPoints();
        List<UUID>     snapshot = new ArrayList<>(players);
        for (int i = 0; i < snapshot.size(); i++) {
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(snapshot.get(i));
            if (player == null) continue;
            savePlayerState(player);
            preparePlayer(player);
            BlockPos spawn = spawns.isEmpty() ? arena.getLobbyPos() : spawns.get(i % spawns.size());
            player.teleport(server.getWorld(arena.getWorldKey()),
                spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, 0f, 0f);
        }

        AnnouncementSystem.announceTitle(server, players, "§a¡INICIO!", "§e" + getDisplayName());

        if (gameMusic != null) {
            gameMusic.start(server, players);
            musicPhase = MusicPhase.PLAYING_GAME;
        }
        onGameStart(server);
    }

    @Override
    public final void onTick(MinecraftServer server) {
        switch (state) {
            case STARTING -> tickCountdown(server);
            case INGAME   -> {
                gameTick++;
                if (gameMusic != null) gameMusic.tick(server, playersSnapshot);
                onGameTick(server);
                updateBossBarIngame(server);
            }
            case ENDING -> tickEnding(server);
            default -> {}
        }
    }

    @Override
    public final void onEnd(MinecraftServer server, EndReason reason) {
        if (state == GameState.ENDING || fullyEnded) return;
        state = GameState.ENDING;

        CobbleGamesSettings s = CobbleGames.getInstance().getConfigLoader().getSettings();
        this.endingTicks = s.returnToLobbyDelaySeconds * TICKS_PER_SECOND;

        if (bossBar != null) {
            bossBar.setTitle("§7Terminando partida...");
            bossBar.setProgress(0f);
            bossBar.setColor(BossBar.Color.WHITE);
        }

        if (gameMusic != null) gameMusic.stop(server, new ArrayList<>(players));

        if (reason == EndReason.WINNER_FOUND || reason == EndReason.TIME_OVER) {
            victoryMusic.start(server, players);
            musicPhase = MusicPhase.PLAYING_VICTORY;
            victoryDisplayTicks = VICTORY_DISPLAY_TICKS;
        } else {
            musicPhase = MusicPhase.NONE;
        }

        onGameEnd(server, reason);
    }

    // ─── Tick de ENDING ──────────────────────────────────────────────────────

    private void tickEnding(MinecraftServer server) {
        if (musicPhase == MusicPhase.PLAYING_VICTORY) {
            victoryMusic.tick(server, playersSnapshot);
            victoryDisplayTicks--;
            if (victoryDisplayTicks <= 0) {
                victoryMusic.stop(server, playersSnapshot);
                musicPhase = MusicPhase.NONE;
            }
        }

        endingTicks--;
        if (endingTicks <= 0) {
            if (gameMusic != null) gameMusic.stop(server, playersSnapshot);
            victoryMusic.stop(server, playersSnapshot);
            returnPlayersToLobby(server);
        }
    }

    // ─── Métodos abstractos ───────────────────────────────────────────────────

    protected abstract void onGameStart(MinecraftServer server);
    protected abstract void onGameTick(MinecraftServer server);
    protected abstract void onGameEnd(MinecraftServer server, EndReason reason);

    protected String getBossBarTitle(MinecraftServer server) { return "§e" + getDisplayName(); }
    protected float  getBossBarProgress(MinecraftServer server) { return -1f; }
    protected String getBossBarColorKey(MinecraftServer server) { return "yellow"; }

    // ─── BossBar ──────────────────────────────────────────────────────────────

    private void initBossBar(MinecraftServer server) {
        if (bossBar != null) bossBar.destroy();
        bossBar = new GameBossBar("§e" + getDisplayName(), BossBar.Color.YELLOW, BossBar.Style.PROGRESS);
        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) bossBar.addPlayer(p);
        }
    }

    private void updateBossBarIngame(MinecraftServer server) {
        if (bossBar == null || gameTick % 20 != 0) return;
        bossBar.setTitle(getBossBarTitle(server));
        float p = getBossBarProgress(server);
        if (p >= 0) bossBar.setProgress(p);
        String colorKey = getBossBarColorKey(server);
        net.minecraft.entity.boss.BossBar.Color color = switch (colorKey) {
            case "green"  -> net.minecraft.entity.boss.BossBar.Color.GREEN;
            case "red"    -> net.minecraft.entity.boss.BossBar.Color.RED;
            case "blue"   -> net.minecraft.entity.boss.BossBar.Color.BLUE;
            case "purple" -> net.minecraft.entity.boss.BossBar.Color.PURPLE;
            case "white"  -> net.minecraft.entity.boss.BossBar.Color.WHITE;
            case "pink"   -> net.minecraft.entity.boss.BossBar.Color.PINK;
            default       -> net.minecraft.entity.boss.BossBar.Color.YELLOW;
        };
        bossBar.setColor(color);
    }

    // ─── Countdown ────────────────────────────────────────────────────────────

    private void startCountdown(MinecraftServer server) {
        state = GameState.STARTING;
        CobbleGamesSettings s = CobbleGames.getInstance().getConfigLoader().getSettings();
        countdownTicks = s.countdownSeconds * TICKS_PER_SECOND;

        if (bossBar != null) bossBar.destroy();
        bossBar = new GameBossBar("§eEsperando...", BossBar.Color.GREEN, BossBar.Style.PROGRESS);
        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) bossBar.addPlayer(p);
        }

        countdownMusic.start(server, players);
        AnnouncementSystem.announceTitle(server, players,
            "§eInicia en §c" + s.countdownSeconds + "s", "§7¡Prepárate!");
    }

    private void cancelCountdown(MinecraftServer server) {
        state = GameState.WAITING;
        countdownMusic.stopWithFade(server, new ArrayList<>(players));
        if (bossBar != null) { bossBar.destroy(); bossBar = null; }
        AnnouncementSystem.announce(server, players,
            "§c¡Cancelado! Faltan jugadores (" + getMinPlayers() + " mínimo).");
    }

    private void tickCountdown(MinecraftServer server) {
        countdownMusic.tick(server, playersSnapshot);

        countdownTicks--;
        CobbleGamesSettings s = CobbleGames.getInstance().getConfigLoader().getSettings();
        int total    = s.countdownSeconds * TICKS_PER_SECOND;
        float progress = (float) countdownTicks / total;

        if (bossBar != null) {
            int sec = countdownTicks / TICKS_PER_SECOND;
            bossBar.setTitle("§eIniciando §c" + sec + "s §7| §f" + players.size() + "/" + getMaxPlayers());
            bossBar.setProgress(Math.max(0f, progress));
        }

        int secsLeft = countdownTicks / TICKS_PER_SECOND;
        if (countdownTicks % TICKS_PER_SECOND == 0 && secsLeft > 0 && secsLeft <= 5)
            AnnouncementSystem.announceActionBar(server, players, "§eInicia en §c" + secsLeft + "s");

        if (countdownTicks <= 0) onStart(server);
    }

    // ─── Limpieza y Preparación del Jugador ───────────────────────────────────

    private void cleanupPlayer(ServerPlayerEntity player) {
        // FIX-ABSTRACT-1: recall de Pokémon al salir/eliminarse para evitar entidades huérfanas
        recallPlayerPokemon(player);

        if (bossBar != null) bossBar.removePlayer(player);
        if (gameMusic != null) gameMusic.stopFor(player);
        countdownMusic.stopFor(player);
        victoryMusic.stopFor(player);
        player.clearStatusEffects();
        restorePlayerState(player);
    }

    private void savePlayerState(ServerPlayerEntity player) {
        UUID uuid = player.getUuid();
        NbtList inv = new NbtList();
        player.getInventory().writeNbt(inv);
        savedInventories.put(uuid, inv);
        savedExpLevels.put(uuid, player.experienceLevel);
        savedExpProgress.put(uuid, player.experienceProgress);
        savedGameModes.put(uuid, player.interactionManager.getGameMode());
        savedHealth.put(uuid, player.getHealth());
        savedFoodLevel.put(uuid, player.getHungerManager().getFoodLevel());
        savedSaturation.put(uuid, player.getHungerManager().getSaturationLevel());
    }

    /**
     * FIX-ABSTRACT-1 (v2.5): Fuerza el recall de todos los Pokémon del jugador
     * usando la API de Cobblemon para evitar que queden como entidades huérfanas
     * al teletransportar/cambiar de modo de juego.
     * Si Cobblemon no está presente el try-catch absorbe el error silenciosamente.
     */
    private void recallPlayerPokemon(ServerPlayerEntity player) {
        try {
            com.cobblemon.mod.common.api.storage.party.PlayerPartyStore party =
                com.cobblemon.mod.common.Cobblemon.INSTANCE.getStorage()
                    .getParty(player);
            if (party == null) return;
            // FIX: usar acceso por índice en lugar de for-each para evitar
            // dependencia de kotlin.jvm.internal.markers.KMappedMarker en tiempo
            // de compilación (PlayerPartyStore implementa Iterable<Pokemon> via Kotlin).
            int slots = party.size();
            for (int i = 0; i < slots; i++) {
                com.cobblemon.mod.common.pokemon.Pokemon pokemon = party.get(i);
                if (pokemon == null) continue;
                com.cobblemon.mod.common.entity.pokemon.PokemonEntity entity = pokemon.getEntity();
                if (entity != null && !entity.isRemoved()) {
                    pokemon.recall();
                }
            }
        } catch (Throwable ignored) {
            // Cobblemon no está en el classpath o versión incompatible — se ignora sin crash
        }
    }

    private void preparePlayer(ServerPlayerEntity player) {
        // FIX-ABSTRACT-1: recall de Pokémon ANTES de limpiar/teleportar
        // Evita que los Pokémon sacados queden como entidades fantasma en la arena
        recallPlayerPokemon(player);

        player.getInventory().clear();
        player.setExperienceLevel(0);
        player.setExperiencePoints(0);
        player.setHealth(20.0f);
        player.getHungerManager().setFoodLevel(20);
        player.getHungerManager().setSaturationLevel(5.0f);
        player.clearStatusEffects();
        player.changeGameMode(GameMode.ADVENTURE);

        // --- SISTEMA ANTI-FLY GLOBAL ---
        if (player.getAbilities().allowFlying || player.getAbilities().flying) {
            player.getAbilities().allowFlying = false;
            player.getAbilities().flying = false;
            player.sendAbilitiesUpdate(); // Sincroniza con el cliente
        }
    }

    private void restorePlayerState(ServerPlayerEntity player) {
        UUID uuid = player.getUuid();
        player.clearStatusEffects();
        if (savedInventories.containsKey(uuid)) {
            player.getInventory().clear();
            player.getInventory().readNbt(savedInventories.remove(uuid));
            player.experienceLevel    = savedExpLevels.remove(uuid);
            player.experienceProgress = savedExpProgress.remove(uuid);
            GameMode gm = savedGameModes.remove(uuid);
            player.changeGameMode(gm != null ? gm : GameMode.SURVIVAL);
            float hp = savedHealth.getOrDefault(uuid, 20f);
            savedHealth.remove(uuid);
            player.setHealth(Math.max(1f, hp));
            int food = savedFoodLevel.getOrDefault(uuid, 20);
            savedFoodLevel.remove(uuid);
            player.getHungerManager().setFoodLevel(food);
            float sat = savedSaturation.getOrDefault(uuid, 5f);
            savedSaturation.remove(uuid);
            player.getHungerManager().setSaturationLevel(sat);
        }
    }

    // ─── Vuelta al lobby ──────────────────────────────────────────────────────

    public void returnPlayersToLobby(MinecraftServer server) {
        if (fullyEnded) return;
        fullyEnded = true;
        BlockPos lobby = arena.getLobbyPos();
        List<UUID> snapshot = new ArrayList<>(players);
        for (UUID uuid : snapshot) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p == null) continue;
            cleanupPlayer(p);
            var world = server.getWorld(arena.getWorldKey());
            if (world == null) world = server.getOverworld();
            if (world != null)
                p.teleport(world, lobby.getX() + 0.5, lobby.getY(), lobby.getZ() + 0.5, 0f, 0f);
        }
        if (bossBar != null) { bossBar.destroy(); bossBar = null; }
    }

    // ─── Utilidades ───────────────────────────────────────────────────────────

    protected List<ServerPlayerEntity> getActivePlayers(MinecraftServer server) {
        List<ServerPlayerEntity> active = new ArrayList<>();
        for (UUID uuid : players) {
            if (eliminatedPlayers.contains(uuid)) continue;
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) active.add(p);
        }
        return active;
    }

    protected void eliminatePlayer(MinecraftServer server, ServerPlayerEntity player, String message) {
        eliminatedPlayers.add(player.getUuid());
        AnnouncementSystem.announceTo(player, message);
        AnnouncementSystem.announce(server, players,
            "§c" + player.getName().getString() + " §7fue eliminado.");
        // FIX-ABSTRACT-2 (v2.5): recall de Pokémon al ser eliminado.
        // Si no se hace aquí, el Pokémon queda como entidad activa en el mundo
        // mientras el jugador está en modo SPECTATOR — es el bug de "duplicación".
        recallPlayerPokemon(player);
        player.changeGameMode(GameMode.SPECTATOR);

        int remaining = getActivePlayers(server).size();
        AnnouncementSystem.announceActionBarTo(player,
            "§7[ESPECTADOR] §fQuedan §e" + remaining + " §fjugadores activos");

        if (state == GameState.INGAME) {
            List<ServerPlayerEntity> active = getActivePlayers(server);
            if (active.size() <= 1)
                onEnd(server, active.isEmpty() ? EndReason.TIME_OVER : EndReason.WINNER_FOUND);
        }
    }

    protected GameBossBar getBossBar() { return bossBar; }
}
