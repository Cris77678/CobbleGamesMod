package com.cobblegames.core;

import com.cobblegames.arena.Arena;
import com.cobblegames.arena.ArenaManager;
import com.cobblegames.command.CommandHandler;
import com.cobblegames.config.ConfigLoader;
import com.cobblegames.minigame.GameManager;
import com.cobblegames.minigame.Minigame;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.item.Items;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.ActionResult;
import net.minecraft.util.TypedActionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Punto de entrada del mod CobbleGames — v2.4
 *
 * CORRECCIONES v2.4:
 *  - FIX-CORE-6: Agregado evento global para el Doble Salto con Pluma (Color Floor).
 *  - FIX-CORE-7: Agregado evento global Anti-Spawn para Mobs Vanilla y Cobblemon dentro de arenas.
 */
public class CobbleGames implements ModInitializer {

    public static final String MOD_ID = "cobblegames";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static CobbleGames instance;
    private static MinecraftServer server;

    private ConfigLoader configLoader;
    private ArenaManager arenaManager;
    private GameManager  gameManager;

    @Override
    public void onInitialize() {
        instance = this;
        LOGGER.info("[CobbleGames] ▶ Inicializando CobbleGames v2.4...");

        // ── Ciclo de vida del servidor ───────────────────────────────────────
        ServerLifecycleEvents.SERVER_STARTED.register(this::onServerStart);
        ServerLifecycleEvents.SERVER_STOPPING.register(this::onServerStop);
        ServerTickEvents.END_SERVER_TICK.register(this::onServerTick);

        // ── Desconexión de jugadores ─────────────────────────────────────────
        ServerPlayConnectionEvents.DISCONNECT.register((handler, srv) -> {
            if (gameManager == null) return;
            ServerPlayerEntity player = handler.getPlayer();
            if (player == null) return;
            // Salir del juego primero (notifica onPlayerLeave) luego limpiar mapa
            gameManager.leaveGame(player);
            gameManager.onPlayerDisconnect(player.getUuid());
        });

        // ── Muertes redirigidas al juego activo ──────────────────────────────
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (gameManager == null) return;
            if (!(entity instanceof ServerPlayerEntity player)) return;
            Minigame game = gameManager.getPlayerGame(player);
            if (game != null) game.onPlayerDeath(player);
        });

        // ── Control de PvP ──────────────────────────────────────────────────
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (world.isClient()) return ActionResult.PASS;
            if (!(player instanceof ServerPlayerEntity attacker)) return ActionResult.PASS;
            if (!(entity instanceof ServerPlayerEntity victim))   return ActionResult.PASS;
            if (gameManager == null) return ActionResult.PASS;

            Minigame gameA = gameManager.getPlayerGame(attacker);
            Minigame gameB = gameManager.getPlayerGame(victim);

            // Distintos juegos o sin juego → bloquear completamente
            if (gameA == null || gameA != gameB) return ActionResult.FAIL;

            return switch (gameA.getId()) {
                case "survival_arena"              -> ActionResult.PASS; // PvP completo
                case "color_floor", "king_of_hill" -> ActionResult.FAIL; // solo knockback
                default                            -> ActionResult.FAIL; // sin PvP
            };
        });

        // ── EVENTOS NUEVOS: Pluma de Doble Salto y Anti-Spawn ────────────────
        
        // 1. Pluma para Doble Salto (Color Floor)
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (!world.isClient() && player.getStackInHand(hand).isOf(Items.FEATHER)) {
                if (gameManager != null) {
                    Minigame game = gameManager.getPlayerGame((net.minecraft.server.network.ServerPlayerEntity) player);
                    
                    // Verificamos si el jugador está en el juego "color_floor"
                    if (game != null && game.getId().equals("color_floor")) {
                        net.minecraft.util.math.Vec3d vel = player.getVelocity();
                        player.setVelocity(vel.x, 0.65, vel.z); // Impulso hacia arriba
                        player.velocityModified = true;
                        
                        // Sonido y cooldown visual
                        player.playSound(net.minecraft.sound.SoundEvents.ENTITY_BAT_TAKEOFF, 1.0F, 1.0F);
                        player.getItemCooldownManager().set(Items.FEATHER, 160); // 8 Segundos de cooldown
                    }
                }
            }
            return TypedActionResult.pass(net.minecraft.item.ItemStack.EMPTY);
        });

        // 2. Anti-Spawn de Mobs/Cobblemon en Arenas con juego ACTIVO
        // FIX-CORE-7 (v2.5): arena.contains() ahora existe (alias de isInBounds).
        // FIX-CORE-8 (v2.5): el anti-spawn solo elimina entidades cuando hay una
        //   partida ACTIVA (STARTING o INGAME) en esa arena. Fuera de partidas los
        //   mobs del mundo no se ven afectados.
        //   CAUSA DEL BUG: antes siempre se llamaba arena.contains() que NO EXISTÍA
        //   → NullPointerException/NoSuchMethod silencioso → anti-spawn nunca actuaba
        //   → Pokémon sacados dentro de una arena quedaban como entidades huérfanas
        //   cuando el jugador era teletransportado al teleportar o ser eliminado.
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (arenaManager == null || gameManager == null) return;

            boolean isCobblemon = entity.getType().getTranslationKey().contains("cobblemon");
            if (!(entity instanceof MobEntity) && !isCobblemon) return;

            for (Arena arena : arenaManager.getAllArenas()) {
                if (!arena.contains(entity.getBlockPos())) continue;

                // Solo actuamos si hay una partida activa (no WAITING ni ENDING) en esta arena
                boolean hasActiveGame = gameManager.getActiveGames().values().stream()
                    .anyMatch(g -> g.getArena() == arena
                        && g.getState() != com.cobblegames.minigame.GameState.WAITING
                        && g.getState() != com.cobblegames.minigame.GameState.ENDING);

                if (hasActiveGame) {
                    entity.discard();
                }
                break;
            }
        });

        CommandHandler.register();
        LOGGER.info("[CobbleGames] ✔ Mod inicializado. Esperando arranque del servidor...");
    }

    private void onServerStart(MinecraftServer srv) {
        server = srv;
        LOGGER.info("[CobbleGames] ▶ Servidor arrancado. Cargando configuración...");

        configLoader = new ConfigLoader(srv);
        configLoader.loadAll();                         // settings.json

        arenaManager = new ArenaManager();
        configLoader.loadArenasInto(arenaManager);      // arenas/*.json

        gameManager = new GameManager(arenaManager);

        LOGGER.info("[CobbleGames] ✔ {} arenas cargadas. ¡CobbleGames listo!",
            arenaManager.getArenaCount());
    }

    private void onServerStop(MinecraftServer srv) {
        LOGGER.info("[CobbleGames] ▷ Apagando partidas activas...");
        if (gameManager != null) gameManager.shutdownAll(); 
    }

    private void onServerTick(MinecraftServer srv) {
        if (gameManager != null) gameManager.tick(srv);
    }

    // ─── Acceso global ────────────────────────────────────────────────────────

    public static CobbleGames getInstance()    { return instance; }
    public static MinecraftServer getServer()  { return server; }
    public GameManager getGameManager()        { return gameManager; }
    public ArenaManager getArenaManager()      { return arenaManager; }
    public ConfigLoader getConfigLoader()      { return configLoader; }
}
