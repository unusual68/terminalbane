package com.terminalbane.core;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
public final class KillStateTable {
    public static final Set<UUID> erased = new HashSet<UUID>();
    public static boolean isErased(UUID id) { return id != null && erased.contains(id); }
}
