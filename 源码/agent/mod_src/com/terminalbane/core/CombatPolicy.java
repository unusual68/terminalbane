package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;


/** Shared final adjudication for player defense and TerminalBane attacks. */
public final class CombatPolicy {
    public enum Intent { ATTACK, DEFEND_DAMAGE, DEFEND_DEATH }
    public enum Decision { ALLOW, DENY, IMMUNE, SHIELD, OBSERVE }

    private CombatPolicy() { }

    /** 【修924】调用者是否"玩家且潜行"（自家实体的双条件之一）。 */
    /** 【修1037】最近一次准入判定异常的详情（类型/消息/前几帧），供 explain/诊断用。 */
    private static volatile String lastDecideError = null;
    /** 【修1037】本线程本次判定走了"已知不死对手异常 fallback ALLOW"⇒ 主链负责打一行 [攻] 说明。 */
    private static final ThreadLocal<String> FALLBACK_NOTE = new ThreadLocal<String>();

    private static boolean sneakingAttacker(Object attacker) {
        try {
            return attacker instanceof net.minecraft.world.entity.player.Player p && p.isShiftKeyDown();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1250】TestDummy 训练靶：语义等同裸靶，任何情况下都允许被剑攻击（不受"我方实体/我方类"闸拦）。
     *  用类名判断（靶子被换类/孪生壳时仍认），不做强引用避免类加载耦合。 */
    private static boolean isDummyTarget(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                if ("com.terminalbane.entity.TestDummy".equals(c.getName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }


    /** 【自伤保护】对象或 UUID 相同即视为攻击者本人；换壳/孪生 Player 也挡下。 */
    private static boolean isSamePlayer(Player actor, Entity target) {
        if (actor == null || target == null) return false;
        if (target instanceof Player p) {
            if (target == actor) return true;
            return actor.getUUID() != null && actor.getUUID().equals(p.getUUID());
        }
        return false;
    }

    public static Decision decide(Player actor, Intent intent, Entity target) {
        if (intent == null) return Decision.DENY;
        if (intent == Intent.ATTACK) {
            FALLBACK_NOTE.remove();
            if (!BaneConfig.combatMaster || DefenseSeal.safeMode() || DefenseSeal.labMode()
                    || target == null
                    || (isSamePlayer(actor, target) && !SelfKillPass.active(target))) {
                return Decision.DENY;
            }
            try {
                if (target.level() == null || target.level().isClientSide()) return Decision.DENY;
                // 【只排除自己】显式攻击除攻击者本人外的任何目标：玩家/假玩家/自家实体/盟友/
                // 村民/动物/自类等都不再在准入层设免打闸。对方的具体反制交给处决链处理。
                return Decision.ALLOW;
            } catch (Throwable t) {
                lastDecideError = describeThrowable(t);
                SilentWatch.note("CombatPolicy.attack", t);
                return Decision.DENY;
            }
        }
        // 【修894】★防御侧也要认裸靶子★：它是测试靶，任何"护盾/免死/观测"都不该作用在它身上。
        //   17:25 那局空手打不掉血的直接原因：靶子被打死过一次后类被换回原版 ServerPlayer ⇒ 被当真人，
        //   这里 damageMode=1 返回 SHIELD ⇒ LivingWard 把伤害全挡了（日志："裁决=SHIELD"）。
        if (isOwnBareHolder(target)) return Decision.ALLOW;
        if (!DefenseSeal.enabled()) return Decision.ALLOW;
        if (intent == Intent.DEFEND_DAMAGE) {
            if (DefenseSeal.damageMode() == 2) return Decision.OBSERVE;
            if (DefenseSeal.damageMode() == 1) return Decision.SHIELD;
            return DefenseSeal.immuneDamage() ? Decision.IMMUNE : Decision.OBSERVE;
        }
        if (intent == Intent.DEFEND_DEATH) {
            if (!DefenseSeal.wardDeathGuard() || DefenseSeal.damageMode() == 2) return Decision.OBSERVE;
            return Decision.IMMUNE;
        }
        return Decision.OBSERVE;
    }

    /** 【修1037】把异常压成一行（类型/消息/前 5 帧），不依赖日志门面。 */
    private static String describeThrowable(Throwable t) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append(t.getClass().getName());
            if (t.getMessage() != null) {
                String m = t.getMessage();
                sb.append(": ").append(m.length() > 160 ? m.substring(0, 160) : m);
            }
            StackTraceElement[] st = t.getStackTrace();
            if (st != null) {
                int n = 0;
                for (StackTraceElement se : st) {
                    if (n >= 5) {
                        break;
                    }
                    sb.append(" @").append(se.getClassName()).append('#').append(se.getMethodName())
                            .append(':').append(se.getLineNumber());
                    n++;
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return t.getClass().getName();
        }
    }

    /** 【修1037】取走本线程的"异常 fallback 放行"说明（取完清空；没有 ⇒ null）。 */
    public static String takeFallbackNote() {
        try {
            String s = FALLBACK_NOTE.get();
            if (s != null) {
                FALLBACK_NOTE.remove();
            }
            return s;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 【修1037】最近一次判定异常（诊断/测试用；没有 ⇒ null）。 */
    public static String lastDecideError() {
        return lastDecideError;
    }

    public static boolean mayAttack(Player actor, Entity target) {
        return decide(actor, Intent.ATTACK, target) == Decision.ALLOW;
    }

    /** 【修891·893】自家裸靶子（可打的测试靶）：登记过的 UUID，或自家 {@link OwnedFakePlayer} 实例；纯名字不算。 */
    private static boolean isOwnBareHolder(Entity e) {
        try {
            return com.terminalbane.core.EntityRole.isBare(e);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修891】★把"为什么 ATTACK 被拒"逐条说清楚★
     * <p>审计发现 ATTACK 分支里有 5 条 <b>静默</b> return DENY（combatMaster / safeMode / labMode /
     * clientSide / Player 闸门 / isSelfClass）。外面只看得到"什么都没发生"——前面 10 轮就卡在这种静默返回上。
     * <p>本方法按 {@link #decide} 的判定顺序返回**第一个**不满足的条件（只读，不改变判定）。
     */
    public static String explainAttackDeny(Player actor, Entity target) {
        try {
            if (!BaneConfig.combatMaster) return "combatMaster=false";
            if (DefenseSeal.safeMode()) return "DefenseSeal.safeMode=true";
            if (DefenseSeal.labMode()) return "DefenseSeal.labMode=true";
            if (target == null) return "target=null";
            if (isSamePlayer(actor, target) && !SelfKillPass.active(target)) return "target==actor";
            if (target.level() == null) return "target.level()==null";
            if (target.level().isClientSide()) return "target.level().isClientSide=true";
            if (lastDecideError != null) return "判定异常: " + lastDecideError;
            return "无（仅排除攻击者自己；目标类型不构成拒绝）";
        } catch (Throwable t) {
            return "explain 抛异常: " + t;
        }
    }

    public static boolean mayBlockDamage(Player player) {
        return decide(player, Intent.DEFEND_DAMAGE, player) == Decision.IMMUNE;
    }

    public static boolean mayBlockDeath(Player player) {
        return decide(player, Intent.DEFEND_DEATH, player) == Decision.IMMUNE;
    }
}
