package com.terminalbane.core;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1091】**NBT 状态键清洗**：字段回溯的「持久数据版」。
 *
 * <h2>为什么需要</h2>
 * Forge 给每个实体挂了一份 {@code getPersistentData()}（存进 {@code ForgeData}，
 * 随区块存档走）。对手 mod 很爱把「复活次数 / 当前阶段 / 护盾值 / 无敌截止时刻」
 * 写在这里：它不在 Java 字段里，反射遍历实体字段永远看不到；但对手每次 tick
 * 读它，值还在，逻辑就还在。
 *
 * <h2>做法</h2>
 * 只对点名对手，5 秒一次，遍历 persistentData 的顶层键（以及一层子 compound）：
 * <ul>
 *   <li>键名命中 revive/resurrect/phase/shield/invuln/immortal/totem 一类语义词；</li>
 *   <li>值是数值 ⇒ 原类型写 0（不删键：删了对手可能 NPE，清零它读到的就是"没有"）；</li>
 *   <li>{@code tb.*} 是我们自己的身份戳，白名单跳过。</li>
 * </ul>
 *
 * <p>边界：键名匹配刻意保守（不做 contains("life") 这种大范围匹配）；
 * 只处理数值与一层 compound，不递归更深；异常全吞。
 */
public final class NbtStateScrub {

    /** 语义命中词（小写匹配）。 */
    private static final String[] WORDS = {
            "revive", "resurrect", "respawn", "undying", "immortal", "invuln", "invulnerab",
            "shield", "barrier", "godmode", "god_mode", "deathcount", "death_count",
            "lives", "life_count", "lifecount", "heal_count", "healcount", "totem",
            "phase", "soul",
    };

    /** 每实体 5 秒一次。 */
    private static final long INTERVAL_MS = 5000L;

    private static final Map<Entity, Long> LAST = new WeakHashMap<Entity, Long>();
    private static final AtomicLong SCRUBBED = new AtomicLong();
    private static final AtomicLong KEYS = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();

    private NbtStateScrub() {
    }

    /** 对单个目标做一轮清洗（内部 5 秒节流）。 */
    public static void scrub(Entity e) {
        if (!BaneConfig.nbtStateScrub || e == null) {
            return;
        }
        long now = System.currentTimeMillis();
        try {
            Long last = LAST.get(e);
            if (last != null && now - last < INTERVAL_MS) {
                return;
            }
            LAST.put(e, now);
        } catch (Throwable ignored) {
            /* 允许：节流表异常就这轮照做 */
        }
        try {
            CompoundTag tag = e.getPersistentData();
            if (tag == null || tag.isEmpty()) {
                return;
            }
            int n = scrubCompound(tag, 0);
            if (n > 0) {
                SCRUBBED.incrementAndGet();
                KEYS.addAndGet(n);
            }
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.count("NbtStateScrub.scrub", t);
        }
    }

    /** 清洗一层（depth 0 顶层，depth 1 子 compound；再深不碰）。 */
    private static int scrubCompound(CompoundTag tag, int depth) {
        int n = 0;
        List<String> keys;
        try {
            keys = new ArrayList<String>(tag.getAllKeys());
        } catch (Throwable ignored) {
            return 0;
        }
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            if (key == null || key.startsWith("tb.")) {
                continue;
            }
            try {
                byte type = tag.getTagType(key);
                if (type == Tag.TAG_COMPOUND) {
                    if (depth < 1) {
                        n += scrubCompound(tag.getCompound(key), depth + 1);
                    }
                    continue;
                }
                if (!suspicious(key)) {
                    continue;
                }
                // 【修1093·审查】按原类型写回：此前统一 putInt 会把 byte/short 键改成 int，
                //   对手若按 Tag.TAG_BYTE 精确读取就找不到键（NPE 或走默认分支），
                //   本想"清零"却变成"删键"，行为不可控。
                if (type == Tag.TAG_BYTE) {
                    tag.putByte(key, (byte) 0);
                    n++;
                } else if (type == Tag.TAG_SHORT) {
                    tag.putShort(key, (short) 0);
                    n++;
                } else if (type == Tag.TAG_INT) {
                    tag.putInt(key, 0);
                    n++;
                } else if (type == Tag.TAG_LONG) {
                    tag.putLong(key, 0L);
                    n++;
                } else if (type == Tag.TAG_FLOAT) {
                    tag.putFloat(key, 0.0F);
                    n++;
                } else if (type == Tag.TAG_DOUBLE) {
                    tag.putDouble(key, 0.0D);
                    n++;
                }
            } catch (Throwable ignored) {
                /* 单个键失败不连累其余 */
            }
        }
        return n;
    }

    private static boolean suspicious(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        for (int i = 0; i < WORDS.length; i++) {
            if (k.contains(WORDS[i])) {
                return true;
            }
        }
        return false;
    }

    /** 一行摘要。 */
    public static String summary() {
        return "NBT清洗=" + SCRUBBED.get() + "/键 " + KEYS.get();
    }

    public static long failed() {
        return FAILED.get();
    }
}
