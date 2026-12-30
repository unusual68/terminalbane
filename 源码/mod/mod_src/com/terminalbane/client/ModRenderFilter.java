package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.ClassOrigin;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1116】**模组生物渲染屏蔽**的统一判据。
 *
 * <p>用户目标：一键把"对手 mod 的生物"从画面里拿掉（模型/名牌），只影响客户端渲染，
 * 不动服务端实体、不影响碰撞与攻击判定（还能盲打，只是看不见）。
 *
 * <p>判据两条取并集，任一命中即隐藏：
 * <ol>
 *   <li>实体 {@code EntityType} 的注册命名空间既不是 {@code minecraft} 也不是 {@code terminalbane}；</li>
 *   <li>实体类的 code source 落在 {@code /mods/} 下（覆盖"原版注册名 + 自定义实体类"的写法）。</li>
 * </ol>
 *
 * <p>白名单（永不隐藏）：{@link Player}（含第三方玩家子类）、{@code com.terminalbane.*} 与
 * {@code ClassOrigin.isSelfClass} 认定的我方类（召唤物/傀儡/归零兽必须看得见）。
 *
 * <p>性能：每帧每实体一次，判据全部走缓存（{@link ClassOrigin#fromMods} 有 SRC_CACHE），
 * 只在开关打开时才执行。
 */
public final class ModRenderFilter {

    private ModRenderFilter() {
    }

    /** 累计隐藏次数（自检/面板读）。 */
    public static final AtomicLong HIDDEN = new AtomicLong();

    /** true = 这一帧不要画它（计入 {@link #HIDDEN}）。 */
    public static boolean hidden(Entity e) {
        if (!peek(e)) {
            return false;
        }
        HIDDEN.incrementAndGet();
        return true;
    }

    /**
     * 【修1117】与 {@link #hidden(Entity)} 同判据，但<b>不计数</b>。
     *
     * <p>给血条这类"每帧都要问一次"的调用方用：{@code hidden()} 每帧每实体都会 +1，
     * 血条再调一遍会把 {@code HIDDEN} 刷成纯噪声，失去自检意义。
     */
    public static boolean peek(Entity e) {
        try {
            if (e == null || !BaneConfig.hideModMobRender) {
                return false;
            }
            // 玩家永远可见（真人/假玩家/第三方玩家子类都不隐藏）
            if (e instanceof Player) {
                return false;
            }
            Class<?> c = e.getClass();
            String cn = c.getName();
            // 我方实体：召唤物、傀儡、归零兽、裸靶……必须看得见
            if (cn != null && cn.startsWith("com.terminalbane.")) {
                return false;
            }
            if (ClassOrigin.isSelfClass(c)) {
                return false;
            }
            // ① 注册命名空间
            try {
                EntityType<?> t = e.getType();
                ResourceLocation key = t == null ? null : BuiltInRegistries.ENTITY_TYPE.getKey(t);
                if (key != null) {
                    String ns = key.getNamespace();
                    if ("minecraft".equals(ns) || "terminalbane".equals(ns)) {
                        // 原版/我方命名空间：仍允许第 ② 条兜底（原版名 + mod 类的情况很少，但保留）
                        if (!ClassOrigin.fromMods(c)) {
                            return false;
                        }
                        return true;
                    }
                    return true;
                }
            } catch (Throwable ignored) {
                /* 允许：注册表读不到时退回类来源判据 */
            }
            // ② 类来源
            if (ClassOrigin.fromMods(c)) {
                return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
