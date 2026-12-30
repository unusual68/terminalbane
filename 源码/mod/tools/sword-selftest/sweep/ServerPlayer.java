package net.minecraft.server.level;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
public class ServerPlayer extends Player {
    public Vec3 look = new Vec3(0, 0, 1);
    public boolean sword = true;
    public ServerPlayer(ServerLevel world) { super(world); }
    public Vec3 getLookAngle() { return look; }
    public Vec3 getEyePosition() { return new Vec3(0, 1, 0); }
    public float getYRot() { return 0; }
    public ServerPlayer getMainHandItem() { return this; }
    public boolean is(Object item) { return sword; }
    public boolean isEmpty() { return !sword; }
    public Object getItem() { return "sword"; }
}
