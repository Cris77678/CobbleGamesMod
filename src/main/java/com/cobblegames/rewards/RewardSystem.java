package com.cobblegames.rewards;

import com.cobblegames.core.CobbleGames;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.List;
import java.util.UUID;

/**
 * Sistema de recompensas — v2.1
 *
 * CORRECCIONES v2.1:
 *  - FIX-RW-1: giveRewards() null-check por cada player antes de ejecutar el comando.
 *  - FIX-RW-2: El comando se ejecuta con nivel op (4) para evitar permisos denegados.
 *  - FIX-RW-3: giveParticipationRewards() excluye correctamente los UUIDs ya en 'rewarded'
 *    usando contains() (antes comparaba String con UUID causando siempre false).
 *  - FIX-RW-4: Añadido log de cada recompensa ejecutada para facilitar debugging.
 *  - FIX-RW-5: giveRewards() soporta lista vacía sin NPE.
 */
public class RewardSystem {

    private final RewardConfig config;

    public RewardSystem(RewardConfig config) {
        this.config = config != null ? config : new RewardConfig();
    }

    /**
     * Da recompensas según posición de la lista (1.º, 2.º, 3.º, resto = 0).
     * La lista debe estar ordenada de ganador (índice 0) a último.
     *
     * FIX-RW-5: soporta lista vacía.
     */
    public void giveRewards(MinecraftServer server, List<UUID> orderedPlayers, String gameName) {
        if (!config.rewardsEnabled || orderedPlayers == null || orderedPlayers.isEmpty()) return;

        int[] rewards = { config.firstPlaceReward, config.secondPlaceReward, config.thirdPlaceReward };

        for (int i = 0; i < orderedPlayers.size(); i++) {
            UUID uuid   = orderedPlayers.get(i);
            int  amount = i < rewards.length ? rewards[i] : 0;
            if (amount <= 0) continue;
            giveToPlayer(server, uuid, amount, gameName, i + 1);
        }
    }

    /**
     * Da la recompensa de participación a jugadores que NO están en la lista 'rewarded'.
     *
     * FIX-RW-3: comparación UUID-UUID en lugar de UUID-String.
     */
    public void giveParticipationRewards(MinecraftServer server, List<UUID> allPlayers,
                                         List<UUID> alreadyRewarded, String gameName) {
        if (!config.rewardsEnabled || config.participationReward <= 0) return;

        for (UUID uuid : allPlayers) {
            // FIX-RW-3: usar contains() con UUID directamente
            if (alreadyRewarded != null && alreadyRewarded.contains(uuid)) continue;
            giveToPlayer(server, uuid, config.participationReward, gameName, -1);
        }
    }

    /**
     * Ejecuta el comando de recompensa para un jugador específico.
     *
     * FIX-RW-1: null-check del jugador.
     * FIX-RW-2: ejecutado como op (nivel 4).
     */
    private void giveToPlayer(MinecraftServer server, UUID uuid, int amount,
                               String gameName, int position) {
        // FIX-RW-1: verificar que el jugador esté conectado
        ServerPlayerEntity player = server.getPlayerManager().getPlayer(uuid);
        if (player == null) {
            CobbleGames.LOGGER.warn(
                "[CobbleGames][Rewards] Jugador {} no conectado — recompensa de {} {} omitida.",
                uuid, amount, config.currencyName);
            return;
        }

        String playerName = player.getName().getString();
        String command    = config.rewardCommand
            .replace("{player}", playerName)
            .replace("{amount}", String.valueOf(amount));

        try {
            // FIX-RW-2: nivel 4 (op) para que el comando se ejecute sin restricciones
            server.getCommandManager().executeWithPrefix(
                server.getCommandSource().withLevel(4).withSilent(),
                command
            );

            // FIX-RW-4: log de confirmación
            CobbleGames.LOGGER.info(
                "[CobbleGames][Rewards] {} recibió {} {} ({}{})",
                playerName, amount, config.currencyName, gameName,
                position > 0 ? " pos." + position : " participación");

            // Notificar al jugador
            String posStr = switch (position) {
                case 1  -> "§6🥇 1.er lugar";
                case 2  -> "§7🥈 2.º lugar";
                case 3  -> "§c🥉 3.er lugar";
                case -1 -> "§7participación";
                default -> "§7" + position + ".º lugar";
            };
            player.sendMessage(Text.literal(
                "§a[CobbleGames] Recibiste §6" + amount + " " + config.currencyName +
                " §7por " + posStr + " §7en §e" + gameName + "§7."), false);

        } catch (Exception e) {
            CobbleGames.LOGGER.error(
                "[CobbleGames][Rewards] Error ejecutando '{}': {}", command, e.getMessage(), e);
        }
    }
}
