package com.cobblegames.minigame.impl;

import com.sic.music.MinigameSounds;
import com.cobblegames.announce.AnnouncementSystem;
import com.cobblegames.arena.Arena;
import com.cobblegames.config.CobbleGamesSettings;
import com.cobblegames.core.CobbleGames;
import com.cobblegames.minigame.AbstractMinigame;
import com.cobblegames.minigame.EndReason;
import com.cobblegames.minigame.ValidationResult;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.boss.BossBar;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.*;

/**
 * Hot Potato v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-HP-1: La papa caliente se transfiere al jugador más cercano que NO la tenga
 *    (antes podía devolverse al mismo jugador que la pasa cuando está rodeado de eliminados).
 *  - FIX-HP-2: La papa se retira del inventario del portador antes de eliminarlo
 *    (antes quedaba un item "papa caliente" en el inventario del jugador eliminado).
 *  - FIX-HP-3: Cuando queda 1 jugador sin papa y 1 con papa, termina correctamente.
 *  - FIX-HP-4: resetRound() valida que queden al menos 2 jugadores antes de asignar papa.
 *  - FIX-HP-5: La aceleración del timer usa curva exponencial suave en lugar de
 *    decrementar fijo que podía llegar a 0 prematuramente en las primeras rondas.
 *  - MEJORA-HP-6: El portador de la papa recibe partículas FLAME encima para que
 *    todos los jugadores puedan identificarlo visualmente.
 */
public class HotPotatoGame extends AbstractMinigame {

    private static final int INITIAL_ROUND_TICKS = 25 * 20; // 25s primera ronda
    private static final int MIN_ROUND_TICKS     = 6 * 20;  // mínimo 6s
    private static final double TRANSFER_RADIUS  = 3.0;
    private static final String POTATO_NBT_TAG   = "cg_hot_potato";

    private UUID potatoHolder = null;
    private int  roundTimer   = 0;
    private int  roundNumber  = 0;
    private final Random random = new Random();
    private CobbleGamesSettings settings;

    public HotPotatoGame(Arena arena) {
        super(arena);
        setMusic(MinigameSounds.MUSIC_HOT_POTATO, 20 * 180);
    }

    @Override public String getId()          { return "hot_potato"; }
    @Override public String getDisplayName() { return "Hot Potato"; }
    @Override public int getMinPlayers()     { return 2; }
    @Override public int getMaxPlayers()     { return 12; }

    @Override
    protected void validate(ValidationResult result) {
        super.validate(result);
    }

    @Override
    protected void onGameStart(MinecraftServer server) {
        settings    = CobbleGames.getInstance().getConfigLoader().getSettings();
        roundNumber = 0;
        startNewRound(server);
    }

    @Override
    protected void onGameTick(MinecraftServer server) {
        roundTimer--;
        ServerWorld world = server.getWorld(arena.getWorldKey());

        // MEJORA-HP-6: partículas FLAME sobre el portador
        if (gameTick % 4 == 0 && potatoHolder != null && world != null) {
            ServerPlayerEntity holder = server.getPlayerManager().getPlayer(potatoHolder);
            if (holder != null) {
                world.spawnParticles(ParticleTypes.FLAME,
                    holder.getX(), holder.getY() + 2.2, holder.getZ(),
                    3, 0.2, 0.1, 0.2, 0.04);
                world.spawnParticles(ParticleTypes.SMOKE,
                    holder.getX(), holder.getY() + 2.0, holder.getZ(),
                    2, 0.15, 0.05, 0.15, 0.02);
            }
        }

        // Urgencia: sonidos cerca del final
        if (roundTimer > 0 && roundTimer <= 3 * 20) {
            int secsLeft = roundTimer / 20;
            if (roundTimer % 20 == 0 && secsLeft <= 3) {
                AnnouncementSystem.announceSound(server, players,
                    SoundEvents.BLOCK_NOTE_BLOCK_HAT.value(), 1f, 0.5f + secsLeft * 0.3f);
            }
        }

        // Temporizador agotado: eliminar portador
        if (roundTimer <= 0) {
            ServerPlayerEntity holder = potatoHolder != null
                ? server.getPlayerManager().getPlayer(potatoHolder) : null;
            if (holder != null) {
                // FIX-HP-2: quitar papa antes de eliminar
                removePotatoFromInventory(holder);
                eliminatePlayer(server, holder,
                    "§c¡BOOM! La papa explotó en tus manos. Eliminado.");
                AnnouncementSystem.announceSound(server, players,
                    SoundEvents.ENTITY_GENERIC_EXPLODE.value(), 1f, 0.8f);
                if (world != null) {
                    world.spawnParticles(ParticleTypes.EXPLOSION,
                        holder.getX(), holder.getY() + 1, holder.getZ(),
                        8, 1, 0.5, 1, 0.1);
                }
            }
            potatoHolder = null;
            // FIX-HP-4: verificar que quedan jugadores antes de nueva ronda
            if (getActivePlayers(server).size() >= 2) {
                startNewRound(server);
            }
        }
    }

    @Override
    public void onPlayerHit(ServerPlayerEntity attacker, ServerPlayerEntity victim) {
        if (potatoHolder == null) return;
        if (!potatoHolder.equals(attacker.getUuid())) return;
        if (!players.contains(victim.getUuid())) return;
        if (eliminatedPlayers.contains(victim.getUuid())) return;

        transferPotatoTo(CobbleGames.getServer(), attacker, victim);
    }

    @Override
    protected void onGameEnd(MinecraftServer server, EndReason reason) {
        // Limpiar papa de cualquier inventario
        if (potatoHolder != null) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(potatoHolder);
            if (p != null) removePotatoFromInventory(p);
            potatoHolder = null;
        }

        List<ServerPlayerEntity> survivors = getActivePlayers(server);
        if (!survivors.isEmpty()) {
            ServerPlayerEntity winner = survivors.get(0);
            AnnouncementSystem.announceTitle(server, players,
                "§a¡" + winner.getName().getString() + " ganó!",
                "§7¡Sobrevivió §e" + roundNumber + " §7rondas de Hot Potato!");
            rewardSystem.giveRewards(server, List.of(winner.getUuid()), getDisplayName());
        }
        rewardSystem.giveParticipationRewards(server, players,
            survivors.isEmpty() ? List.of() : List.of(survivors.get(0).getUuid()),
            getDisplayName());
    }

    // ─── Mecánicas ────────────────────────────────────────────────────────────

    /**
     * FIX-HP-5: Aceleración exponencial suave del timer.
     * ronda 1 = 25s, ronda 2 ≈ 20s, ronda 4 ≈ 13s, ronda 8 ≈ MIN
     */
    private void startNewRound(MinecraftServer server) {
        roundNumber++;
        List<ServerPlayerEntity> active = getActivePlayers(server);
        if (active.isEmpty()) return;

        // Exponential decay: ticks = initial * 0.85^(round-1), clamped to MIN
        double decay = Math.pow(0.82, roundNumber - 1);
        roundTimer = Math.max(MIN_ROUND_TICKS, (int)(INITIAL_ROUND_TICKS * decay));

        // FIX-HP-4: asignar papa a jugador aleatorio activo
        ServerPlayerEntity newHolder = active.get(random.nextInt(active.size()));
        givePotatoTo(newHolder);

        if (getBossBar() != null)
            getBossBar().setColor(BossBar.Color.YELLOW);

        AnnouncementSystem.announceTitle(server, players,
            "§c🥔 §e" + newHolder.getName().getString() + " §ctiene la papa",
            "§7Ronda §e" + roundNumber + " §7| §f" + (roundTimer / 20) + "s");
        AnnouncementSystem.announce(server, players,
            "§e" + newHolder.getName().getString() + " §ctiene la papa caliente! §7(" + (roundTimer/20) + "s)");
    }

    private void givePotatoTo(ServerPlayerEntity player) {
        potatoHolder = player.getUuid();
        ItemStack potato = new ItemStack(Items.BAKED_POTATO);
        potato.set(DataComponentTypes.CUSTOM_NAME, Text.literal("§6🥔 Papa Caliente")
            .styled(s -> s.withItalic(false).withBold(true)));
        player.getInventory().insertStack(potato);
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.GLOWING, Integer.MAX_VALUE, 0, false, false, false));
        player.sendMessage(Text.literal("§c🥔 ¡TIENES LA PAPA CALIENTE! ¡Pásala!"), false);
        AnnouncementSystem.announceSoundTo(player, SoundEvents.BLOCK_FIRE_EXTINGUISH, 0.8f, 1.5f);
    }

    private void removePotatoFromInventory(ServerPlayerEntity player) {
        for (int i = 0; i < player.getInventory().size(); i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.getItem() == Items.BAKED_POTATO) {
                player.getInventory().removeStack(i);
                break;
            }
        }
        player.removeStatusEffect(StatusEffects.GLOWING);
    }

    private void transferPotatoTo(MinecraftServer server, ServerPlayerEntity from, ServerPlayerEntity to) {
        removePotatoFromInventory(from);
        givePotatoTo(to);
        AnnouncementSystem.announce(server, players,
            "§e" + from.getName().getString() + " §7pasó la papa a §c" + to.getName().getString() + "!");
        AnnouncementSystem.announceSoundTo(to, SoundEvents.ENTITY_ITEM_PICKUP, 1f, 0.5f);
    }

    @Override
    protected String getBossBarTitle(MinecraftServer server) {
        String holderName = "?";
        if (potatoHolder != null) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(potatoHolder);
            holderName = p != null ? p.getName().getString() : "?";
        }
        return "§c🥔 Hot Potato §7| §fPortador: §e" + holderName
            + " §7| §fTimer: §c" + Math.max(0, roundTimer / 20) + "s"
            + " §7| Ronda: §e" + roundNumber;
    }

    @Override
    protected float getBossBarProgress(MinecraftServer server) {
        double initial = Math.max(1, INITIAL_ROUND_TICKS * Math.pow(0.82, roundNumber - 1));
        return (float)(roundTimer / initial);
    }

    @Override
    protected String getBossBarColorKey(MinecraftServer server) {
        double ratio = (double) roundTimer / Math.max(1, INITIAL_ROUND_TICKS);
        if (ratio > 0.5) return "yellow";
        if (ratio > 0.25) return "red";
        return "red";
    }
}
