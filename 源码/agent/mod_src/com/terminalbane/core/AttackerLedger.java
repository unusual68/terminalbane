package com.terminalbane.core;

/**
 * 【第32轮修154】攻击者账本（通用做法：外部防打击实现AttackerKillTransformer 的“记账”面）。
 *
 * <p>记录“谁攻击了我方玩家”（类型 / 显示名 / 次数 / 首末时间）—— 情报向：供【体检】显示、
 * 为反击 / 压制提供依据。
 * <p>内存级（会话）；上限 64 条；一切 try/catch。
 */
public final class AttackerLedger {

    private AttackerLedger() {
    }

    /** 一条记录。 */
    public static final class Entry {
        public final String type;
        public final String name;
        public int count;
        public final long firstMs;
        public long lastMs;

        Entry(String type, String name, long now) {
            this.type = type;
            this.name = name;
            this.count = 1;
            this.firstMs = now;
            this.lastMs = now;
        }
    }

    private static final java.util.Map<String, Entry> LEDGER = new java.util.concurrent.ConcurrentHashMap<>();

    /** 【654f】该 UUID 是否在账本里（供 /tbk retaliate 精确反击）。 */
    public static boolean contains(java.util.UUID id) {
        try {
            return id != null && LEDGER.containsKey(id.toString());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【第32轮修154】记一次攻击（由 BaneGuard 在被攻击时调用；攻击者可为任意实体）。 */
    public static void record(net.minecraft.world.entity.Entity attacker) {
        try {
            if (!BaneConfig.attackerLedger || attacker == null) {
                return;
            }
            String id = null;
            try {
                id = attacker.getStringUUID();
            } catch (Throwable ignored) {
            }
            if (id == null || id.isEmpty()) {
                id = "cls:" + attacker.getClass().getName();
            }
            long now = TrustedClock.monoMillis();
            Entry e = LEDGER.get(id);
            if (e == null) {
                String name = "";
                try {
                    name = attacker.getName().getString();
                } catch (Throwable ignored) {
                }
                e = new Entry(attacker.getClass().getSimpleName(), name, now);
                if (LEDGER.size() > 64) {
                    // 【修1055】超限淘汰**最旧**一条，不再整表清空：整表清空会把多攻击者的
                    //   累计计数一起归零（W3 行为判据 ≥2 永远凑不齐、反击目标也丢失）。
                    String oldest = null;
                    long oldestMs = Long.MAX_VALUE;
                    for (java.util.Map.Entry<String, Entry> en : LEDGER.entrySet()) {
                        if (en.getValue().lastMs < oldestMs) {
                            oldestMs = en.getValue().lastMs;
                            oldest = en.getKey();
                        }
                    }
                    if (oldest != null) {
                        LEDGER.remove(oldest);
                    }
                }
                LEDGER.put(id, e);
            } else {
                e.count++;
                e.lastMs = now;
            }
            GuardEvents.reportThrottled("atk:" + id,
                    "攻击者账本：" + (e.name.isEmpty() ? e.type : e.name) + "（" + e.type + "）累计 " + e.count + " 次攻击你");
            // 【修335-W3 行为面判据】（红队推演 W3）不看类型、只看**行为**：
            //   对手完全可以把实体"换成普通原版类型"来躲开静态判据（类型/包名/来源）——
            //   但"它打过我"是行为事实 ⇒ 第三方来源的实体累计攻击 ≥2 次，就按行为拉进清场名单。
            try {
                if (e.count >= 2) {
                    Class<?> acls = attacker.getClass();
                    // ★修333 编译修正：mod 侧 ClassOrigin 的签名是 fromMods(Class) / fromWritable(Class)
                    //（不是 ProtectionDomain —— 那是 agent 侧副本的写法）
                    // 【修1055】先排除自家类：我方实体（假玩家/野兽溅射）打玩家也是行为事实，
                    //   但绝不能把自己的类型拉进清场名单。
                    boolean third = !ClassOrigin.isSelfClass(acls)
                            && (ClassOrigin.fromMods(acls) || ClassOrigin.fromWritable(acls));
                    if (third) {
                        String cn = acls.getName();
                        TypePurge.sweepType(cn, 300000L);
                        GuardEvents.reportThrottled("w3beh:" + cn,
                                "[修335-W3 行为面判据] " + cn + " 累计攻击你 " + e.count
                                        + " 次 ⇒ 已按行为拉进清场名单（5 分钟，可在「清除禁生成」解禁）");
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("AttackerLedger.behavior", t);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修154】摘要（按次数降序，最多 max 条；空 = 无）。 */
    public static String summary(int max) {
        try {
            if (LEDGER.isEmpty()) {
                return "";
            }
            java.util.List<Entry> list = new java.util.ArrayList<>(LEDGER.values());
            list.sort((a, b) -> Integer.compare(b.count, a.count));
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (Entry e : list) {
                if (n++ >= max) {
                    break;
                }
                sb.append(e.name.isEmpty() ? e.type : e.name).append(" x").append(e.count).append(" ");
            }
            return sb.toString().trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 【第32轮修154】清空（体检“清理”用）。 */
    public static int clear() {
        int n = LEDGER.size();
        LEDGER.clear();
        return n;
    }
}