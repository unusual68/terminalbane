package com.terminalbane.core;

/**
 * 【车B-2】**写面字段总表**：处决/移除链直接写的实体字段，只在这里登记一次。
 *
 * <p>背景（红队 V05）：方法闸（setHealth/setRemoved）挡不住反射/VarHandle/Unsafe 直接写字段；
 * 各处又各自硬编码字段名数组（RemovedStateSeal 的 "removalReason"/"f_146795_" 等），
 * 改一处漏一处。这里收成唯一表，写入口引用常量；新增字段必须先进本表。
 *
 * <p>边界（诚实）：本类只是**唯一真源**，不做运行期拦截；对第三方 PUTFIELD 的字节码拦截
 * 属于车 D 的 agent 工作。
 */
public final class WriteSurface {

    /** 移除原因（Entity.removalReason）。 */
    public static final String[] REMOVAL_REASON = {"removalReason", "f_146795_"};
    /** 死亡标记（LivingEntity.dead）。 */
    public static final String[] DEAD = {"dead", "f_20890_"};
    /** 死亡计时（LivingEntity.deathTime）。 */
    public static final String[] DEATH_TIME = {"deathTime", "f_20919_"};

    private WriteSurface() {
    }

    /** 名字是否属于受保护写面（供审计/测试用；Mojang 名与 SRG 名都认）。 */
    public static boolean isProtectedName(String name) {
        if (name == null) {
            return false;
        }
        return contains(REMOVAL_REASON, name) || contains(DEAD, name) || contains(DEATH_TIME, name);
    }

    private static boolean contains(String[] arr, String name) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i].equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** 自证行片段。 */
    public static String summary() {
        return "写面=" + (REMOVAL_REASON.length + DEAD.length + DEATH_TIME.length) + "字段";
    }
}
