package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SelfKillPass;
import com.terminalbane.core.SilentWatch;

import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.living.LivingUseTotemEvent;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.api.Event;

/**
 * 【新增 · 2026-12-13 / 去针对化】**通用事件反取消**。
 *
 * <p>不再认任何 mod 类名/方法名。自伤窗口内，在 {@link EventBus#post(Event)} 返回时
 * 检查：若事件是**伤害/死亡链上的可取消事件**（LivingAttack / LivingHurt / LivingDamage /
 * LivingDeath / LivingUseTotem）、目标正是处于自伤窗口的玩家、且事件被**任何**监听器
 * 取消过（无论哪个 mod、什么优先级），一律把取消复位。
 *
 * <p>【2026-12-15】旧实现匹配所有 {@link LivingEvent}（tick/装备/换目标等）的取消，
 * 范围过宽：窗口内第三方或我方对其它 LivingEvent 的合法取消也会被一起翻开。
 * 现在只白名单 5 个伤害/死亡事件——这 5 个在 Forge 47.x 均带 {@code @Cancelable}。
 *
 * <p>这样“持剑免死 / 取消 LivingDeathEvent / 取消 LivingAttackEvent”这类防护统一失效，
 * 不需要知道对手叫什么。窗口外完全不碰事件，零行为变化。
 */
@Mixin(value = EventBus.class, remap = false)
public class SelfKillEventUncancelMixin {

    @Inject(method = "post(Lnet/minecraftforge/eventbus/api/Event;)Z",
            at = @At("RETURN"), require = 0, remap = false)
    private void terminalbane$selfKillUncancel(Event event,
                                                      CallbackInfoReturnable<Boolean> cir) {
        try {
            if (!SelfKillPass.anyActive()) {
                return;
            }
            if (!(event instanceof LivingAttackEvent || event instanceof LivingHurtEvent
                    || event instanceof LivingDamageEvent || event instanceof LivingDeathEvent
                    || event instanceof LivingUseTotemEvent)) {
                return;   // 只复位伤害/死亡链事件的取消，其它 LivingEvent 不动
            }
            if (!(event instanceof LivingEvent le) || !event.isCanceled()) {
                return;
            }
            if (!SelfKillPass.active(le.getEntity())) {
                return;
            }
            AppliedMark.hit("SelfKillEventUncancelMixin#terminalbane$selfKillUncancel");
            event.setCanceled(false);
            // 【2026-12-15 · 关键】post() 的返回值是它在 RETURN 前算好的 event.isCanceled()：
            //   ForgeHooks.onLivingDeath / onLivingAttack 等直接 `return eventBus.post(event)`，
            //   只清 event 的 canceled 标志而不改返回值，调用方仍会看到“被取消”而提前 return。
            //   必须在 RETURN 处把返回值也改成 false（未取消），否则本 mixin 等于无效。
            cir.setReturnValue(Boolean.FALSE);
            GuardEvents.reportThrottled("selfKillUncancel:" + le.getEntity().getUUID(),
                    "§5[元设定权柄] §c自伤测试：复位第三方取消的 "
                            + event.getClass().getSimpleName());
        } catch (Throwable t) {
            SilentWatch.note("mixin:SelfKillEventUncancelMixin#1", t);
        }
    }
}
