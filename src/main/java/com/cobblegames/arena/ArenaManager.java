package com.cobblegames.arena;

import com.cobblegames.core.CobbleGames;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gestiona el ciclo de vida de las arenas: registro, consulta y eliminación.
 *
 * Las arenas se cargan desde disco en CobbleGames.onServerStart() vía
 * ConfigLoader.loadArenasInto(). Este manager solo administra la colección en memoria.
 */
public class ArenaManager {

    private final Map<String, Arena> arenas = new ConcurrentHashMap<>();

    /** Registra o sobreescribe una arena. */
    public void registerArena(Arena arena) {
        arenas.put(arena.getId(), arena);
        CobbleGames.LOGGER.debug("[CobbleGames] Arena registrada: {}", arena.getId());
    }

    /** Retorna la arena con ese id, o null si no existe. */
    public Arena getArena(String id) {
        return arenas.get(id);
    }

    /** Retorna una vista no modificable de todas las arenas. */
    public Collection<Arena> getAllArenas() {
        return Collections.unmodifiableCollection(arenas.values());
    }

    /** Número de arenas registradas. */
    public int getArenaCount() { return arenas.size(); }

    /** true si existe una arena con ese id. */
    public boolean exists(String id) { return arenas.containsKey(id); }

    /** Elimina una arena de la colección en memoria (NO borra el fichero JSON). */
    public void unregisterArena(String id) { arenas.remove(id); }
}
