package net.minecraft.network.protocol.game;
public class ClientboundRemoveEntitiesPacket {
    public final int[] ids;
    public ClientboundRemoveEntitiesPacket(int... ids) {
        this.ids = ids == null ? new int[0] : ids.clone();
    }
}
