package com.terminalbane.core;

import java.util.UUID;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【修1008】`/tbk verify <uuid|#id>`：把"五条完成标准"里**能在服务端断言的部分**做成一条命令。
 *
 * <p>为什么要有：`docs/59` 的五条标准一直是人工对比（getHealth / @e / forge entity list / F3 E）。
 * 其中三条是服务端可判的：①血量（真值 + getter）②服务端实体索引里还在不在③removalReason 有没有置位。
 * 客户端两条（F3 的 E、死亡界面）留在 `/tbk scene` 人工看。
 *
 * <p>输出 PASS/FAIL 逐条打印，并写一条 `ActionLedger`——这样"这刀到底结算没有"不再靠猜。
 */
public final class KillVerify {

    private KillVerify() {
    }

    /** 解析 "uuid" 或 "#123"，返回 UUID；解析不了返回 null。 */
    public static UUID parseKey(String key) {
        try {
            if (key == null) {
                return null;
            }
            String k = key.trim();
            if (k.startsWith("#")) {
                return null;   // 数字 id 由调用方按 id 查找
            }
            return UUID.fromString(k);
        } catch (Throwable t) {
            return null;
        }
    }

    public static int run(CommandSourceStack src, String key) {
        try {
            boolean byId = key != null && key.trim().startsWith("#");
            int wantId = -1;
            UUID wantUuid = null;
            if (byId) {
                wantId = Integer.parseInt(key.trim().substring(1));
            } else {
                wantUuid = parseKey(key);
            }
            if (!byId && wantUuid == null) {
                src.sendFailure(Component.literal("§c用法：/tbk verify <uuid|#实体id>"));
                return 0;
            }
            for (ServerLevel lv : src.getServer().getAllLevels()) {
                Entity found = null;
                if (byId) {
                    found = lv.getEntity(wantId);
                } else {
                    for (Entity e : lv.getAllEntities()) {
                        if (e != null && wantUuid.equals(e.getUUID())) {
                            found = e;
                        }
                    }
                }
                if (found == null) {
                    continue;
                }
                return report(src, lv, found, byId ? ("#" + wantId) : wantUuid.toString());
            }
            // 【修1027 · P2-3】三态判定：索引里找不到 ≠ PASS。
            //   旧实现把"找不到"直接当"已消失 PASS"，但"从未存在过/打错 UUID/区块未加载"同样是找不到
            //   ⇒ 验收断言可假绿。现在：只有"本局处决链里登记过这个目标"（DecisionLedger）才判 GONE；
            //   否则 NOT_FOUND（返回 0，明确不能算 PASS）。
            boolean seen = !byId && wantUuid != null && DecisionLedger.has(wantUuid);
            if (seen) {
                final UUID gid = wantUuid;
                src.sendSuccess(() -> Component.literal("§a[verify] §f" + key
                        + " §7⇒ GONE（服务端索引无此实体，且本局处决链登记过 ⇒ 记为 PASS）"), false);
                ActionLedger.record("verify", key + "｜索引=不存在｜状态=GONE");
                try {
                    KillVerifyClient.checkAsync(key, -1, gid, KillPolicy.KillMode.ERASE, true);
                } catch (Throwable t) {
                    SilentWatch.note("KillVerify.clientGone", t);
                }
                return 1;
            }
            src.sendSuccess(() -> Component.literal("§e[verify] §f" + key
                    + " §7⇒ NOT_FOUND（服务端索引找不到，且本局处决链没有登记过它 ⇒ 不能算 PASS；"
                    + "可能从未存在/打错 key/区块未加载）"), false);
            ActionLedger.record("verify", key + "｜索引=不存在｜状态=NOT_FOUND");
            return 0;
        } catch (Throwable t) {
            src.sendFailure(Component.literal("§c[verify] 执行失败：" + t));
            SilentWatch.note("KillVerify.run", t);
            return 0;
        }
    }

    private static int report(CommandSourceStack src, ServerLevel lv, Entity e, String key) {
        int fails = 0;
        KillPolicy.KillMode mode = KillPolicy.choose(e);
        StringBuilder sb = new StringBuilder("§e[verify] §f" + key + " §7@ " + lv.dimension().location()
                + " §7模式=" + mode);
        float trueHp = Float.NaN;
        float apiHp = Float.NaN;
        float fieldHp = Float.NaN;
        float syncHp = Float.NaN;
        try {
            if (e instanceof LivingEntity le) {
                TrueHealth.Reading rd = TrueHealth.read(le);
                trueHp = rd.chosen;
                apiHp = rd.api;
                fieldHp = rd.field;
                syncHp = rd.sync;
            }
        } catch (Throwable ignored) {
            /* 允许：读血量失败按未知处理（不算 PASS） */
        }
        boolean removed = false;
        try {
            removed = e.isRemoved();
        } catch (Throwable ignored) {
            /* 允许：isRemoved 被对手架空时按 false */
        }
        boolean inLevel = false;
        try {
            inLevel = BaneCore.stillInLevel(e);
        } catch (Throwable ignored) {
            /* 允许：在表读失败按未知（false）处理，gone 需 removed 才能成立 */
        }
        boolean gone = removed && !inLevel;
        Object reason = null;
        try {
            reason = PlayerAnchor.removalReasonOf(e);
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (mode == KillPolicy.KillMode.ERASE) {
            if (!gone) {
                fails++;
            }
        } else if (mode == KillPolicy.KillMode.NORMAL_DEATH) {
            if (e instanceof LivingEntity) {
                if (Float.isNaN(apiHp) || apiHp > 0.0F) {
                    fails++;
                }
                if (Float.isNaN(fieldHp) || fieldHp > 0.0F) {
                    fails++;
                }
                if (Float.isNaN(syncHp) || syncHp > 0.0F) {
                    fails++;
                }
            } else {
                fails++;
            }
        } else if (mode == KillPolicy.KillMode.HYBRID) {
            if (!gone) {
                boolean allDead = e instanceof LivingEntity
                        && !Float.isNaN(apiHp) && apiHp <= 0.0F
                        && !Float.isNaN(fieldHp) && fieldHp <= 0.0F
                        && !Float.isNaN(syncHp) && syncHp <= 0.0F;
                if (!allDead) {
                    fails++;
                }
            }
        } else {
            // IGNORE：受保护目标不是有效处决对象，验收判失败
            fails++;
        }
        sb.append(" §7｜血真值=").append(fmt(trueHp)).append(" getter=").append(fmt(apiHp))
                .append(" 字段=").append(fmt(fieldHp)).append(" 数据=").append(fmt(syncHp))
                .append("｜isRemoved=").append(removed)
                .append("｜在表=").append(inLevel)
                .append("｜removalReason=").append(reason)
                .append(" §7⇒ ").append(fails == 0 ? "§aPASS" : ("§cFAIL(" + fails + ")"));
        src.sendSuccess(() -> Component.literal(sb.toString()), false);
        ActionLedger.record("verify", key + "｜模式=" + mode + "｜真值=" + fmt(trueHp)
                + "｜getter=" + fmt(apiHp) + "｜字段=" + fmt(fieldHp) + "｜数据=" + fmt(syncHp)
                + "｜isRemoved=" + removed + "｜在表=" + inLevel + "｜reason=" + reason
                + "｜fails=" + fails);
        DecisionLedger.note(e.getUUID(), "VERIFY", fails == 0 ? "PASS" : ("FAIL" + fails),
                "模式=" + mode + " 真值=" + fmt(trueHp) + " getter=" + fmt(apiHp)
                        + " 字段=" + fmt(fieldHp) + " 数据=" + fmt(syncHp)
                        + " isRemoved=" + removed + " 在表=" + inLevel);
        try {
            KillVerifyClient.checkAsync(key, e.getId(), e.getUUID(), mode, true);
        } catch (Throwable t) {
            SilentWatch.note("KillVerify.client", t);
        }
        return fails == 0 ? 1 : 0;
    }

    private static String fmt(float f) {
        return Float.isNaN(f) ? "?" : String.valueOf(f);
    }

    /** `/tbk why <uuid|#id>`：打印决策账本。 */
    public static int why(CommandSourceStack src, String key) {
        try {
            UUID id = parseKey(key);
            if (id == null && key != null && key.trim().startsWith("#")) {
                int wantId = Integer.parseInt(key.trim().substring(1));
                for (ServerLevel lv : src.getServer().getAllLevels()) {
                    Entity e = lv.getEntity(wantId);
                    if (e != null) {
                        id = e.getUUID();
                        break;
                    }
                }
            }
            if (id == null) {
                src.sendFailure(Component.literal("§c[why] 找不到这个目标（用 uuid；#id 需要目标还在索引里）"));
                return 0;
            }
            final java.util.UUID fid = id;
            final String text = DecisionLedger.dump(fid, 12);
            src.sendSuccess(() -> Component.literal("§e[why] §f" + fid + "\n§7" + text), false);
            return 1;
        } catch (Throwable t) {
            src.sendFailure(Component.literal("§c[why] 执行失败：" + t));
            return 0;
        }
    }
}
