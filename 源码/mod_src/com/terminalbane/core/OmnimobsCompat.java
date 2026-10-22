package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 【兼容补丁 v2 · 2026-10-17】**omnimobs 的同步数据 accessor 兼容层**。
 *
 * <p><b>故障现场（实机栈）</b>：
 * <pre>
 * Couldn't place player in world
 * NullPointerException: Cannot invoke "SynchedEntityData.m_135015_()" because "p_135373_" is null
 *   at LivingEntity.handler$zzf000$addModSyncedData      ← omnimobs（0.3.5.3）
 *   at LivingEntity.&lt;init&gt; → ServerPlayer.&lt;init&gt; → 登录
 * </pre>
 *
 * <p><b>机制（反编译确认）</b>：他们的 accessor 由
 * {@code @Inject(method="<clinit>", at=TAIL)} 的 {@code defineSyncedDataIds}
 * 通过 {@code SynchedEntityData.m_135353_(LivingEntity.class, FLOAT)} 分配并写进
 * {@code GetHealthModifyUtil.DATA_MODIFY_GET_HEALTH_DELTA}。该注入偶尔没跑到（与其它
 * mixin/转换器的加载顺序相关）⇒ 字段为 null ⇒ 他们的 {@code addModSyncedData} 登录必崩。
 *
 * <p><b>v2 为什么不再自己 {@code defineId}</b>：v1 由我们分配 accessor，但实测撞出
 * {@code IllegalArgumentException: Duplicate id value for 15} —— 说明我们这一侧拿到的
 * {@code SynchedEntityData} 与游戏实际使用的 id 空间不一致（类加载器隔离）。
 * <b>正确做法是触发他们自己的 helper</b>（它在正确 id 空间里分配）。helper 的方法体
 * 完全不用 {@code CallbackInfo} 参数，因此可以传 {@code null} 直接调用。
 *
 * <p><b>v3（2026-10-18）· 默认关闭</b>：实测无论"自己分配"还是"调他们的 helper"，
 * 都可能撞出 {@code Duplicate id value}（我们侧与游戏侧的 id 空间不一致）⇒ 主修复已改为
 * **agent 侧把 4 个 handler 封成空方法**（{@code omnimobsHandlerSeal}，默认开）。
 * 本类保留作实验开关；{@code omnimobsCompat} 默认 false。
 *
 * <p><b>纪律</b>：开关、台账（{@code ActionLedger}）、逃生（关开关=完全不动手）。
 */
public final class OmnimobsCompat {

    private static final String HOLDER = "flashfur.omnimobs.util.GetHealthModifyUtil";
    private static final String FIELD = "DATA_MODIFY_GET_HEALTH_DELTA";
    /** 他们注入到 {@code LivingEntity} 里的 helper 名字后缀（Mixin 会给它加 {@code handler$xxxxxx$} 前缀）。 */
    private static final String HELPER_SUFFIX = "$defineSyncedDataIds";

    private static volatile boolean done;

    private OmnimobsCompat() {
    }

    /** 幂等；未装 omnimobs / 开关关闭 / 字段已非 null 时什么都不做。 */
    public static void ensureAccessor() {
        if (done || !BaneConfig.omnimobsCompat) {
            return;
        }
        done = true;
        try {
            Field f = holderField();
            if (f == null) {
                return;   // 没装 omnimobs
            }
            if (f.get(null) != null) {
                return;   // 对方的 <clinit> 注入跑到了 ⇒ 不插手
            }
            // 【v2 · 关键顺序】先**强制初始化** LivingEntity：调用静态方法会先跑 `<clinit>`，
            //   他们的 TAIL 注入就在里面 —— 多数情况下到这一步字段已经被写好了。
            try {
                Class.forName("net.minecraft.world.entity.LivingEntity", true,
                        net.minecraft.world.entity.LivingEntity.class.getClassLoader());
            } catch (Throwable ignored) {
                /* 允许：初始化失败就走下面的手动 helper */
                SilentWatch.count("OmnimobsCompat.init", ignored);
            }
            if (f.get(null) != null) {
                ActionLedger.record("omnimobsCompat", "已通过强制 <clinit> 触发 omnimobs 的同步数据初始化");
                return;
            }
            // 仍为空 ⇒ 他们的 <clinit> 注入确实没跑到：**手动调用他们的 helper**（正确 id 空间）
            if (invokeTheirHelper()) {
                if (f.get(null) != null) {
                    ActionLedger.record("omnimobsCompat",
                            "已手动触发 omnimobs 的 defineSyncedDataIds（补建 sync accessor 成功）");
                    GuardEvents.reportThrottled("omnimobsCompat",
                            "【兼容】已补触发 omnimobs 的同步数据初始化（防登录崩）");
                    return;
                }
            }
            // 触发不到/触发后仍为空 ⇒ **不自己分配 id**（v1 的教训：会 Duplicate id）
            ActionLedger.record("omnimobsCompatFailed",
                    "omnimobs 的 defineSyncedDataIds 未找到或未生效（不自行分配 accessor，防 id 冲突）");
            SilentWatch.count("OmnimobsCompat.helper");
        } catch (Throwable t) {
            SilentWatch.note("OmnimobsCompat", t);
        }
    }

    /** 取他们的 holder 字段（多个候选 loader；拿不到返回 null）。 */
    private static Field holderField() {
        try {
            Class<?> holder = null;
            ClassLoader own = OmnimobsCompat.class.getClassLoader();
            ClassLoader[] cands = new ClassLoader[]{
                    net.minecraft.world.entity.LivingEntity.class.getClassLoader(),
                    Thread.currentThread().getContextClassLoader(),
                    own
            };
            for (int i = 0; i < cands.length && holder == null; i++) {
                ClassLoader cl = cands[i];
                if (cl == null) {
                    continue;
                }
                try {
                    holder = Class.forName(HOLDER, false, cl);
                } catch (Throwable ignored) {
                    /* 允许：换下一个 loader */
                    SilentWatch.count("OmnimobsCompat.loader", ignored);
                }
            }
            if (holder == null) {
                return null;
            }
            Field f = holder.getDeclaredField(FIELD);
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            /* 允许：字段/类不可见按"未安装"处理 */
            return null;
        }
    }

    /**
     * 触发 {@code LivingEntity} 里由他们 Mixin 注入的 {@code handler$xxxxxx$defineSyncedDataIds}。
     *
     * <p>方法体不使用 {@code CallbackInfo} 参数 ⇒ 传 {@code null} 安全。
     * 返回 true 表示"找到并调用成功"（字段是否被写上由调用方复核）。
     */
    private static boolean invokeTheirHelper() {
        try {
            Method[] ms = net.minecraft.world.entity.LivingEntity.class.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (m == null || m.getName() == null || !m.getName().endsWith(HELPER_SUFFIX)) {
                    continue;
                }
                if (m.getParameterCount() != 1) {
                    continue;
                }
                m.setAccessible(true);
                m.invoke(null, new Object[]{null});
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("OmnimobsCompat.invoke", t);
        }
        return false;
    }
}
