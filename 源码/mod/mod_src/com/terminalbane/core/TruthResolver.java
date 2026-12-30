package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.UUID;

/**
 * 【20261226 · 目标身份解析】把“这一次打的是谁”统一为可观测的身份。
 *
 * <p>本实现优先只使用 Minecraft 公共实体 API（{@link Entity#getClass()}、{@link Entity#getUUID()}、
 * 维度与对象身份）；仅当通用对象图探针发现附着生命对象时，交给 {@link AttachedStateProbe} 做行为级验证。
 */
public final class TruthResolver {

    /** 一次解析的报表；truth=附着生命对象或 null；kind=ENTITY 表示实体自身，ATTACHED 表示附着对象。 */
    public static final class Report {
        public final Object truth;
        public final String kind;
        public final String truthClass;
        public final String truthId;
        public final String evidence;
        public final int confidence;

        Report(Object truth, String kind, String truthClass, String truthId, String evidence, int confidence) {
            this.truth = truth;
            this.kind = kind;
            this.truthClass = truthClass == null ? "-" : truthClass;
            this.truthId = truthId == null ? "-" : truthId;
            this.evidence = evidence == null ? "-" : evidence;
            this.confidence = confidence;
        }

        public boolean hasExternalTruth() {
            return truth != null;
        }

        public String line() {
            return kind + ":" + truthClass
                    + ("-".equals(truthId) ? "" : "#" + truthId)
                    + "｜依据=" + evidence + "｜置信=" + confidence;
        }
    }

    private TruthResolver() {
    }

    public static Report resolve(Entity target) {
        if (target == null) {
            return new Report(null, "UNRESOLVED", "-", "-", "null-target", 0);
        }
        String cls = "-";
        String uuid = "-";
        try {
            cls = target.getClass().getName();
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            uuid = String.valueOf(target.getUUID());
        } catch (Throwable ignored) {
            /* 允许 */
        }
        // 【20261227】通用附着状态：不按名称，按对象图 + 存活/伤害行为识别（见 AttachedStateProbe）。
        if (target instanceof net.minecraft.world.entity.LivingEntity living) {
            try {
                Object attached = AttachedStateProbe.find(living);
                if (attached != null && AttachedStateProbe.isAlive(attached)) {
                    String ac = "?";
                    try {
                        ac = attached.getClass().getName();
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                    return new Report(attached, "ATTACHED", ac, "-", "attached-state", 75);
                }
            } catch (Throwable t) {
                SilentWatch.note("TruthResolver.attached", t);
            }
            // 【20261227 · 通用做法】实例字段没有附着对象时，查目标模块静态登记表里的对应生命态。
            try {
                Object reg = RegistryLifeProbe.find(living);
                if (reg != null && AttachedStateProbe.isAlive(reg)) {
                    String rc = "?";
                    try {
                        rc = reg.getClass().getName();
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                    return new Report(reg, "ATTACHED", rc, "-", "registry-life", 70);
                }
            } catch (Throwable t) {
                SilentWatch.note("TruthResolver.registryLife", t);
            }
        }
        return new Report(null, "ENTITY", cls, uuid, "entity-self", 100);
    }

    /** 目标附着生命对象的通用 UUID 身份（无附着对象/无 UUID 语义返回 null；不依赖任何第三方名称）。 */
    public static UUID ownerIdOf(Entity target) {
        try {
            if (target instanceof net.minecraft.world.entity.LivingEntity living) {
                java.util.UUID id = AttachedStateProbe.attachedIdentityOf(living);
                if (id == null) {
                    // 【20261227 · 通用做法】附着对象不在实例字段时，读目标自身的“归属 UUID”（ownerId/truthId 等通用命名）。
                    id = RegistryLifeProbe.ownerIdOf(target);
                }
                return id;
            }
        } catch (Throwable t) {
            SilentWatch.note("TruthResolver.ownerIdOf", t);
        }
        return null;
    }

    /** 复核用：附着状态对象是否仍活着；无对象返回 false，读取失败按“仍活着”失败闭合。 */
    public static boolean truthAliveForVerify(Object truth) {
        return truth != null && AttachedStateProbe.isAlive(truth);
    }
}
