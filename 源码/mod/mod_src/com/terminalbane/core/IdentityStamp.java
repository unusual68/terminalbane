package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

/**
 * 【修974】**身份印章：把"这是我方实体"写进实体自己身上**。
 *
 * <h2>为什么不再只靠表</h2>
 * 原来"这是不是我方实体"全靠 {@code SPAWNED / BARE / OwnedFakePlayer.INSTANCES} 这些**外部表**。
 * 对手只要动一次对象（detach / 换类 / 清表 / 触发 GC 回收弱引用），表就失配 ——
 * 11-27 16:17 局的"假人右键打不开背包"就是这一类（{@code isOurs=false} 但 {@code isBare=true}）。
 *
 * <h2>判据</h2>
 * 在实体自己的 {@code getPersistentData()} 里写 {@code tb.own}（种类）与 {@code tb.sig}（签名）。
 * 签名 = 本进程随机盐 + 实体 UUID + 种类 的 UUIDv3；盐只存在内存里 ⇒ **对手无法离线预计算**，
 * 重启后旧签名也自然失效（不跨档伪造）。表全丢也照样认得出。
 *
 * <h2>边界（诚实）</h2>
 * <ul>
 *   <li>只在**服务端**有效：客户端拿不到 persistentData（也不会同步），所以那边仍走原有表判据；</li>
 *   <li>只是把"识别"从外部表搬到实体自身，**不放宽任何攻击/处决语义**；</li>
 *   <li>写一次即可（{@link #stamp} 幂等）；不每 tick 刷新，避免 NBT 反复脏化。</li>
 * </ul>
 */
public final class IdentityStamp {

    /** 本进程随机盐（重启即变；对手无法跨进程伪造）。 */
    private static final String SALT = java.util.UUID.randomUUID().toString();

    private static final String KEY_KIND = "tb.own";
    private static final String KEY_SIG = "tb.sig";

    private IdentityStamp() {
    }

    private static String sign(java.util.UUID id, String kind) {
        return java.util.UUID.nameUUIDFromBytes(
                ("terminalbane-owned:" + SALT + ":" + (id == null ? "?" : id.toString()) + ":" + kind)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    /** 给自己人盖章（幂等；已盖过就不重复写，避免 NBT 反复脏化）。 */
    public static void stamp(Entity e, String kind) {
        try {
            if (e == null) {
                return;
            }
            String k = kind == null ? "?" : kind;
            net.minecraft.nbt.CompoundTag tag = e.getPersistentData();
            if (tag.contains(KEY_KIND) && k.equals(tag.getString(KEY_KIND))
                    && sign(e.getUUID(), k).equals(tag.getString(KEY_SIG))) {
                return;   // 已经是对的，不重写
            }
            tag.putString(KEY_KIND, k);
            tag.putString(KEY_SIG, sign(e.getUUID(), k));
        } catch (Throwable ignored) {
            /* 允许：盖章失败就继续用旧判据 */
        }
    }

    /** 这个实体身上有没有**有效**印章。 */
    public static boolean stamped(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            net.minecraft.nbt.CompoundTag tag = e.getPersistentData();
            if (!tag.contains(KEY_KIND)) {
                return false;
            }
            String kind = tag.getString(KEY_KIND);
            return sign(e.getUUID(), kind).equals(tag.getString(KEY_SIG));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 印章种类（没有 ⇒ 空串）。 */
    public static String kindOf(Entity e) {
        try {
            if (!stamped(e)) {
                return "";
            }
            return e.getPersistentData().getString(KEY_KIND);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 一行摘要（现场按钮/自检用）。 */
    public static String line() {
        return "身份印章=启用";
    }
}
