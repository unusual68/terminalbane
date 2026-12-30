package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerPlayer;

/**
 * 【修1098】**因果戳**：给实体拍一张"带时间戳的字段指纹"，之后再比对，输出"谁动了什么"。
 *
 * <h2>为什么它比回溯锚更值钱</h2>
 * 所有字段类（{@link FieldIsolation} / {@link StaticFieldSentinel} / {@link FieldBacktrack}）
 * 都卡在同一个地方：<b>分不清某个变化是我方写的，还是对手写的</b>。
 * {@code FieldIsolation} 的类注释写得很直白——"无来源判据时回写会误伤用户操作"，所以它默认只告警。
 * 本类不假装能读心，而是给出一条<b>可验证的推断</b>：
 * <ul>
 *   <li>{@link HealthFieldProbe#WRITES} 是"我方写过血"的计数器（只有 {@code setHealth} 类路径会加）；</li>
 *   <li>如果窗口内它<b>没涨</b>，而 {@code health} 字段变了 ⇒ 高置信外源（血量只能被"写"改变）；</li>
 *   <li>如果它涨了 ⇒ 标"我方写过"，不下结论（可能是我方写的，也可能是对手在我方动作后补刀）。</li>
 * </ul>
 * 其余字段（phase / shield / reviveTimer）我方没有计数器，只能标"未知"，不硬编归因。
 *
 * <h2>边界</h2>
 * 只读，不写任何字段；指纹只在内存，不落盘；每目标一份，最多 32 个目标；
 * 与 {@link FieldAnchor} 共用字段枚举（同一套黑名单），保证两边看到的"字段"是同一批。
 */
public final class FieldStamp {

    /** 一张指纹。 */
    static final class Print {
        final long at;
        final String cls;
        final Map<String, Object> vals;
        /** 全局写血计数（留作参考；【修1099】判据已改为按目标，不用这个）。 */
        final long writes;
        /** 【修1099】<b>这一只</b>目标的写血计数——归因判据。 */
        final long targetWrites;
        /** 【修1099】目标 UUID：diff 时用它取该目标的最新计数。 */
        final UUID uuid;
        final int nbtSize;
        /**
         * 拍指纹时的 API 血量（{@code getHealth()}）。
         *
         * <p>为什么不按字段名找 {@code health}：1.20.1 已经<b>没有</b> {@code float health}
         * 这个字段了——血量存在 {@code SynchedEntityData} 的 {@code DataItem} 里
         * （{@code getHealth()} 直接读数据项，{@code javap -c} 实证）。按字段名找在实机
         * 永远不命中，只会变成新的假绿。这里读 API 值：不依赖字段名，而且这就是玩家看到的血。
         */
        final float apiHealth;
        final boolean living;
        /** 【修1099】拍指纹时的换类纪元：变了就说明"字段全部消失"是换类导致，不是对手删字段。 */
        final long epoch;

        Print(long at, String cls, Map<String, Object> vals, long writes, long targetWrites,
              UUID uuid, int nbtSize, float apiHealth, boolean living, long epoch) {
            this.at = at;
            this.cls = cls;
            this.vals = vals;
            this.writes = writes;
            this.targetWrites = targetWrites;
            this.uuid = uuid;
            this.nbtSize = nbtSize;
            this.apiHealth = apiHealth;
            this.living = living;
            this.epoch = epoch;
        }
    }

    private static final int MAX_TARGETS = 32;

    private static final Map<UUID, Print> BOOK = new ConcurrentHashMap<UUID, Print>();

    private FieldStamp() {
    }

    /**
     * 第一次右键：拍指纹；已有指纹：比对并输出报告（指纹保留，可反复比）。
     */
    public static String stampOrDiff(ServerPlayer sp, Entity target) {
        if (!BaneConfig.fieldStamp) {
            return "§c[因果戳] 已在配置中关闭（fieldStamp=false）";
        }
        if (target == null) {
            return "§c[因果戳] 没有目标：请对准一个生物右键。";
        }
        Print old = BOOK.get(target.getUUID());
        if (old == null) {
            return stamp(target);
        }
        return diff(target, old);
    }

    /** 拍一张新指纹（覆盖旧指纹）。 */
    public static String stamp(Entity target) {
        try {
            Map<String, Object> vals = new LinkedHashMap<String, Object>();
            List<Field> fields = FieldAnchor.fieldsOf(target.getClass());
            for (int i = 0; i < fields.size(); i++) {
                Field f = fields.get(i);
                try {
                    Object v = f.get(target);
                    if (v == null) {
                        continue;
                    }
                    vals.put(f.getDeclaringClass().getSimpleName() + "#" + f.getName(), v);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            if (BOOK.size() >= MAX_TARGETS && !BOOK.containsKey(target.getUUID())) {
                trim();
            }
            int nbt = 0;
            try {
                nbt = target.getPersistentData() == null ? 0 : target.getPersistentData().size();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            boolean living = target instanceof net.minecraft.world.entity.LivingEntity;
            float hp = living ? ((net.minecraft.world.entity.LivingEntity) target).getHealth() : Float.NaN;
            UUID id = target.getUUID();
            BOOK.put(id, new Print(TrustedClock.monoMillis(), target.getClass().getName(),
                    vals, HealthFieldProbe.WRITES.get(), HealthFieldProbe.writesOf(id), id,
                    nbt, hp, living, SwapEpoch.get()));
            return "§b[因果戳] §a指纹已拍｜§f" + target.getType().toShortString()
                    + " §7字段 §e" + vals.size() + " §7· NBT §e" + nbt
                    + " §7｜§f再右键同一目标出差异报告";
        } catch (Throwable t) {
            SilentWatch.note("FieldStamp.stamp", t);
            return "§c[因果戳] 拍指纹失败：" + t.getClass().getSimpleName();
        }
    }

    /** 比对当前值与指纹。 */
    public static String diff(Entity target, Print p) {
        try {
            long now = TrustedClock.monoMillis();
            long windowMs = now - p.at;
            // 【修1099】必须用"这一只"的写血次数：全局 WRITES 在多目标场景下恒 > 0，
            //   会把"对手改血"全部误判成"我方写的"，导致高置信外源永不触发。
            long writeDelta = HealthFieldProbe.writesOf(p.uuid) - p.targetWrites;

            List<String> changed = new ArrayList<String>();
            boolean healthChanged = false;
            // 【修1098】先比 API 血量：不依赖字段名（实机是 SRG 名），且这就是玩家看到的血
            if (p.living && target instanceof net.minecraft.world.entity.LivingEntity le) {
                try {
                    float cur = le.getHealth();
                    if (Float.compare(cur, p.apiHealth) != 0) {
                        healthChanged = true;
                        changed.add("§fapi.health §7" + fmt(Float.valueOf(p.apiHealth))
                                + " §8→ §f" + fmt(Float.valueOf(cur)));
                    }
                } catch (Throwable ignored) {
                    /* 允许：getHealth 被 override 成抛异常也继续比字段 */
                }
            }
            for (Map.Entry<String, Object> en : p.vals.entrySet()) {
                String key = en.getKey();
                Object oldV = en.getValue();
                try {
                    Field f = find(target.getClass(), key);
                    if (f == null) {
                        changed.add(key + " §8(字段已消失)");
                        continue;
                    }
                    Object cur = f.get(target);
                    if (java.util.Objects.equals(oldV, cur)) {
                        continue;
                    }
                    changed.add("§f" + key + " §7" + fmt(oldV) + " §8→ §f" + fmt(cur));
                } catch (Throwable ignored) {
                    /* 允许：单字段比对失败跳过 */
                }
            }
            int nbtNow = 0;
            try {
                nbtNow = target.getPersistentData() == null ? 0 : target.getPersistentData().size();
            } catch (Throwable ignored) {
                /* 允许 */
            }

            StringBuilder sb = new StringBuilder();
            sb.append("§b[因果戳] §f").append(target.getType().toShortString())
                    .append(" §7窗口 §e").append(windowMs / 1000.0D).append("s")
                    .append(" §7· 变化 §e").append(changed.size()).append("§7 项")
                    .append(" §7· 我方写血 §e").append(writeDelta).append("§7 次");
            if (nbtNow != p.nbtSize) {
                sb.append(" §7· NBT §e").append(p.nbtSize).append("→").append(nbtNow);
            }
            if (changed.isEmpty()) {
                sb.append("\n§7字段与指纹一致（没被改，或改完又改回去了）。");
                return sb.toString();
            }
            changed.sort(Comparator.naturalOrder());
            int shown = Math.min(8, changed.size());
            for (int i = 0; i < shown; i++) {
                sb.append("\n§8· ").append(changed.get(i));
            }
            if (changed.size() > shown) {
                sb.append("\n§8· …另有 ").append(changed.size() - shown).append(" 项");
            }
            // 【修1099】换类后旧 Field 对不上新类，会表现为"全部字段已消失"——先说清楚，别误判
            if (p.epoch != SwapEpoch.get()) {
                sb.append("\n§e⇒ 指纹拍于换类前（纪元 ").append(p.epoch).append(" → ")
                        .append(SwapEpoch.get()).append("）：\"字段已消失\"是换类所致，不是对手删字段");
            }
            // 归因：只对 health 下硬结论（它只能被"写"改变）
            if (healthChanged && writeDelta <= 0L) {
                sb.append("\n§c⇒ health 变了但我方一次没写 ⇒ §l高置信外源§r§c（对手直写字段/物品效果）");
            } else if (healthChanged) {
                sb.append("\n§e⇒ health 变了，窗口内我方写过 ").append(writeDelta)
                        .append(" 次 ⇒ 不能排除我方动作，需对照台账");
            } else if (writeDelta <= 0L) {
                sb.append("\n§e⇒ 窗口内我方无写血动作；这些字段不是血量，归因未知（标 §fext?§e 更稳妥）");
            }
            return sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("FieldStamp.diff", t);
            return "§c[因果戳] 比对失败：" + t.getClass().getSimpleName();
        }
    }

    /** 右键空气：清掉该玩家的……这里按实体清不方便，改为清空全部（工具类，代价可接受）。 */
    public static String clearAll(ServerPlayer sp) {
        int n = BOOK.size();
        BOOK.clear();
        return "§7[因果戳] 已清空 " + n + " 份指纹。";
    }

    public static String line() {
        return "因果戳=" + (BaneConfig.fieldStamp ? "开" : "关") + "/存" + BOOK.size();
    }

    // ---------------------------------------------------------------- 内部

    /** 按 "类简名#字段名" 找回 Field（同名遮蔽时以子类为准）。 */
    private static Field find(Class<?> c, String key) {
        int i = key.indexOf('#');
        String cls = i < 0 ? "" : key.substring(0, i);
        String name = i < 0 ? key : key.substring(i + 1);
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            if (!cls.isEmpty() && !k.getSimpleName().equals(cls)) {
                continue;
            }
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
                /* 允许：继续向父类找 */
            }
        }
        return null;
    }

    private static String fmt(Object v) {
        if (v instanceof Float f) {
            return String.format(java.util.Locale.ROOT, "%.3f", f.floatValue());
        }
        if (v instanceof Double d) {
            return String.format(java.util.Locale.ROOT, "%.3f", d.doubleValue());
        }
        return String.valueOf(v);
    }

    private static void trim() {
        try {
            UUID oldest = null;
            long at = Long.MAX_VALUE;
            for (Map.Entry<UUID, Print> en : BOOK.entrySet()) {
                if (en.getValue().at < at) {
                    at = en.getValue().at;
                    oldest = en.getKey();
                }
            }
            if (oldest != null) {
                BOOK.remove(oldest);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }
}
