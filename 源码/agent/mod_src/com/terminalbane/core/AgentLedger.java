package com.terminalbane.core;

/**
 * 【修330-C · agent 台账读取（可视面）】把 javaagent 侧的**实时**防线计数读出来，供自检行与 K 菜单显示。
 *
 * <p>为什么要可视化：修311/326/328/329/330 的「即时封印」大多发生在**启动之后**（类加载期 / 世界就绪重扫），
 * 以前只能翻 {@code terminalbane-agent-rules.txt} 或 {@code terminalbane-instant-seal.log} 才知道到底封了谁。
 * ⇒ 把关键计数接进 mod 侧两条可视面（自检行 + K 菜单页 11）。
 *
 * <p>读取方式：agent 通过 {@code -javaagent:} 加载时其类就在 **system classpath** 上 ⇒
 * 用 system ClassLoader 反射读静态字段（{@code RulesDigest.INSTANT} 是 AtomicInteger；
 * {@code TBAgent.CFG} 里的列表取 {@code size()}）。**agent 未加载 / 版本较旧 ⇒ 返回带说明的兜底串**，
 * 绝不抛。
 *
 * <p>纪律：本类只在**游戏运行期**（非 transform 内）反射 ⇒ 不存在修319 的嵌套类加载问题；
 * 且用 {@code Class.forName(name, false, loader)}（false = 不初始化静态块），风险最低。节流 2 秒。
 */
public final class AgentLedger {

    private static volatile long lastMs = 0L;
    private static volatile String cached = "agent 未加载";

    private AgentLedger() {
    }

    /** 一行台账文本（节流 2 秒）。 */
    public static String text() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 2000L && cached != null) {
                return cached;
            }
            lastMs = now;
            cached = read();
            return cached;
        } catch (Throwable t) {
            return "（读取失败）";
        }
    }

    /** 短格式（自检行用，省日志宽度）。 */
    public static String shortText() {
        try {
            String t = text();
            if (t == null || t.indexOf("未加载") >= 0) {
                return "未加载";
            }
            return t;
        } catch (Throwable t2) {
            return "—";
        }
    }

    private static String read() {
        try {
            ClassLoader sl = ClassLoader.getSystemClassLoader();
            int instant = 0;
            try {
                Class<?> rd = Class.forName("com.terminalbane.agent.RulesDigest", false, sl);
                instant = statAtomic(rd, "INSTANT");
            } catch (Throwable ignored) {
            }
            int sc = 0;
            int st = 0;
            int cf = 0;
            int sm = 0;
            Object cfg = null;
            try {
                Class<?> ta = Class.forName("com.terminalbane.agent.TBAgent", false, sl);
                cfg = ta.getField("CFG").get(null);
            } catch (Throwable ignored) {
            }
            if (cfg == null) {
                return "agent 未加载（无 -javaagent）";
            }
            sc = listSize(cfg, "sealClasses");
            st = listSize(cfg, "sealTargets");
            cf = listSize(cfg, "callFixes");
            sm = listSize(cfg, "sealMethods");
            // 【修331-G】还原验收探针：agent 侧「被污染的原版类被还原」的次数 + 最近被还原的类名
            //  （数据源：BaneTransformer.restoredClasses / restoredRecent —— 之前只写进 stats 文件，
            //   现在直接上可视面 ⇒ 「修307 靠还原兜底」这句话有了验收依据）。
            int restored = 0;
            String recent = "";
            try {
                Class<?> bt = Class.forName("com.terminalbane.agent.BaneTransformer", false, sl);
                restored = statInt(bt, "restoredClasses");
                recent = statAny(bt, "restoredRecent");
            } catch (Throwable ignored) {
            }
            // 【修331-H】静默异常收敛：mod 侧同源，直接读（Agent 侧的点位由 agent 自己的日志/台账看）。
            String silent = "静默异常=?";
            try {
                silent = SilentWatch.summary();
            } catch (Throwable ignored) {
            }
            // 【修332-E】native / shellcode 面：以前「只审计未拦、数据只在文件里」⇒ 摘要直接上可视面
            //  （数据源：agent 侧 NativeAudit.summaryLine —— 已加载 .so 数量 / 可疑 / 注意 / mods 内 native）。
            String nativeLine = "";
            try {
                Class<?> na = Class.forName("com.terminalbane.agent.NativeAudit", false, sl);
                Object v = na.getMethod("summaryLine").invoke(null);
                nativeLine = v == null ? "" : String.valueOf(v);
            } catch (Throwable ignored) {
            }
            // 【修342-W8】双副本指纹互校：JVM 里同时存在两份 com.terminalbane.core.HookBridge
            //  （agent jar 自带一份由 system classloader 加载、mod 域一份）⇒ 计数会分叉。
            //  这里同时读「本域（mod）」与「system 域（agent）」的桥计数 ⇒ 谁在涨=执行实际落在哪一份，
            //  也顺便能发现「对手只改了一份」造成的不一致。
            long modIns = -1L;
            long agentIns = -1L;
            try {
                modIns = com.terminalbane.core.HookBridge.bridgeInsertCount();
            } catch (Throwable ignored) {
            }
            try {
                Class<?> hb2 = Class.forName("com.terminalbane.core.HookBridge", false, sl);
                Object v = hb2.getMethod("bridgeInsertCount").invoke(null);
                if (v instanceof Number) {
                    agentIns = ((Number) v).longValue();
                }
            } catch (Throwable ignored) {
            }
            String dom = "";
            try {
                if (agentIns >= 0) {
                    // 【修377】显示语义修正：两侧都是 0 时原来写「（同域）」——其实只是**本局没有桥事件**
                    //  （插入链/移除链计数为 0），并不代表“两份实例同域”。分开表述，免得误判成"桥自证通过"。
                    String verdict;
                    if (modIns == 0L && agentIns == 0L) {
                        verdict = "（两侧均0：本局暂无桥事件，不能据此判同域）";
                    } else if (modIns == agentIns) {
                        verdict = "（同域：桥计数一致）";
                    } else {
                        verdict = "（不同域：谁在涨=桥实际执行在哪一份）";
                    }
                    dom = " ｜ 桥域: mod=" + modIns + "/agent=" + agentIns + verdict;
                }
            } catch (Throwable ignored) {
            }
            // 【修355-W22】JVM / 启动器层参数审计（agent 域类，反射读）
            String jvmLine = "";
            try {
                Class<?> ja = Class.forName("com.terminalbane.agent.JvmArgAudit", false, sl);
                Object v = ja.getMethod("summary").invoke(null);
                jvmLine = v == null ? "" : String.valueOf(v);
            } catch (Throwable ignored) {
            }
            return "即时封印=" + instant + " · 封印类=" + sc + " · 方法级=" + st
                    + " · 调用点修复=" + cf + " · 方法封印=" + sm
                    + " ｜ 还原=" + restored + (recent.length() > 0 ? "（最近：" + trim40(recent) + "）" : "")
                    + " ｜ " + silent
                    + (nativeLine.length() > 0 ? " ｜ native：" + trim40(nativeLine) : "")
                    + dom
                    + (jvmLine.length() > 0 ? " ｜ " + jvmLine : "")
                    // 【修428】保活反送（agent 域反射读）：
                    //   KeepAlive（自身字节顶回/线程存活）+ LaunchPipeGuard（launchPlugins 夺权核对）
                    //   + InjectAttribution.transformerLine()（W41：我方 transformer 还在不在名单里）
                    + tailSeg(callStatic("com.terminalbane.agent.KeepAlive", "summaryLine"))
                    + tailSeg(callStatic("com.terminalbane.agent.LaunchPipeGuard", "summary"))
                    + tailSeg(callStatic("com.terminalbane.agent.InjectAttribution", "transformerLine"));
        } catch (Throwable t) {
            return "（读取失败）";
        }
    }

    /** 读 cfg 上某个 List 字段的 size（失败 = 0）。 */
    private static int listSize(Object cfg, String name) {
        try {
            java.lang.reflect.Field f = cfg.getClass().getField(name);
            Object v = f.get(cfg);
            if (v instanceof java.util.List) {
                return ((java.util.List<?>) v).size();
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** 【修331-G】读静态 int（失败 = 0）。 */
    private static int statInt(Class<?> c, String name) {
        try {
            java.lang.reflect.Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f.getInt(null);
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** 【修331-G】读静态任意值并转字符串（String / List / Set 都兼容；失败 = 空串）。 */
    private static String statAny(Class<?> c, String name) {
        try {
            java.lang.reflect.Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            Object v = f.get(null);
            if (v == null) {
                return "";
            }
            if (v instanceof java.util.Collection) {
                StringBuilder sb = new StringBuilder();
                for (Object o : (java.util.Collection<?>) v) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(String.valueOf(o));
                }
                return sb.toString();
            }
            return String.valueOf(v);
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 【修428】反射调 agent 侧静态方法（失败 ⇒ 空串；agent 未加载/旧版 ⇒ 静默）。 */
    private static String callStatic(String cls, String method) {
        try {
            Class<?> c = Class.forName(cls, false, ClassLoader.getSystemClassLoader());
            Object v = c.getMethod(method).invoke(null);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 【修428】非空才拼分隔符。 */
    private static String tailSeg(String s) {
        return (s == null || s.isEmpty()) ? "" : " ｜ " + s;
    }

    /** 截断到 40 字符（可视面宽度）。 */
    private static String trim40(String s) {
        try {
            if (s == null) {
                return "";
            }
            return s.length() <= 40 ? s : s.substring(0, 40) + "…";
        } catch (Throwable t) {
            return "";
        }
    }

    /** 读静态 AtomicInteger（私有字段也支持；失败 = 0）。 */
    private static int statAtomic(Class<?> c, String name) {
        try {
            java.lang.reflect.Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            Object v = f.get(null);
            if (v instanceof java.util.concurrent.atomic.AtomicInteger) {
                return ((java.util.concurrent.atomic.AtomicInteger) v).get();
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }
}