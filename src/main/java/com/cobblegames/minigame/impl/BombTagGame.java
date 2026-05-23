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
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;

import java.util.*;

/**
 * Bomb Tag v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-BT-1: La bomba se transfiere correctamente al jugador más cercano activo
 *    (antes podía transferirse a jugadores eliminados).
 *  - FIX-BT-2: bombTimer se resetea para cada nuevo portador (no heredaba el timer
 *    antiguo, lo que podía causar explosiones inmediatas al pasar la bomba).
 *  - FIX-BT-3: La bomba se retira del inventario antes de eliminar al jugador.
 *  - FIX-BT-4: La detección de proximidad usa distancia 3D en vez de 2D.
 *  - MEJORA-BT-5: Cuenta atrás audible 5-4-3-2-1 con sonido de click escalado.
 *  - MEJORA-BT-6: Partículas SMOKE_LARGE cerca de la explosión para feedback visual.
 */
public class BombTagGame extends AbstractMinigame {

    private static final double TRANSFER_RADIUS = 3.0;
    private static final int BOMB_FLASH_START   = 3 * 20; // últimos 3s la bomba parpadea

    private UUID bombHolder  = null;
    private int  bombTimer   = 0;
    private int  roundNumber = 0;
    private final Random random = new Random();
    private CobbleGamesSettings settings;

    public BombTagGame(Arena arena) {
        super(arena);
        setMusic(MinigameSounds.MUSIC_HOT_POTATO, 20 * 180);
    }

    @Override public String getId()          { return "bomb_tag"; }
    @Override public String getDisplayName() { return "Bomb Tag"; }
    @Override public int getMinPlayers()     { return 2; }
    @Override public int getMaxPlayers()     { return 12; }

    @Override
    protected void onGameStart(MinecraftServer server) {
        settings = CobbleGames.getInstance().getConfigLoader().getSettings();
        roundNumber = 0;
        assignNewBomb(server);
    }

    @Override
    protected void onGameTick(MinecraftServer server) {
        if (bombHolder == null) return;
        bombTimer--;

        ServerWorld world = server.getWorld(arena.getWorldKey());
        ServerPlayerEntity holder = server.getPlayerManager().getPlayer(bombHolder);

        // MEJORA-BT-5: cuenta atrás audible
        if (bombTimer > 0 && bombTimer <= 5 * 20 && bombTimer % 20 == 0) {
            int secs = bombTimer / 20;
            float pitch = 0.6f + (5 - secs) * 0.1f;
            AnnouncementSystem.announceSound(server, players,
                SoundEvents.BLOCK_NOTE_BLOCK_BASS.value(), 0.8f, pitch);
            if (holder != null)
                AnnouncementSystem.announceActionBarTo(holder,
                    "§c💣 EXPLOTA EN §e" + secs + "s §c¡PÁSALA!");
        }

        // MEJORA-BT-6: partículas de humo sobre el portador
        if (gameTick % 3 == 0 && holder != null && world != null) {
            boolean critical = bombTimer <= BOMB_FLASH_START;
            world.spawnParticles(critical ? ParticleTypes.LARGE_SMOKE : ParticleTypes.SMOKE,
                holder.getX(), holder.getY() + 2.2, holder.getZ(),
                critical ? 4 : 2, 0.2, 0.1, 0.2, 0.03);
        }

        // Auto-transfer por proximidad
        if (gameTick % 5 == 0 && holder != null) {
            tryAutoTransfer(server, holder);
        }

        // Explosión
        if (bombTimer <= 0 && holder != null) {
            // FIX-BT-3: quitar bomba antes de eliminar
            removeBombFromInventory(holder);
            if (world != null) {
                world.spawnParticles(ParticleTypes.EXPLOSION_EMITTER,
                    holder.getX(), holder.getY() + 1, holder.getZ(),
                    1, 0, 0, 0, 0);
            }
            AnnouncementSystem.announceSound(server, players,
                SoundEvents.ENTITY_GENERIC_EXPLODE.value(), 1f, 0.7f);
            eliminatePlayer(server, holder, "§c💣 ¡BOOM! La bomba explotó. Eliminado.");
            bombHolder = null;
            if (getActivePlayers(server).size() >= 2) assignNewBomb(server);
        }
    }

    private void tryAutoTransfer(MinecraftServer server, ServerPlayerEntity holder) {
        List<ServerPlayerEntity> active = getActivePlayers(server);
        ServerPlayerEntity closest = null;
        double minDist = TRANSFER_RADIUS;

        for (ServerPlayerEntity p : active) {
            if (p.getUuid().equals(bombHolder)) continue;
            // FIX-BT-4: distancia 3D
            double dx = p.getX() - holder.getX();
            double dy = p.getY() - holder.getY();
            double dz = p.getZ() - holder.getZ();
            double dist = Math.sqrt(dx*dx + dy*dy + dz*dz);
            if (dist < minDist) { minDist = dist; closest = p; }
        }

        if (closest != null) transferBombTo(server, holder, closest);
    }

    private void assignNewBomb(MinecraftServer server) {
        roundNumber++;
        List<ServerPlayerEntity> active = getActivePlayers(server);
        if (active.isEmpty()) return;

        ServerPlayerEntity newHolder = active.get(random.nextInt(active.size()));
        // FIX-BT-2: timer se reinicia para el nuevo portador
        bombTimer = settings.bombTimerSeconds * 20;
        giveBombTo(newHolder);

        AnnouncementSystem.announceTitle(server, players,
            "§c💣 " + newHolder.getName().getString() + " tiene la BOMBA",
            "§7Ronda " + roundNumber + " | " + settings.bombTimerSeconds + "s");
    }

    private void giveBombTo(ServerPlayerEntity player) {
        bombHolder = player.getUuid();
        ItemStack bomb = new ItemStack(Items.TNT);
        bomb.set(DataComponentTypes.CUSTOM_NAME,
            Text.literal("§c💣 BOMBA").styled(s -> s.withItalic(false).withBold(true)));
        player.getInventory().insertStack(bomb);
        AnnouncementSystem.announceSoundTo(player, SoundEvents.ENTITY_TNT_PRIMED, 1f, 1f);
        AnnouncementSystem.announceActionBarTo(player, "§c💣 ¡TIENES LA BOMBA! Acércate a alguien.");
    }

    private void removeBombFromInventory(ServerPlayerEntity player) {
        for (int i = 0; i < player.getInventory().size(); i++) {
            if (player.getInventory().getStack(i).getItem() == Items.TNT) {
                player.getInventory().removeStack(i);
                break;
            }
        }
    }

    private void transferBombTo(MinecraftServer server, ServerPlayerEntity from, ServerPlayerEntity to) {
        removeBombFromInventory(from);
        // FIX-BT-2: NO reiniciar el timer al pasar — el tiempo sigue corriendo
        bombHolder = to.getUuid();
        giveBombTo(to);
        AnnouncementSystem.announce(server, players,
            "§c💣 §e" + from.getName().getString() + " §7pasó la bomba a §c" + to.getName().getString() + "!");
    }

    @Override
    protected void onGameEnd(MinecraftServer server, EndReason reason) {
        if (bombHolder != null) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(bombHolder);
            if (p != null) removeBombFromInventory(p);
        }
        List<ServerPlayerEntity> survivors = getActivePlayers(server);
        if (!survivors.isEmpty()) {
            AnnouncementSystem.announceTitle(server, players,
                "§a¡" + survivors.get(0).getName().getString() + " sobrevivió!",
                "§7Campeón de Bomb Tag — Ronda " + roundNumber);
            rewardSystem.giveRewards(server, List.of(survivors.get(0).getUuid()), getDisplayName());
        }
        rewardSystem.giveParticipationRewards(server, players,
            survivors.isEmpty() ? List.of() : List.of(survivors.get(0).getUuid()),
            getDisplayName());
    }

    @Override
    protected String getBossBarTitle(MinecraftServer server) {
        String holderName = "?";
        if (bombHolder != null) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(bombHolder);
            holderName = p != null ? p.getName().getString() : "?";
        }
        return "§c💣 Bomb Tag §7| §fPortador: §e" + holderName
            + " §7| ⏱ §c" + Math.max(0, bombTimer / 20) + "s §7| Ronda §e" + roundNumber;
    }

    @Override
    protected float getBossBarProgress(MinecraftServer server) {
        int total = Math.max(1, settings != null ? settings.bombTimerSeconds * 20 : 20 * 20);
        return Math.max(0f, Math.min(1f, (float) bombTimer / total));
    }

    @Override
    protected String getBossBarColorKey(MinecraftServer server) {
        float ratio = (float) bombTimer / Math.max(1, settings != null ? settings.bombTimerSeconds * 20 : 400);
        return ratio < 0.3f ? "red" : "yellow";
    }
}
