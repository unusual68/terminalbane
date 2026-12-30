package com.terminalbane.mixin;

import com.terminalbane.entity.AnnihilationBeast;
import net.minecraft.advancements.critereon.MinMaxBounds;
import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.RawEntity;
import com.terminalbane.core.SilentWatch;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.MessageArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 【修730】**消息选择器兜底**：{@code /say @e} 的展开结果里漏了我方归零兽时，把它补回去。
 *
 * <h2>为什么必须在消息参数这一层兜（本局实证）</h2>
 * 2026-11-16 16:30:18 局：服务端账本 {@code 命令缺0/选择器缺0}、客户端 {@code byId=ok}，
 * 但玩家手打的 {@code /say @e} 输出只有 {@code 3itfrc}（前 10 秒还有 {@code 元设定权柄 · 归零兽}）。
 * 原版 {@code MessageArgument$Part.toComponent} → {@code EntitySelector.findEntities} 在返回前还有一道
 * {@code filter(entity.getType().isEnabled(source.enabledFeatures()))}；只修实体表/段容器绕不过它。
 *
 * <p>本 mixin 只作用在**消息参数**（{@code /say}、{@code /tellraw}、{@code /msg} 等），
 * 不碰 {@code @e} 的其它命令路径；并且只在选择器是“宽 @e”时补：
 * <ul>
 *   <li>不按名字/UUID/当前实体选；不含 AABB/距离；</li>
 *   <li>limit 未设置（0 或 MAX）；</li>
 *   <li>类型测试 {@code tryCast} 与 predicate 都必须对该兽返回 true（tag/name/type 过滤不会误加）；</li>
 *   <li>只补**命令源同一维度**、未移除、未退场的同一实例（不 new、不换 UUID）。</li>
 * </ul>
 */
@Mixin(value = MessageArgument.Part.class, remap = false)
public class SelectorRescueMixin {

    private static volatile Field PART_SELECTOR;

    @Inject(method = "m_96860_(Lnet/minecraft/commands/CommandSourceStack;)Lnet/minecraft/network/chat/Component;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$rescueBeastInSay(CommandSourceStack source, CallbackInfoReturnable<Component> cir) {
        if (!MixinGate.allow("SelectorRescueMixin#say")) {
            return;
        }
        AppliedMark.hit("SelectorRescueMixin#say");
        try {
            Object self = (Object) this;
            EntitySelector selector = selectorOf(self);
            if (selector == null) {
                GuardEvents.reportThrottled("selectorRescueNull",
                        "[修730 选择器] 拿不到 MessageArgument$Part.selector 字段 ⇒ 本次无法兜底");
                return;
            }
            if (source == null) {
                return;
            }
            if (!broad(selector)) {
                // 只留一条节流诊断：下一次再漏时，先看 broad 为什么判 false（limit/self/aabb/range）。
                GuardEvents.reportThrottled("selectorRescueSkip",
                        "[修730 选择器] /say 选择器未兜底（broad=false）｜includes=" + selector.includesEntities()
                                + " self=" + selector.isSelfSelector()
                                + " limit=" + selector.getMaxResults()
                                + " aabb=" + (field(selector, "f_121117_", "aabb") != null)
                                + " range=" + field(selector, "f_121115_", "range"));
                return;
            }
            // 【修734】原版 Part.toComponent 在 findEntities 之后还有一道
            //   filter(e -> e.getType().isEnabled(source.enabledFeatures()))。
            //   旧兜底拿“过滤前”的 findEntities 结果做对照：isEnabled 正好命中时 seen 里已经有它
            //   ⇒ added=0 ⇒ 整段静默不动（2026-11-17 03:06 局：选择器=1 但 /say 只有玩家，
            //   全 4684 行日志 0 条 [修730 选择器] 就是这个形状）。
            //   这里先按原版那道过滤把 list 精简一遍，再补真·缺的。
            List<Entity> rawList = new ArrayList<Entity>(selector.findEntities(source));
            Set<Entity> seen = Collections.newSetFromMap(new IdentityHashMap<Entity, Boolean>());
            List<Entity> list = new ArrayList<Entity>();
            int typeFiltered = 0;
            for (Entity e : rawList) {
                if (typeEnabled(e, source)) {
                    list.add(e);
                    seen.add(e);
                } else {
                    typeFiltered++;
                }
            }
            ServerLevel level = source.getLevel();
            // 【修735】原版 @e 没有 world-limit 时会遍历**所有维度**（EntitySelector.findEntities），
            //   旧兜底只查命令源所在维度 ⇒ 兽在别的维度时“永远补不到”。这里也遍历所有维度。
            List<AnnihilationBeast> candidates = new ArrayList<AnnihilationBeast>();
            IdentityHashMap<AnnihilationBeast, Boolean> candSeen = new IdentityHashMap<AnnihilationBeast, Boolean>();
            collectCandidates(level, candidates, candSeen);
            try {
                net.minecraft.server.MinecraftServer srv = source.getServer();
                if (srv != null) {
                    for (ServerLevel lv : srv.getAllLevels()) {
                        if (lv != null && lv != level) {
                            collectCandidates(lv, candidates, candSeen);
                        }
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("SelectorRescueMixin.candidates", t);
            }
            int added = 0;
            int dismiss = 0, typeFail = 0, predFail = 0, exFail = 0, nullFail = 0;
            for (AnnihilationBeast b : candidates) {
                int why = acceptReason(selector, b);
                if (why == 1) {
                    dismiss++;
                } else if (why == 2) {
                    if (typeFail < 9999) typeFail++;
                } else if (why == 3) {
                    if (predFail < 9999) predFail++;
                } else if (why == 4) {
                    if (exFail < 9999) exFail++;
                } else if (why == 5) {
                    if (nullFail < 9999) nullFail++;
                }
                if (why != 0) {
                    continue;
                }
                if (seen.add(b)) {
                    list.add(b);
                    added++;
                }
            }
            if (added > 0) {
                cir.setReturnValue(EntitySelector.joinNames(list));
                cir.cancel();
                GuardEvents.reportThrottled("selectorRescue:" + (level == null ? "?" : level.dimension().location()),
                        "[修730 选择器] /say @e 展开时漏了归零兽 ⇒ 已补入 " + added
                                + " 只（全维度/同实例｜原版 isEnabled 过滤掉 " + typeFiltered
                                + " 只，表分叉也绕过）");
            } else {
                // 【修735】added=0 也要留一行：本局（12:48:42）mixin 进了、broad 也过了，
                //   但整局 0 条 [修730] —— 没有这一行就永远分不清是候选空、谓词拒、还是异常。
                GuardEvents.reportThrottled("selectorDiag:" + (level == null ? "?" : level.dimension().location()),
                        "[修735 选择器诊断] broad @e 但没补入｜raw=" + rawList.size()
                                + " 被isEnabled过滤=" + typeFiltered
                                + " 候选=" + candidates.size()
                                + " 拒因[退场=" + dismiss + "/类型=" + typeFail
                                + "/谓词=" + predFail + "/异常=" + exFail + "/空=" + nullFail + "]");
            }
        } catch (Throwable t) {
            SilentWatch.note("SelectorRescueMixin.say", t);
        }
    }

    /** 只看“宽 @e”形状；形状不符就完全放行原逻辑。 */
    private static boolean broad(EntitySelector sel) {
        try {
            if (!sel.includesEntities() || sel.isSelfSelector()) {
                return false;
            }
            int limit = sel.getMaxResults();
            if (limit > 0 && limit != Integer.MAX_VALUE) {
                return false;
            }
            if (field(sel, "f_121120_", "playerName") != null
                    || field(sel, "f_121121_", "entityUUID") != null
                    || Boolean.TRUE.equals(field(sel, "f_121119_", "currentEntity"))
                    || field(sel, "f_121117_", "aabb") != null) {
                return false;
            }
            // 注意：@e 没有 distance 时 range 字段通常不是 null，而是 MinMaxBounds.Doubles.ANY；
            // 旧判据用 “!= null” 会在最普通的 @e 上直接判 false —— 20:43 局 /say @e 没补就是这个原因。
            Object range = field(sel, "f_121115_", "range");
            if (range instanceof MinMaxBounds<?> bounds && !bounds.isAny()) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SelectorRescueMixin.broad", t);
            return false;
        }
    }

    /** 收集候选：LIVE ∪ ACTIVE ∪ 该维度命令面（只登记引用，不 new/不换 UUID）。 */
    private static void collectCandidates(ServerLevel level, List<AnnihilationBeast> out,
                                          IdentityHashMap<AnnihilationBeast, Boolean> seen) {
        try {
            if (level == null) {
                return;
            }
            for (AnnihilationBeast b : AnnihilationBeast.rescueCandidates(level)) {
                if (b != null && seen.put(b, Boolean.TRUE) == null) {
                    out.add(b);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SelectorRescueMixin.collect", t);
        }
    }

    /**
     * 类型测试与 predicate 都过才补；返回原因码便于诊断。
     *
     * @return 0=可补，1=已显式退场，2=类型测试不过，3=predicate 不过，4=异常，5=空
     */
    private static int acceptReason(EntitySelector sel, AnnihilationBeast b) {
        try {
            // 【修734】不用 isRemoved()/removalReason 卡：第三方刚写进移除态的那一瞬间，
            //   用户看到的仍是“/say @e 少了它”。真正该排除的只有**用户显式退场**。
            if (b == null) {
                return 5;
            }
            if (b.dismissedExplicitly()) {
                return 1;
            }
            Object type = field(sel, "f_121122_", "type");
            if (type instanceof EntityTypeTest<?, ?> test) {
                @SuppressWarnings("rawtypes")
                EntityTypeTest raw = test;
                if (raw.tryCast(b) == null) {
                    return 2;
                }
            }
            Object pred = field(sel, "f_121114_", "predicate");
            if (pred instanceof Predicate<?> p) {
                @SuppressWarnings("unchecked")
                Predicate<Entity> predicate = (Predicate<Entity>) p;
                return predicate.test(b) ? 0 : 3;
            }
            return 0;
        } catch (Throwable t) {
            SilentWatch.note("SelectorRescueMixin.accept", t);
            return 4;
        }
    }

    /** 原版 Part.toComponent 的第二道过滤（isEnabled）；判不出来按“没过滤”处理，保持原版语义。 */
    private static boolean typeEnabled(Entity e, CommandSourceStack source) {
        try {
            return e == null || e.getType() == null || e.getType().isEnabled(source.enabledFeatures());
        } catch (Throwable t) {
            SilentWatch.note("SelectorRescueMixin.typeEnabled", t);
            return true;
        }
    }

    private static EntitySelector selectorOf(Object part) {
        try {
            if (PART_SELECTOR == null) {
                for (String n : new String[]{"f_96854_", "selector"}) {
                    try {
                        Field f = MessageArgument.Part.class.getDeclaredField(n);
                        f.setAccessible(true);
                        PART_SELECTOR = f;
                        break;
                    } catch (NoSuchFieldException ignored) { /* 换下一个候选名 */ com.terminalbane.core.SilentWatch.note("mixin:SelectorRescueMixin#1", ignored);}
                }
            }
            Object v = PART_SELECTOR == null ? null : PART_SELECTOR.get(part);
            return v instanceof EntitySelector s ? s : null;
        } catch (Throwable t) {
            SilentWatch.note("SelectorRescueMixin.selector", t);
            return null;
        }
    }

    private static Object field(Object owner, String... names) {
        try {
            for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (String n : names) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f.get(owner);
                    } catch (NoSuchFieldException ignored) { /* 换下一个候选名/上一层 */ com.terminalbane.core.SilentWatch.note("mixin:SelectorRescueMixin#2", ignored);}
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SelectorRescueMixin.field", t);
        }
        return null;
    }
}
