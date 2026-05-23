package com.cobblegames.announce;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.Text;

import java.util.List;
import java.util.UUID;

/**
 * Sistema centralizado de anuncios — v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-ANN-1: Todos los métodos que reciben List<UUID> resuelven el jugador con
 *    null-check antes de enviar (evita NPE si el jugador se desconectó entre ticks).
 *  - FIX-ANN-2: announceTitle usa el overload correcto de sendTitleS2CPacket en 1.21.1
 *    (en lugar del setter de Text que no funciona en dedicated server).
 *  - FIX-ANN-3: Añadidos métodos de conveniencia announceTitleTo y announceActionBarTo
 *    que antes no existían y se referenciaban desde otros módulos causando error de compilación.
 */
public final class AnnouncementSystem {

    private AnnouncementSystem() {}

    // ─── Chat ─────────────────────────────────────────────────────────────────

    /** Envía mensaje de chat a una lista de UUIDs. */
    public static void announce(MinecraftServer server, List<UUID> playerIds, String message) {
        Text text = Text.literal(message);
        for (UUID uuid : playerIds) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) p.sendMessage(text, false);
        }
    }

    /** Envía mensaje de chat directamente a un jugador. */
    public static void announceTo(ServerPlayerEntity player, String message) {
        if (player != null) player.sendMessage(Text.literal(message), false);
    }

    // ─── Action bar ───────────────────────────────────────────────────────────

    /** Envía action bar a una lista de UUIDs. */
    public static void announceActionBar(MinecraftServer server, List<UUID> playerIds, String message) {
        Text text = Text.literal(message);
        for (UUID uuid : playerIds) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) p.sendMessage(text, true);
        }
    }

    /** FIX-ANN-3: Envía action bar directamente a un jugador. */
    public static void announceActionBarTo(ServerPlayerEntity player, String message) {
        if (player != null) player.sendMessage(Text.literal(message), true);
    }

    // ─── Title ────────────────────────────────────────────────────────────────

    /**
     * FIX-ANN-2: Envía title+subtitle usando los paquetes S2C correctos para 1.21.1.
     * Usa sendTitleAndSubtitle que está disponible en ServerPlayerEntity directamente.
     */
    public static void announceTitle(MinecraftServer server, List<UUID> playerIds,
                                     String title, String subtitle) {
        Text titleText    = Text.literal(title);
        Text subtitleText = Text.literal(subtitle);
        for (UUID uuid : playerIds) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p == null) continue;
            p.networkHandler.sendPacket(
                new net.minecraft.network.packet.s2c.play.TitleS2CPacket(titleText));
            if (!subtitle.isEmpty()) {
                p.networkHandler.sendPacket(
                    new net.minecraft.network.packet.s2c.play.SubtitleS2CPacket(subtitleText));
            }
            p.networkHandler.sendPacket(
                new net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket(5, 30, 10));
        }
    }

    /** FIX-ANN-3: Envía title+subtitle directamente a un jugador. */
    public static void announceTitleTo(ServerPlayerEntity player, String title, String subtitle) {
        if (player == null) return;
        player.networkHandler.sendPacket(
            new net.minecraft.network.packet.s2c.play.TitleS2CPacket(Text.literal(title)));
        if (!subtitle.isEmpty()) {
            player.networkHandler.sendPacket(
                new net.minecraft.network.packet.s2c.play.SubtitleS2CPacket(Text.literal(subtitle)));
        }
        player.networkHandler.sendPacket(
            new net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket(5, 30, 10));
    }

    // ─── Sonido ───────────────────────────────────────────────────────────────

    /** Reproduce un sonido para una lista de UUIDs en su posición actual. */
    public static void announceSound(MinecraftServer server, List<UUID> playerIds,
                                     SoundEvent sound, float volume, float pitch) {
        for (UUID uuid : playerIds) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p != null) {
                p.getWorld().playSound(null, p.getBlockPos(), sound,
                    SoundCategory.PLAYERS, volume, pitch);
            }
        }
    }

    /** Reproduce un sonido directamente para un jugador en su posición. */
    public static void announceSoundTo(ServerPlayerEntity player,
                                       SoundEvent sound, float volume, float pitch) {
        if (player == null) return;
        player.getWorld().playSound(null, player.getBlockPos(), sound,
            SoundCategory.PLAYERS, volume, pitch);
    }
}
