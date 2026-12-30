package com.terminalbane.agent;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1024】安全键下限（Security Floor）：配置里的安全开关 / 关键名单在**启动或合法重载**时拍快照；
 * 运行期任何来源把它们改掉（第三方直接写 {@code TBAgent.cfg()} 字段、反射 set、误走桥写）都会在
 * 下一次 {@code TBAgent.liveCfg()}/cfg() 调用或 {@link GuardDog} 轮询里被**还原 + 告警 + 记账**。
 *
 * <p><b>为什么需要</b>（2026-11-29 三件套审查 P0-3）：{@code cfg()} 曾直接返回活对象，而
 * GuardDog 只比对 {@code GUARD_BOOL_KEYS} 里的布尔键 ⇒ {@code cfg().safeMode=true} /
 * {@code cfg().interceptionTier=0} / {@code cfg().restoreClasses=false} 一行就能把后续所有新类降为
 * 只审计，且 {@code null} 自愈管不到“字段被改”。本类把“安全键”定义扩到 **bool+int+String+名单**，
 * 并与“合法通道活动窗口”（{@link AgentConfig#lastLoadActivityMs()}）配合，避免把用户/界面的
 * 合法改动当成攻击还原（修720 的教训）。
 *
 * <p><b>边界（诚实）</b>：
 * <ul>
 *   <li>它挡的是“字段直写”；对手若已能把代码注入我方类（L1 全破）或 hook 反射，仍可绕过。</li>
 *   <li>判据是“与快照不一致即还原”，**不区分方向**（升/降都还原）——安全键一律由合法通道改。</li>
 *   <li>热路径只做“布尔/整数/名单长度”的廉价比对（{@link #check}），名单**内容**只在
 *       {@link #checkFull}（GuardDog 轮询）里比对；因此“同长度换条目”最多一个轮询周期被发现。</li>
 * </ul>
 */
final class SecurityFloor {

    /** 安全布尔键：覆盖 GUARD_BOOL_KEYS 之外的总闸/越权档/回滚/攻击面开关。 */
    private static final String[] BOOL_KEYS = {
            "enabled", "safeMode", "safeModeRepair",
            "protectSelf", "selfBaseline", "selfBodyGuard", "restoreClasses", "integrityAudit", "preSealVerify",
            "behaviorSeal", "autoSealNeedsApproval", "proposeOnly",
            "antiPurge", "manualEditTrust", "trustPublicFlags", "cmdFileEnabled",
            "reflectGuard", "attachGuard", "defineGuard", "blockThirdPartyUnsafe",
            "guardNative", "guardJna", "guardUnsafe", "guardAsm", "guardJavassist",
            "guardClassLoader", "guardModLauncher", "guardMixin", "nativeGuard", "overwriteSeal",
            "bootstrapDistrust", "originTriple", "dynamicAudit", "antiProbe", "injectRetrofit",
            "fileGuard", "poolGuard", "instrGuard", "counterIntel", "transformerHeartbeat",
            "exitGuard", "threadBlock", "threadMark", "strictBlock", "mixinGuard", "mixinSeal",
            "modTickSeal", "pseudoInstrSeal", "interceptWhile", "resolveGate", "blockCommandCancel",
            "renderSilence", "tableSilence", "restorerSeal", "hiddenAudit", "autoScope",
            "lifeSourceTargets", "lifeSourceMethodCut", "busAudit", "heldExempt",
            "vanillaHostSeal", "mixinSealNeedsAttribution", "learnOpponentJars", "opponentJarAllReturn",
            "securityFloor", "tierAlignWithMod", "agentCmdSigRequired",
            "pipelineReorder", "callFixOff", "onlyDrillScope", "autoWrapGuard",
            "neutralizeEnemyTransformers", "healthGetterShield", "reflectCacheShield"
    };

    /** 安全整数键（拦截档位 / 反制档 / 判活周期 / 日志预算都是可被压低的保护面）。 */
    private static final String[] INT_KEYS = {
            "interceptionTier", "heartbeatIntervalMs", "heartbeatQuickMs", "logMaxLines"
    };

    /** 安全字符串键（日志/状态写位置被改 = 取证与展示被劫持）。 */
    private static final String[] STR_KEYS = {
            "logFile", "modsDir", "readyFlagFile", "dumpDir"
    };

    /** 安全名单键：热路径比长度，GuardDog 轮询比内容。 */
    private static final String[] LIST_KEYS = {
            "sealClasses", "sealMethods", "sealTargets", "structuralTargets", "prefixes",
            "neverTouch", "stripOverrides", "callFixes", "mixinGuardAllow", "heldNsExtra",
            "ownerWhitelistExtra", "mixinGuardDrillMods", "modTickSealAllow",
            "fingerprintTokens", "nativeAuditAllow"
    };

    /**
     * 【修1050】审查 P0-8：这个键是不是"安全键"（配置签名失效时要钉死的那些）。
     * 供 {@link ConfigSig} 在文件被第三方改动后做**逐键回滚**。
     */
    static boolean isSafetyKey(String key) {
        try {
            if (key == null) {
                return false;
            }
            String k = key.trim();
            for (int i = 0; i < BOOL_KEYS.length; i++) {
                if (BOOL_KEYS[i].equals(k)) {
                    return true;
                }
            }
            for (int i = 0; i < INT_KEYS.length; i++) {
                if (INT_KEYS[i].equals(k)) {
                    return true;
                }
            }
            for (int i = 0; i < STR_KEYS.length; i++) {
                if (STR_KEYS[i].equals(k)) {
                    return true;
                }
            }
            for (int i = 0; i < LIST_KEYS.length; i++) {
                if (LIST_KEYS[i].equals(k)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final class Snap {        final AgentConfig src;
        final boolean[] bools;
        final int[] ints;
        final String[] strs;
        final List[] lists;

        Snap(AgentConfig cfg) {
            src = cfg;
            int n = BOOL_KEYS.length;
            bools = new boolean[n];
            for (int i = 0; i < n; i++) {
                bools[i] = getBool(cfg, BOOL_KEYS[i], false);
            }
            n = INT_KEYS.length;
            ints = new int[n];
            for (int i = 0; i < n; i++) {
                ints[i] = getInt(cfg, INT_KEYS[i], Integer.MIN_VALUE);
            }
            n = STR_KEYS.length;
            strs = new String[n];
            for (int i = 0; i < n; i++) {
                strs[i] = getStr(cfg, STR_KEYS[i]);
            }
            n = LIST_KEYS.length;
            lists = new List[n];
            for (int i = 0; i < n; i++) {
                lists[i] = getListRaw(cfg, LIST_KEYS[i]);
            }
        }
    }

    private static volatile Snap SNAP;
    private static volatile long LAST_CHECK_MS = 0L;
    private static volatile long LAST_ADOPT_MS = 0L;
    private static volatile String lastNote = "未武装";
    private static final AtomicLong DRIFTS = new AtomicLong();
    private static final AtomicLong RESTORED = new AtomicLong();
    private SecurityFloor() {
    }

    /** 启动 / 合法重载后拍快照（幂等；同一实例重复调用会重新采用当前值 = 合法通道语义）。 */
    static synchronized void arm(AgentConfig cfg) {
        if (cfg == null) {
            return;
        }
        try {
            SNAP = new Snap(cfg);
            LAST_ADOPT_MS = TrustedClock.monoMillis();
            if (!"未武装".equals(lastNote)) {
                lastNote = "已重拍（" + cfg.sealClasses.size() + "类/" + cfg.sealMethods.size() + "方法）";
            } else {
                lastNote = "已武装（" + cfg.sealClasses.size() + "类/" + cfg.sealMethods.size() + "方法）";
            }
        } catch (Throwable t) {
            AgentLog.count("silent:securityFloor");
        }
    }

    /** 热路径廉价检查：只比 bool/int/名单长度；至多 250ms 一次。返回被还原项数。 */
    static int check(AgentConfig cfg) {
        return check(cfg, false);
    }

    /** GuardDog 轮询用的完整检查：额外比名单内容。 */
    static int checkFull(AgentConfig cfg) {
        return check(cfg, true);
    }

    private static int check(AgentConfig cfg, boolean full) {
        try {
            if (cfg == null) {
                return 0;
            }
            Snap s = SNAP;
            if (s == null || s.src != cfg) {
                arm(cfg);
                return 0;
            }
            long now = TrustedClock.monoMillis();
            if (!full) {
                long last = LAST_CHECK_MS;
                if (now - last < 250L) {
                    return 0;
                }
                LAST_CHECK_MS = now;
            }
            // 合法写通道（GUI/热重载/桥）在窗口内 ⇒ 采用新值，不当攻击（修720/修301 的教训）。
            if (now - AgentConfig.lastLoadActivityMs() < 15000L) {
                if (now - LAST_ADOPT_MS > 2000L) {
                    arm(cfg);
                }
                return 0;
            }
            int fixed = 0;
            for (int i = 0; i < BOOL_KEYS.length; i++) {
                String k = BOOL_KEYS[i];
                boolean was = s.bools[i];
                if (getBool(cfg, k, was) != was) {
                    if (setBool(cfg, k, was)) {
                        fixed++;
                    }
                }
            }
            for (int i = 0; i < INT_KEYS.length; i++) {
                String k = INT_KEYS[i];
                int was = s.ints[i];
                if (was == Integer.MIN_VALUE) {
                    continue;
                }
                if (getInt(cfg, k, was) != was) {
                    if (setInt(cfg, k, was)) {
                        fixed++;
                    }
                }
            }
            for (int i = 0; i < STR_KEYS.length; i++) {
                String was = s.strs[i];
                if (was == null) {
                    continue;
                }
                String cur = getStr(cfg, STR_KEYS[i]);
                if (!was.equals(cur)) {
                    if (setStr(cfg, STR_KEYS[i], was)) {
                        fixed++;
                    }
                }
            }
            // 【修1024】名单语义：**保护 arm 时的条目不被删除/清空**（对手清名单 = 主卖点失效），
            //   但**允许运行期合法追加**（行为追封/提议批准/学习前缀/调用点修复都会 add）。
            //   旧写法按"长度/逐项"比对 ⇒ 会把我方自己的运行期追加当成攻击还原掉（功能自伤）。
            for (int i = 0; i < LIST_KEYS.length; i++) {
                List was = s.lists[i];
                if (was == null) {
                    continue;
                }
                List cur = getListRaw(cfg, LIST_KEYS[i]);
                int missing = 0;
                for (int j = 0; j < was.size(); j++) {
                    if (cur == null || !cur.contains(was.get(j))) {
                        missing++;
                    }
                }
                if (missing > 0 && restoreMissing(cfg, LIST_KEYS[i], was)) {
                    fixed++;
                    lastNote = "名单 " + LIST_KEYS[i] + " 被删 " + missing + " 条 ⇒ 已补回";
                }
            }
            if (fixed > 0) {
                DRIFTS.incrementAndGet();
                RESTORED.addAndGet(fixed);
                lastNote = "已还原 " + fixed + " 项（累计漂移事件 " + DRIFTS.get() + "）";
                AgentLog.warn("[修1024 安全键下限] 检测到运行期安全键漂移 ⇒ 已还原 " + fixed
                        + " 项（第三方直写/桥误写；字段写入无钩子，只能事后还原=诚实边界）");
                ActionLedger.record("securityFloor", lastNote);
            }
            return fixed;
        } catch (Throwable t) {
            AgentLog.count("silent:securityFloor");
            return 0;
        }
    }

    /** 给外部只读调用方的配置视图：逐字段复制，名单复制成独立 ArrayList（改它不影响真配置）。 */
    static AgentConfig copyView(AgentConfig src) {
        AgentConfig v = new AgentConfig();
        if (src == null) {
            v.enabled = false;   // fail-closed：看不到真配置时，让调用方读到“关”
            return v;
        }
        try {
            Field[] fs = AgentConfig.class.getFields();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    Class<?> t = f.getType();
                    Object val = f.get(src);
                    if (t == boolean.class) {
                        f.setBoolean(v, f.getBoolean(src));
                    } else if (t == int.class) {
                        f.setInt(v, f.getInt(src));
                    } else if (t == long.class) {
                        f.setLong(v, f.getLong(src));
                    } else if (t == String.class) {
                        f.set(v, val);
                    } else if (t == List.class) {
                        List srcL = (List) val;
                        List dstL = (List) f.get(v);
                        if (dstL != null) {
                            dstL.clear();
                            if (srcL != null) {
                                dstL.addAll(srcL);
                            }
                        }
                    } else if (t == String[].class) {
                        String[] dst = (String[]) f.get(v);
                        String[] srcA = (String[]) val;
                        if (dst != null && srcA != null && dst.length == srcA.length) {
                            System.arraycopy(srcA, 0, dst, 0, srcA.length);
                        }
                    } else {
                        f.set(v, val);
                    }
                } catch (Throwable t2) {
                    AgentLog.count("silent:securityFloorView");
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:securityFloorView");
        }
        return v;
    }

    static String line() {
        Snap s = SNAP;
        return "安全键下限=" + lastNote + "｜漂移事件=" + DRIFTS.get() + "｜还原项=" + RESTORED.get()
                + "（名单=保护既有条目不丢，追加放行）"
                + "｜监控=" + (s == null ? "未武装" : (s.bools.length + "bool/" + s.ints.length + "int/"
                + s.lists.length + "名单"));
    }

    // ── 反射读写小工具（只用于 AgentConfig 的 public 字段）──────────────────────

    private static boolean getBool(AgentConfig cfg, String k, boolean def) {
        try {
            return AgentConfig.class.getField(k).getBoolean(cfg);
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean setBool(AgentConfig cfg, String k, boolean v) {
        try {
            AgentConfig.class.getField(k).setBoolean(cfg, v);
            return true;
        } catch (Throwable t) {
            AgentLog.count("silent:securityFloorSet");
            return false;
        }
    }

    private static int getInt(AgentConfig cfg, String k, int def) {
        try {
            return AgentConfig.class.getField(k).getInt(cfg);
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean setInt(AgentConfig cfg, String k, int v) {
        try {
            AgentConfig.class.getField(k).setInt(cfg, v);
            return true;
        } catch (Throwable t) {
            AgentLog.count("silent:securityFloorSet");
            return false;
        }
    }

    private static String getStr(AgentConfig cfg, String k) {
        try {
            Object o = AgentConfig.class.getField(k).get(cfg);
            return o instanceof String ? (String) o : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean setStr(AgentConfig cfg, String k, String v) {
        try {
            AgentConfig.class.getField(k).set(cfg, v);
            return true;
        } catch (Throwable t) {
            AgentLog.count("silent:securityFloorSet");
            return false;
        }
    }

    /** 名单快照：原样浅拷贝（元素可能是 CallFix 等对象，绝不能转成 String 再写回）。 */
    private static List getListRaw(AgentConfig cfg, String k) {
        try {
            Object o = AgentConfig.class.getField(k).get(cfg);
            return (o instanceof List) ? new ArrayList((List) o) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【修1024】只补回被删掉的受保护条目，不动运行期合法追加（避免自伤功能）。 */
    @SuppressWarnings("unchecked")
    private static boolean restoreMissing(AgentConfig cfg, String k, List want) {
        try {
            Object o = AgentConfig.class.getField(k).get(cfg);
            if (!(o instanceof List)) {
                return false;
            }
            List l = (List) o;
            for (int i = 0; i < want.size(); i++) {
                Object e = want.get(i);
                if (!l.contains(e)) {
                    l.add(e);
                }
            }
            return true;
        } catch (Throwable t) {
            AgentLog.count("silent:securityFloorSet");
            return false;
        }
    }

    /** 【修1024】合法名单"删除/撤销"通道：已知业务路径（撤批准/摘豁免）改完后重拍快照，避免被补回。 */
    static synchronized void pardon(AgentConfig cfg) {
        if (cfg != null) {
            arm(cfg);
        }
    }
}
