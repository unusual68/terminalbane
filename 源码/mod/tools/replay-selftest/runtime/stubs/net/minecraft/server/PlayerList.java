package net.minecraft.server;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
public class PlayerList {
    public final List<int[]> sent = new ArrayList<int[]>();
    public boolean failNext = false;
    public void broadcastAll(ClientboundRemoveEntitiesPacket p) {
        if (failNext) {
            failNext = false;
            throw new RuntimeException("broadcast boom");
        }
        sent.add(p.ids);
    }
}
