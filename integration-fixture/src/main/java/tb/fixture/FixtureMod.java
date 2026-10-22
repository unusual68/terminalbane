package tb.fixture;

import com.mojang.authlib.GameProfile;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.CallerGuard;
import com.terminalbane.core.Suppressor;
import com.terminalbane.item.BaneSwordItem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Production-mapping fixture: verifies terminalbane's kill chain + EntityAddGuardMixin on a real Forge server. */
@Mod("tb_fixture")
@Mod.EventBusSubscriber(modid = "tb_fixture", bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class FixtureMod {

    @SubscribeEvent
    public static void onStarted(ServerStartedEvent event) {
        StringBuilder out = new StringBuilder();
        try {
            ServerLevel level = event.getServer().overworld();
            FakePlayer player = FakePlayerFactory.get(level,
                    new GameProfile(UUID.nameUUIDFromBytes("tb-fixture".getBytes(StandardCharsets.UTF_8)), "tb_fixture"));
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(sword));

            // 1) 正常档：不死夹具必须进压制名单
            BaneConfig.safeMode = false;
            BaneConfig.labMode = false;
            BaneConfig.combatMaster = true;
            BaneConfig.leftClickKill = true;
            Suppressor.clear();
            Unkillable f1 = new Unkillable(level);
            f1.moveTo(0.5D, 100.0D, 0.5D, 0.0F, 0.0F);
            f1.setNoAi(true);
            boolean add1 = level.addFreshEntity(f1);
            long externalBefore = CallerGuard.externalCalls();
            sword.onLeftClickEntity(new ItemStack(sword), player, f1);
            boolean externalBlocked = CallerGuard.externalCalls() > externalBefore;
            out.append("execute_added=").append(add1)
               .append(" execute_external_blocked=").append(externalBlocked)
               .append(" execute_suppressed=").append(Suppressor.isSuppressed(f1)).append('\n');

            // 2) safeMode：同一夹具不得进压制名单
            BaneConfig.safeMode = true;
            Unkillable f2 = new Unkillable(level);
            f2.moveTo(2.5D, 100.0D, 0.5D, 0.0F, 0.0F);
            f2.setNoAi(true);
            level.addFreshEntity(f2);
            sword.onLeftClickEntity(new ItemStack(sword), player, f2);
            out.append("safe_suppressed=").append(Suppressor.isSuppressed(f2)).append('\n');

            // 3) 生产映射 mixin：登记目标后 addFreshEntity 必须被 EntityAddGuardMixin 拒绝
            BaneConfig.safeMode = false;
            Suppressor.clear();
            Unkillable f3 = new Unkillable(level);
            f3.moveTo(4.5D, 100.0D, 0.5D, 0.0F, 0.0F);
            f3.setNoAi(true);
            Suppressor.register(f3);
            boolean add3 = level.addFreshEntity(f3);
            out.append("mixin_blocked_add=").append(!add3).append('\n');

            // 4) safeMode：同一 mixin 闸必须放行
            BaneConfig.safeMode = true;
            Unkillable f4 = new Unkillable(level);
            f4.moveTo(6.5D, 100.0D, 0.5D, 0.0F, 0.0F);
            f4.setNoAi(true);
            Suppressor.register(f4);
            boolean add4 = level.addFreshEntity(f4);
            out.append("safe_mixin_allows_add=").append(add4).append('\n');
        } catch (Throwable t) {
            out.append("ERROR=").append(t).append('\n');
            t.printStackTrace();
        }
        try {
            Files.write(Path.of("/tmp/tb-fixture-result.txt"), out.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
        event.getServer().halt(false);
    }

    private static final class Unkillable extends Zombie {
        Unkillable(ServerLevel level) {
            super(EntityType.ZOMBIE, level);
        }

        @Override
        public boolean hurt(DamageSource source, float amount) {
            return false;
        }

        @Override
        public void die(DamageSource source) {
        }

        @Override
        public void remove(Entity.RemovalReason reason) {
        }

        @Override
        public boolean isAlive() {
            return true;
        }
    }
}
