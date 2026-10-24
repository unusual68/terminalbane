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

            // ============ 【CR86a】夹具 4 → 8 链（评审 docs/53 §4.2 要 10 条，这批先补 4 条） ============
            // 每条都对应一个**真实事故**，不是凑数。
            BaneConfig.safeMode = false;
            BaneConfig.labMode = false;
            BaneConfig.combatMaster = true;

            // 5) 【HMB 方向性放行】第三方写"我方玩家"血量：只许往上/持平，不许往下。
            //    实机事故：按包名前缀全放 ⇒ 把"秒杀我们自己"的钥匙也给了它（setHealth(0) 前缀一样对得上）。
            boolean hmbUp = com.terminalbane.core.PlayerHealthWrite.decide(
                    true, "com.hnhn.hmb.HmbSword", 10.0F, 15.0F) == com.terminalbane.core.PlayerHealthWrite.Verdict.ALLOW;
            boolean hmbDown = com.terminalbane.core.PlayerHealthWrite.decide(
                    true, "com.hnhn.hmb.HmbSword", 10.0F, 0.0F) != com.terminalbane.core.PlayerHealthWrite.Verdict.ALLOW;
            boolean hmbThird = com.terminalbane.core.PlayerHealthWrite.decide(
                    true, "com.evil.Fake", 10.0F, 20.0F) != com.terminalbane.core.PlayerHealthWrite.Verdict.ALLOW;
            out.append("hmb_up_allowed=").append(hmbUp)
               .append(" hmb_down_blocked=").append(hmbDown)
               .append(" hmb_thirdparty_blocked=").append(hmbThird).append('\n');

            // 6) 【MixinGate 逐项关闭】写进 mixinGateOff 必须**立刻**拦；清空必须**立刻**放行。
            //    治过"loaded 闩死 ⇒ 运行期改了不生效"（那是个真实的静默失效）。
            String oldOff = BaneConfig.mixinGateOff;
            boolean gateOffBlocks;
            boolean gateClearAllows;
            try {
                BaneConfig.mixinGateOff = "LivingWardMixin";
                gateOffBlocks = !com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardHurt");
                BaneConfig.mixinGateOff = "";
                gateClearAllows = com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardHurt");
            } finally {
                BaneConfig.mixinGateOff = oldOff;
            }
            out.append("mixin_gate_off_blocks=").append(gateOffBlocks)
               .append(" mixin_gate_clear_allows=").append(gateClearAllows).append('\n');

            // 7) 【safeMode 越过一切】safeMode 打开时，即使 mixinGateOff 是空的也不许动手。
            boolean safeBlocksAll;
            try {
                BaneConfig.safeMode = true;
                safeBlocksAll = !com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardHurt");
            } finally {
                BaneConfig.safeMode = false;
            }
            out.append("safemode_blocks_all=").append(safeBlocksAll).append('\n');

            // 8) 【拦截档位】0 观测 ⇒ 攻/防两类 handler 一律不动手（与 agent 侧同刻度）。
            boolean tier0Blocks;
            boolean tier2Allows;
            int oldTier = BaneConfig.interceptionTier;
            try {
                BaneConfig.interceptionTier = 0;
                tier0Blocks = !com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardHurt");
                BaneConfig.interceptionTier = 2;
                tier2Allows = com.terminalbane.core.MixinGate.allow("LivingWardMixin#terminalbane$wardHurt");
            } finally {
                BaneConfig.interceptionTier = oldTier;
            }
            out.append("tier0_blocks=").append(tier0Blocks)
               .append(" tier2_allows=").append(tier2Allows).append('\n');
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
