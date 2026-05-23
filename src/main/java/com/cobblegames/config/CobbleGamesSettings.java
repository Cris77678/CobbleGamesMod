package com.cobblegames.config;

import com.cobblegames.rewards.RewardConfig;

/**
 * Configuración global de CobbleGames — settings.json
 *
 * Todos los campos tienen valores por defecto razonables.
 * Gson los serializa/deserializa directamente.
 */
public class CobbleGamesSettings {

    // ─── Partida ──────────────────────────────────────────────────────────────

    /** Segundos de cuenta atrás antes de iniciar el juego. */
    public int countdownSeconds = 15;

    /** Segundos de espera en pantalla de resultados antes de volver al lobby. */
    public int returnToLobbyDelaySeconds = 8;

    // ─── Carrera ──────────────────────────────────────────────────────────────

    /** Puntos por cada checkpoint pasado en la carrera. */
    public int checkpointPoints = 10;

    /** Bonificación de puntos por llegar en 1.er lugar. */
    public int firstPlaceBonus = 100;

    /** Bonificación de puntos por llegar en 2.º lugar. */
    public int secondPlaceBonus = 60;

    /** Bonificación de puntos por llegar en 3.er lugar. */
    public int thirdPlaceBonus = 30;

    /** Puntos extra por activar un boost pad. */
    public int boostPoints = 20;

    /** Duración en segundos del efecto de velocidad del boost. */
    public int boostDurationSeconds = 4;

    // ─── Coin Collector ───────────────────────────────────────────────────────

    /** Número de monedas activas al mismo tiempo. */
    public int coinCount = 10;

    /** Ticks entre spawns de monedas (reemplazo al recoger). */
    public int coinRespawnTicks = 40;

    // ─── Bomb Tag ─────────────────────────────────────────────────────────────

    /** Segundos hasta que explota la bomba. */
    public int bombTimerSeconds = 20;

    // ─── Hot Potato ───────────────────────────────────────────────────────────

    /** Segundos de cada ronda de Hot Potato. */
    public int hotPotatoRoundSeconds = 25;

    // ─── Recompensas ─────────────────────────────────────────────────────────

    public RewardConfig rewards = new RewardConfig();
}
