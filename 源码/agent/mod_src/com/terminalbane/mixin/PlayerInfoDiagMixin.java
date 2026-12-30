package com.terminalbane.mixin;

import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修911 · 裸靶可见性最后一块拼图】**PlayerInfoUpdate 到底有没有到客户端**。
 *
 * <p>02:07 那局：`[修902 收包] AddPlayer 到达客户端` 有，但 `[修901 客户端登记]` 没有、
 * 实体数恒 1 ⇒ 客户端 `handleAddPlayer` 里 `playerInfoMap.get(uuid)` 为 null（静默 return）。
 * 于是只剩一个问题：我们补发的 PlayerInfoUpdate 是**没到**还是**到了被丢弃**。
 *
 * <p>实现说明：entries()/actions() 在编译期类里名字与运行期 SRG 不一致（编译报 cannot find symbol），
 * 所以这里**全反射**读，读不到就只报"包到了"（不猜）。
 */
@Mixin(value = ClientboundPlayerInfoUpdatePacket.class, remap = false)
public class PlayerInfoDiagMixin {

    @Inject(method = "m_5797_(Lnet/minecraft/network/protocol/game/ClientGamePacketListener;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$diagInfo(net.minecraft.network.protocol.game.ClientGamePacketListener listener,
                                       CallbackInfo ci) {
        try {
            ClientboundPlayerInfoUpdatePacket self = (ClientboundPlayerInfoUpdatePacket) (Object) this;
            // 【修1127】候选名探测：当前运行期方法名（SRG/obf）可能与写死的名字不一致，
            //   "读不到就试下一个" 是本方法的**正常控制流**，不是异常。旧版每轮都喂给
            //   SilentWatch ⇒ 12-09 局 10 分钟刷 51 条「静默异常」，还误计入注入器异常桶。
            //   这里改为真正静默；下面 sample 读不到时本就会输出"(读不到名字)"，诊断语义不变。
            java.util.List<?> entries = null;
            for (String n : new String[]{"m_246778_", "entries"}) {
                try {
                    java.lang.reflect.Method m = ClientboundPlayerInfoUpdatePacket.class.getMethod(n);
                    Object r = m.invoke(self);
                    if (r instanceof java.util.List<?> l) {
                        entries = l;
                        break;
                    }
                } catch (Throwable ignored) { /* 试下一个名字（正常探测，静默） */ }
            }
            java.util.Set<?> actions = null;
            for (String n : new String[]{"m_246097_", "actions"}) {
                try {
                    java.lang.reflect.Method m = ClientboundPlayerInfoUpdatePacket.class.getMethod(n);
                    Object r = m.invoke(self);
                    if (r instanceof java.util.Set<?> s) {
                        actions = s;
                        break;
                    }
                } catch (Throwable ignored) { /* 试下一个名字（正常探测，静默） */ }
            }
            String sample = "-";
            if (entries != null) {
                StringBuilder sb = new StringBuilder();
                int n = 0;
                for (Object e : entries) {
                    if (e == null || n >= 3) {
                        continue;
                    }
                    try {
                        Object profile = e.getClass().getMethod("profile").invoke(e);
                        sb.append(profile.getClass().getMethod("getName").invoke(profile)).append(' ');
                        n++;
                    } catch (Throwable ignored) { /* 【修1127】读不到 Entry.profile() 名字是允许的（见类注释），静默 */ }
                }
                sample = sb.toString().trim();
                if (sample.isEmpty()) {
                    sample = "(读不到名字)";
                }
            }
            boolean hasDummy = sample != null && sample.contains("裸靶子");
            com.terminalbane.core.GuardEvents.reportThrottled(
                    hasDummy ? "infoDiag911:dummy" : "infoDiag911:other",
                    "[修911 收包] PlayerInfoUpdate 到达客户端｜entries="
                            + (entries == null ? "?" : String.valueOf(entries.size()))
                            + "｜actions=" + actions + "｜样例=" + sample);
        } catch (Throwable ignored) { /* 允许：诊断失败不影响收包 */ com.terminalbane.core.SilentWatch.note("mixin:PlayerInfoDiagMixin#4", ignored);}
    }
}
