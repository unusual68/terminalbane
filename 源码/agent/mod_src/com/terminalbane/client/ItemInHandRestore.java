package com.terminalbane.client;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;

/**
 * 【修393 · 修392 的扩充】渲染宿主字段写回（组合式接管的反刀）。
 *
 * <p><b>治什么</b>：修391 的「接管反转」只能治**继承式**接管（删 override）；若对手改用**字段替换**
 * （把 {@code Minecraft.entityRenderDispatcher} / {@code Minecraft.levelRenderer} /
 * {@code GameRenderer.itemInHandRenderer} 换成自己的子类实例），删 override 一点用没有。
 *
 * <p><b>刀法（表驱动 + 类型扫描）</b>：对每对「宿主类 → 字段类型」：
 * <ol>
 *   <li>在宿主类的 {@code declaredFields} 里**按类型**找字段（**不看字段名** ⇒ 完全免疫 SRG，铁律⑤的安全解法）；</li>
 *   <li>首次读到「类型恰好等于原版类」的实例 ⇒ 记为**基准实例**（若首次看到的就是子类实例，则不记基准、
 *       永不写回 —— 保守，防把对手的对象当基准）；</li>
 *   <li>之后每 2 秒比对：字段当前值 != 基准 ⇒ **反射写回基准实例**（只写回缓存过的原版实例，不 new 对象）；</li>
 *   <li>★**final 字段只记账不写回**：{@code Modifier.isFinal} 为真时（如 {@code entityRenderDispatcher}）
 *       不冒险用 Unsafe 去改 final，改为告警 + 建议配合 agent 侧反转其 override。</li>
 * </ol>
 *
 * <p>当前表：{@code Minecraft→EntityRenderDispatcher}、{@code Minecraft→LevelRenderer}、
 * {@code GameRenderer→ItemInHandRenderer}。2 秒一轮，由 {@link PlayerRendererRestore} 的同一 ticker 驱动；
 * 全程 try/catch；开关沿用 {@code BaneConfig.hudRescue}。
 */
public final class ItemInHandRestore {

    private static final AtomicLong WRITES = new AtomicLong();
    private static final AtomicLong REPLACED_FINAL = new AtomicLong();
    private static final AtomicLong GAME_REPLACED = new AtomicLong();
    private static volatile long lastMs;
    private static volatile String lastNote = "";

    /** 基准实例：key = 字段类型 Class。 */
    private static final java.util.Map<Class<?>, Object> BASE = new java.util.concurrent.ConcurrentHashMap<Class<?>, Object>();
    /** 字段缓存：key = 宿主类名 + "|" + 字段类型名。 */
    private static final java.util.Map<String, Field> FIELDS = new java.util.concurrent.ConcurrentHashMap<String, Field>();

    private ItemInHandRestore() {
    }

    /** 宿主→字段类型 表（新增靶子只要在这里加一行）。 */
    private static Object[] table() {
        return new Object[]{
                Minecraft.class, EntityRenderDispatcher.class,
                Minecraft.class, LevelRenderer.class,
                GameRenderer.class, ItemInHandRenderer.class,
        };
    }

    /** 在宿主类里按**类型**找字段（不看名字 ⇒ 免疫 SRG）。 */
    private static Field findFieldByType(Class<?> host, Class<?> want) {
        try {
            String key = host.getName() + "|" + want.getName();
            Field cached = FIELDS.get(key);
            if (cached != null) {
                return cached;
            }
            for (Field f : host.getDeclaredFields()) {
                if (f.getType() == want) {
                    f.setAccessible(true);
                    FIELDS.put(key, f);
                    return f;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 宿主实例（Minecraft / GameRenderer 两种宿主）。 */
    private static Object hostInstance(Minecraft mc, Class<?> hostClass) {
        if (hostClass == Minecraft.class) {
            return mc;
        }
        if (hostClass == GameRenderer.class) {
            return mc.gameRenderer;
        }
        return null;
    }

    /** 每 2 秒一轮。 */
    public static void tick() {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            if (!BaneConfig.hudRescue) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 2000L) {
                return;
            }
            lastMs = now;

            // ① Minecraft.gameRenderer 被换 ⇒ 只记账（构造/缓冲/着色器全在里面，写回风险过高）
            try {
                GameRenderer gr = mc.gameRenderer;
                if (gr != null && gr.getClass() != GameRenderer.class) {
                    GAME_REPLACED.incrementAndGet();
                    lastNote = "GameRenderer 被换=" + gr.getClass().getName();
                    GuardEvents.reportThrottled("iih393gr",
                            "[修393 渲染宿主检测] Minecraft.gameRenderer 用的是 " + gr.getClass().getName()
                                    + "（非原版）⇒ 全局渲染被接管；写回风险过高 ⇒ **只记账**"
                                    + "（配合 agent 侧修391 反转其 override）");
                }
            } catch (Throwable ignored) {
            }

            // ② 表驱动：逐个 (宿主 → 字段类型) 做基准比对 / 写回
            Object[] pairs = table();
            for (int i = 0; i + 1 < pairs.length; i += 2) {
                final Class<?> hostClass = (Class<?>) pairs[i];
                final Class<?> fieldType = (Class<?>) pairs[i + 1];
                try {
                    Object host = hostInstance(mc, hostClass);
                    if (host == null) {
                        continue;
                    }
                    Field f = findFieldByType(hostClass, fieldType);
                    if (f == null) {
                        continue;
                    }
                    Object cur = f.get(host);
                    if (cur == null) {
                        continue;
                    }
                    Object base = BASE.get(fieldType);
                    if (base == null) {
                        // 只在“类型恰好是原版本体”时建立基准（保守：防把对手实例当基准）
                        if (cur.getClass() == fieldType) {
                            BASE.put(fieldType, cur);
                        }
                        continue;
                    }
                    if (cur == base) {
                        continue; // 正常
                    }
                    String simple = fieldType.getSimpleName();
                    if (Modifier.isFinal(f.getModifiers())) {
                        long n = REPLACED_FINAL.incrementAndGet();
                        lastNote = simple + " 被换（final 字段，未写回）";
                        GuardEvents.reportThrottled("iih393final:" + simple,
                                "[修393 渲染字段检测] " + hostClass.getSimpleName() + "." + simple
                                        + " 被换成 " + cur.getClass().getName() + "（第 " + n + " 次）⇒ 该字段是 **final**，"
                                        + "不作 Unsafe 冒险写回 ⇒ 只记账（建议 agent 侧反转其 override）");
                        continue;
                    }
                    f.set(host, base);
                    long n = WRITES.incrementAndGet();
                    lastNote = simple + " 被换 ⇒ 已写回";
                    GuardEvents.reportThrottled("iih393:" + simple,
                            "[修393 渲染字段写回] " + hostClass.getSimpleName() + "." + simple + " 被换成 "
                                    + cur.getClass().getName() + "（第 " + n + " 次）⇒ 已按**类型扫描**定位字段并写回"
                                    + "原版基准实例（不看字段名 ⇒ 免疫 SRG）");
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（core 侧反射读取）。 */
    public static String summary() {
        try {
            long w = WRITES.get();
            long rf = REPLACED_FINAL.get();
            long g = GAME_REPLACED.get();
            if (w == 0 && rf == 0 && g == 0) {
                return "渲染字段=" + (BASE.isEmpty() ? "待基线" : ("正常·基线" + BASE.size() + "项"));
            }
            StringBuilder sb = new StringBuilder("渲染字段=");
            if (w > 0) {
                sb.append("写回").append(w).append("次 ");
            }
            if (rf > 0) {
                sb.append("final被换").append(rf).append("次(只记账) ");
            }
            if (g > 0) {
                sb.append("GameRenderer被换").append(g).append("次 ");
            }
            sb.append(lastNote);
            return sb.toString().trim();
        } catch (Throwable t) {
            return "渲染字段=?";
        }
    }
}