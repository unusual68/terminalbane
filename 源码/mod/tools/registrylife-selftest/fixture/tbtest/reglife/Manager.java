package tbtest.reglife;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class Manager {
    public static final Map<UUID, State> ENTITIES = new HashMap<UUID, State>();
    public static int unregisterCalls;

    private Manager() {
    }

    public static State get(UUID id) {
        return ENTITIES.get(id);
    }

    public static java.util.Collection<State> all() {
        return ENTITIES.values();
    }

    public static void unregister(UUID id) {
        unregisterCalls++;
        ENTITIES.remove(id);
    }
}
