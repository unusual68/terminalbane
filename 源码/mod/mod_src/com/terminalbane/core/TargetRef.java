package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

/**
 * 【20261226 · 真值解析与战斗事务】目标引用：把“这一次打的是谁”从裸 Entity 变成一个可观测、可合并的身份。
 *
 * <p>身份 = 维度 + 实体 UUID（或会话内对象身份）+ 对象身份号 + 实体类 + 解析依据。
 * 同对象的重试共享一个 key；同 UUID 的新副本因为对象身份号不同而不会被误并进旧事务。
 * UUID 只用于展示/跨组件关联，合并/锁表以对象身份为准，避免随机 UUID 目标让表失效。
 */
public final class TargetRef {

    public final String dim;
    public final String uuid;
    public final String cls;
    public final String truthClass;
    public final String truthId;
    public final String evidence;
    public final int identity;
    public final int confidence;
    /** 同一对象在本次会话中的稳定键；只用于事务合并/日志，不作安全判决。 */
    public final String key;

    private TargetRef(String dim, String uuid, String cls, String truthClass, String truthId,
                      String evidence, int identity, int confidence) {
        this.dim = dim;
        this.uuid = uuid;
        this.cls = cls;
        this.truthClass = truthClass;
        this.truthId = truthId;
        this.evidence = evidence;
        this.identity = identity;
        this.confidence = confidence;
        this.key = cls + "#" + identity;
    }

    public static TargetRef capture(Entity target, TruthResolver.Report truth) {
        String dim = "?";
        String uuid = "?";
        String cls = "?";
        if (target != null) {
            try {
                cls = target.getClass().getName();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            try {
                if (target.level() != null) {
                    dim = String.valueOf(target.level().dimension().location());
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            try {
                uuid = String.valueOf(target.getUUID());
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        String tc = truth == null ? "-" : truth.truthClass;
        String ti = truth == null ? "-" : truth.truthId;
        String ev = truth == null ? "-" : truth.evidence;
        int conf = truth == null ? 0 : truth.confidence;
        return new TargetRef(dim, uuid, cls, tc, ti, ev, System.identityHashCode(target), conf);
    }

    /** 一行可写进动作台账/战斗黑匣子的身份摘要（不含换行）。 */
    public String line() {
        return "目标=" + cls + "#" + uuid + "｜对象=" + Integer.toHexString(identity)
                + "｜维度=" + dim + "｜真值=" + truthClass
                + (truthId == null || "-".equals(truthId) ? "" : "#" + truthId)
                + "｜依据=" + evidence + "｜置信=" + confidence;
    }
}
