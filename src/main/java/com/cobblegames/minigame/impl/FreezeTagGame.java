package com.cobblegames.minigame.impl;

import com.sic.music.MinigameSounds;
import com.cobblegames.announce.AnnouncementSystem;
import com.cobblegames.arena.Arena;
import com.cobblegames.minigame.AbstractMinigame;
import com.cobblegames.minigame.EndReason;
import com.cobblegames.minigame.ValidationResult;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundEvents;
import net.minecraft.world.GameMode;
import net.minecraft.text.Text;

import java.util.*;

/**
 * Freeze Tag v2.2 (Dúos)
 *
 * CORRECCIONES v2.2:
 *  - EQUIPOS: Los jugadores ahora se asignan en equipos de 2 al iniciar la partida.
 *  - RESCATES Y CONGELACIONES: El tagger no puede congelar a su compañero y
 *    los corredores solo pueden ser descongelados por jugadores que NO sean el tagger o su compañero.
 */
public class FreezeTagGame extends AbstractMinigame {

    private static final int    GAME_DURATION_TICKS = 20 * 180;
    private static final double TAG_RADIUS          = 2.5;
    private static final double RESCUE_RADIUS       = 2.0;

    private final Set<UUID> frozenPlayers = new HashSet<>();
    private final List<List<UUID>> teams = new ArrayList<>(); // Guarda los equipos por UUID
    private UUID  taggerUuid = null;
    private int   timeRemaining;
    private final Random random = new Random();

    public FreezeTagGame(Arena arena) {
        super(arena);
        setMusic(MinigameSounds.MUSIC_FREEZE_TAG, 20 * 180);
    }

    @Override public String getId()          { return "freeze_tag"; }
    @Override public String getDisplayName() { return "Freeze Tag"; }
    @Override public int getMinPlayers()     { return 2; }
    @Override public int getMaxPlayers()     { return 12; }

    @Override
    protected void onGameStart(MinecraftServer server) {
        timeRemaining = GAME_DURATION_TICKS;
        frozenPlayers.clear();

        List<ServerPlayerEntity> active = getActivePlayers(server);
        assignTeams(active, server); // Llama al nuevo método para asignar equipos

        // Elegir un equipo tagger aleatorio en lugar de un solo jugador
        List<UUID> taggerTeam = teams.get(random.nextInt(teams.size()));
        // Seleccionamos a uno de los miembros como el tagger principal
        taggerUuid = taggerTeam.get(0); 

        for (ServerPlayerEntity p : active) {
            p.changeGameMode(GameMode.ADVENTURE);
        }

        ServerPlayerEntity tagger = server.getPlayerManager().getPlayer(taggerUuid);
        AnnouncementSystem.announceTitle(server, players,
            "§c" + (tagger != null ? tagger.getName().getString() : "?") + " §ees el perseguidor",
            "§7¡Congela a los otros equipos! Corredores: descongelad a vuestros compañeros.");
            
        if (tagger != null) {
            AnnouncementSystem.announceSoundTo(tagger, SoundEvents.ENTITY_WITHER_SPAWN, 0.5f, 1.5f);
            applyTaggerEffects(tagger);
        }
        
        // Si hay un segundo tagger, le damos los efectos también
        if(taggerTeam.size() > 1) {
            ServerPlayerEntity secondTagger = server.getPlayerManager().getPlayer(taggerTeam.get(1));
            if(secondTagger != null) {
                applyTaggerEffects(secondTagger);
            }
        }
    }
    
    private void applyTaggerEffects(ServerPlayerEntity player) {
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.SPEED, Integer.MAX_VALUE, 0, false, false, false));
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.GLOWING, Integer.MAX_VALUE, 0, false, false, false));
    }

    private void assignTeams(List<ServerPlayerEntity> availablePlayers, MinecraftServer server) {
        teams.clear();
        
        // Los mezclamos para que sea aleatorio
        List<ServerPlayerEntity> shuffledPlayers = new ArrayList<>(availablePlayers);
        Collections.shuffle(shuffledPlayers, random);
        
        // Los agrupamos de 2 en 2
        for (int i = 0; i < shuffledPlayers.size(); i += 2) {
            List<UUID> duo = new ArrayList<>();
            
            ServerPlayerEntity player1 = shuffledPlayers.get(i);
            duo.add(player1.getUuid());
            
            // Verificamos si hay un jugador 2 (por si es un número impar de jugadores)
            if (i + 1 < shuffledPlayers.size()) {
                ServerPlayerEntity player2 = shuffledPlayers.get(i + 1);
                duo.add(player2.getUuid());
                
                // Avisarles quién es su compañero
                player1.sendMessage(Text.literal("§eTu compañero de equipo es: §a" + player2.getName().getString()), false);
                player2.sendMessage(Text.literal("§eTu compañero de equipo es: §a" + player1.getName().getString()), false);
            } else {
                // Mensaje para el jugador que quedó sin pareja
                player1.sendMessage(Text.literal("§cNo hubo suficientes jugadores, ¡estás jugando solo!"), false);
            }
            teams.add(duo);
        }
    }
    
    private List<UUID> getTeamForPlayer(UUID playerId) {
        for (List<UUID> team : teams) {
            if (team.contains(playerId)) {
                return team;
            }
        }
        return new ArrayList<>(); // No debería pasar si los equipos se armaron bien
    }

    @Override
    protected void onGameTick(MinecraftServer server) {
        timeRemaining--;
        ServerWorld world = server.getWorld(arena.getWorldKey());
        List<ServerPlayerEntity> active = getActivePlayers(server);
        
        List<UUID> taggerTeam = getTeamForPlayer(taggerUuid);

        // Renovar efectos de congelación cada 3 segundos
        if (gameTick % 60 == 0) refreshFrozenEffects(server);

        // Renovar speed de los taggers cada 3 segundos
        if (gameTick % 60 == 0) {
            for(UUID id : taggerTeam) {
                 ServerPlayerEntity t = server.getPlayerManager().getPlayer(id);
                 if (t != null) {
                    t.addStatusEffect(new StatusEffectInstance(
                        StatusEffects.SPEED, 70, 0, false, false, false));
                 }
            }
        }

        // Partículas en jugadores congelados
        if (gameTick % 6 == 0 && world != null) {
            for (UUID frozen : frozenPlayers) {
                ServerPlayerEntity p = server.getPlayerManager().getPlayer(frozen);
                if (p == null) continue;
                world.spawnParticles(ParticleTypes.SNOWFLAKE,
                    p.getX(), p.getY() + 1.0, p.getZ(),
                    4, 0.3, 0.5, 0.3, 0.05);
            }
        }

        // Comprobación de tags (tagger cerca de corredor libre)
        if (gameTick % 5 == 0) {
            for (UUID tId : taggerTeam) {
                ServerPlayerEntity tagger = server.getPlayerManager().getPlayer(tId);
                if (tagger == null) continue;
                
                for (ServerPlayerEntity runner : active) {
                    if (taggerTeam.contains(runner.getUuid())) continue; // No puede congelar a su compañero
                    if (frozenPlayers.contains(runner.getUuid())) continue;
                    
                    double dx = tagger.getX() - runner.getX();
                    double dy = tagger.getY() - runner.getY();
                    double dz = tagger.getZ() - runner.getZ();
                    if (Math.sqrt(dx*dx + dy*dy + dz*dz) <= TAG_RADIUS) {
                        freezePlayer(server, runner);
                    }
                }
            }
        }

        // Comprobación de rescates (corredor libre cerca de congelado)
        if (gameTick % 5 == 0) {
            List<ServerPlayerEntity> freeRunners = new ArrayList<>();
            for (ServerPlayerEntity p : active) {
                if (!taggerTeam.contains(p.getUuid()) && !frozenPlayers.contains(p.getUuid()))
                    freeRunners.add(p);
            }
            
            for (UUID frozenUuid : new HashSet<>(frozenPlayers)) {
                ServerPlayerEntity frozenP = server.getPlayerManager().getPlayer(frozenUuid);
                if (frozenP == null) continue;
                
                List<UUID> frozenTeam = getTeamForPlayer(frozenUuid);
                
                for (ServerPlayerEntity rescuer : freeRunners) {
                    // Ahora cualquiera puede rescatar mientras no sea el equipo del tagger
                    double dx = rescuer.getX() - frozenP.getX();
                    double dy = rescuer.getY() - frozenP.getY();
                    double dz = rescuer.getZ() - frozenP.getZ();
                    if (Math.sqrt(dx*dx + dy*dy + dz*dz) <= RESCUE_RADIUS) {
                        unfreezePlayer(server, frozenP, rescuer, world);
                        break;
                    }
                }
            }
        }

        // todos congelados → taggers ganan
        long freeRunners = active.stream()
            .filter(p -> !taggerTeam.contains(p.getUuid()) && !frozenPlayers.contains(p.getUuid()))
            .count();
            
        if (freeRunners == 0) {
            onEnd(server, EndReason.WINNER_FOUND);
            return;
        }

        if (gameTick % 40 == 0) sendHudActionBar(server, active, taggerTeam);
        if (timeRemaining <= 0) onEnd(server, EndReason.TIME_OVER);
    }

    private void freezePlayer(MinecraftServer server, ServerPlayerEntity player) {
        frozenPlayers.add(player.getUuid());
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.SLOWNESS, Integer.MAX_VALUE, 9, false, false, false));
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.MINING_FATIGUE, Integer.MAX_VALUE, 3, false, false, false));
        player.addStatusEffect(new StatusEffectInstance(
            StatusEffects.GLOWING, Integer.MAX_VALUE, 0, false, false, false));
        AnnouncementSystem.announce(server, players,
            "§b❄ §e" + player.getName().getString() + " §bfue congelado! §7Rescátalo.");
        AnnouncementSystem.announceSoundTo(player, SoundEvents.BLOCK_POWDER_SNOW_STEP, 1f, 0.5f);
        AnnouncementSystem.announceTitleTo(player, "§b❄ CONGELADO", "§7¡Espera que te rescaten!");
    }

    private void unfreezePlayer(MinecraftServer server, ServerPlayerEntity frozen,
                                 ServerPlayerEntity rescuer, ServerWorld world) {
        frozenPlayers.remove(frozen.getUuid());
        frozen.removeStatusEffect(StatusEffects.SLOWNESS);
        frozen.removeStatusEffect(StatusEffects.MINING_FATIGUE);
        frozen.removeStatusEffect(StatusEffects.GLOWING);

        AnnouncementSystem.announce(server, players,
            "§a✔ §e" + rescuer.getName().getString() + " §adescongeló a §e" + frozen.getName().getString() + "!");
        AnnouncementSystem.announceSoundTo(frozen, SoundEvents.BLOCK_GLASS_BREAK, 0.8f, 1.5f);
        AnnouncementSystem.announceTitleTo(frozen, "§a¡LIBRE!", "§7" + rescuer.getName().getString() + " te rescató.");
        if (world != null) {
            world.spawnParticles(ParticleTypes.SNOWFLAKE,
                frozen.getX(), frozen.getY() + 1, frozen.getZ(),
                20, 0.5, 0.5, 0.5, 0.1);
        }
    }

    private void refreshFrozenEffects(MinecraftServer server) {
        for (UUID uuid : frozenPlayers) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p == null) continue;
            p.addStatusEffect(new StatusEffectInstance(
                StatusEffects.SLOWNESS, 70, 9, false, false, false));
            p.addStatusEffect(new StatusEffectInstance(
                StatusEffects.MINING_FATIGUE, 70, 3, false, false, false));
        }
    }

    @Override
    protected void onGameEnd(MinecraftServer server, EndReason reason) {
        for (UUID uuid : players) {
            ServerPlayerEntity p = server.getPlayerManager().getPlayer(uuid);
            if (p == null) continue;
            p.removeStatusEffect(StatusEffects.SLOWNESS);
            p.removeStatusEffect(StatusEffects.MINING_FATIGUE);
            p.removeStatusEffect(StatusEffects.GLOWING);
            p.removeStatusEffect(StatusEffects.SPEED);
            p.changeGameMode(GameMode.ADVENTURE);
        }

        List<UUID> taggerTeam = getTeamForPlayer(taggerUuid);

        if (reason == EndReason.WINNER_FOUND) {
             String winners = taggerTeam.stream()
                .map(id -> {
                    ServerPlayerEntity t = server.getPlayerManager().getPlayer(id);
                    return t != null ? t.getName().getString() : "?";
                })
                .reduce((a, b) -> a + " y " + b)
                .orElse("El equipo perseguidor");
                
            AnnouncementSystem.announceTitle(server, players,
                "§c¡" + winners + " congelaron a todos!",
                "§7Victoria del equipo perseguidor en Freeze Tag");
            rewardSystem.giveRewards(server, taggerTeam, getDisplayName());
        } else {
            // Tiempo agotado: los equipos que tengan al menos 1 corredor libre ganan
            List<UUID> survivingTeamsPlayers = new ArrayList<>();
            for (List<UUID> team : teams) {
                if(team.equals(taggerTeam)) continue;
                
                boolean teamSurvived = false;
                for(UUID memberId : team) {
                     if (!frozenPlayers.contains(memberId)) {
                         teamSurvived = true;
                         break;
                     }
                }
                
                if(teamSurvived) {
                    survivingTeamsPlayers.addAll(team);
                }
            }
            
            if (!survivingTeamsPlayers.isEmpty()) {
                AnnouncementSystem.announceTitle(server, players,
                    "§a¡Los corredores escaparon!",
                    "§7" + survivingTeamsPlayers.size() + " jugadores libraron a Freeze Tag");
                rewardSystem.giveRewards(server, survivingTeamsPlayers, getDisplayName());
            } else {
                AnnouncementSystem.announce(server, players, "§7Tiempo agotado. Sin supervivientes.");
            }
        }
        rewardSystem.giveParticipationRewards(server, players, taggerTeam, getDisplayName());
    }

    private void sendHudActionBar(MinecraftServer server, List<ServerPlayerEntity> active, List<UUID> taggerTeam) {
        long frozen = frozenPlayers.size();
        long free   = active.stream()
            .filter(p -> !taggerTeam.contains(p.getUuid()) && !frozenPlayers.contains(p.getUuid())).count();
        int secs    = timeRemaining / 20;

        for (ServerPlayerEntity p : active) {
            if (taggerTeam.contains(p.getUuid())) {
                AnnouncementSystem.announceActionBarTo(p,
                    "§c[PERSEGUIDOR] §7Congelados: §b" + frozen + " §7Libres: §a" + free + " §7| ⏱ §f" + secs + "s");
            } else if (frozenPlayers.contains(p.getUuid())) {
                AnnouncementSystem.announceActionBarTo(p,
                    "§b❄ CONGELADO §7— §7Libres cerca: §a" + free + " §7| ⏱ §f" + secs + "s");
            } else {
                AnnouncementSystem.announceActionBarTo(p,
                    "§a[CORREDOR] §7Congelados: §b" + frozen + " §7| Rescata (radio §f2m§7) | ⏱ §f" + secs + "s");
            }
        }
    }

    @Override
    protected String getBossBarTitle(MinecraftServer server) {
        long frozen = frozenPlayers.size();
        List<UUID> taggerTeam = getTeamForPlayer(taggerUuid);
        long total  = players.stream().filter(u -> !taggerTeam.contains(u)).count();
        
        String taggersStr = taggerTeam.stream()
            .map(id -> {
                ServerPlayerEntity t = server.getPlayerManager().getPlayer(id);
                return t != null ? t.getName().getString() : "?";
            })
            .reduce((a, b) -> a + ", " + b)
            .orElse("?");
            
        return "§b❄ Freeze Tag §7| §cPerseguidores: §e" + taggersStr
            + " §7| §bCongelados: §f" + frozen + "/" + total
            + " §7| ⏱ §e" + (timeRemaining / 20) + "s";
    }

    @Override
    protected float getBossBarProgress(MinecraftServer server) {
        return (float) timeRemaining / GAME_DURATION_TICKS;
    }

    @Override
    protected String getBossBarColorKey(MinecraftServer server) {
        long frozen = frozenPlayers.size();
        List<UUID> taggerTeam = getTeamForPlayer(taggerUuid);
        long total  = players.stream().filter(u -> !taggerTeam.contains(u)).count();
        if (total == 0) return "white";
        return frozen >= total * 0.5 ? "red" : "blue";
    }
}
