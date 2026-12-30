package com.terminalbane.core;

/**
 * 【第32轮修240】mod↔agent 会话签名桥（agent 编译期不可见 ⇒ 反射；调用者鉴权在 agent 侧 OursOnly 完成）。
 * <ul>
 *   <li>{@link #mac}：g1/g2 文件签名（lifesources.txt / tb_game_ready 首行 {@code # mac=}）；</li>
 *   <li>{@link #tag}：f5 日志滚动短码前缀 {@code «xxxx» }（防预植假日志骗"防线生效自证"）；</li>
 *   <li>{@link #submit}：g1 内存可信通道（当场登记，不经文件）。</li>
 * </ul>
 * 桥不可达（agent 未挂/被断）⇒ mac 返回空串 = agent 侧 fail-secure（只审计不执行），日志可见。
 */
public final class TbMac {
    private static volatile boolean BOUND;
    private static volatile java.lang.reflect.Method M_MAC;
    private static volatile java.lang.reflect.Method M_TAG;
    private static volatile java.lang.reflect.Method M_SUBMIT;
    /** 【20261222 · P0-1c】核心字段写入者静态扫描（agent FieldWriterScan）。 */
    private static volatile java.lang.reflect.Method M_SCAN;

    private TbMac() {
    }

    private static boolean bind() {
        if (BOUND) {
            return true;
        }
        // 【修265 主攻】多 loader 兜底（治根因）：FCL/ModLauncher 环境下 agent 类不一定挂在
        // system loader ⇒ 原来只试 getSystemClassLoader() 必 CNFE ⇒ mac 恒空串 ⇒
        // g2 就绪签名/g1 名单签名/f5 短码全链路哑火（修225 断链规则从未真正装载=暗病）。
        // 现在：system → 当前/线程 context → 自身 class 链上爬，逐个试，绑上即止；结果留证（一次）。
        java.util.List<ClassLoader> loaders = new java.util.ArrayList<>();
        try {
            loaders.add(ClassLoader.getSystemClassLoader());
        } catch (Throwable ignored) {
        }
        try {
            loaders.add(Thread.currentThread().getContextClassLoader());
        } catch (Throwable ignored) {
        }
        try {
            loaders.add(TbMac.class.getClassLoader());
        } catch (Throwable ignored) {
        }
        String tried = "";
        for (int i = 0; i < loaders.size(); i++) {
            ClassLoader cl = loaders.get(i);
            if (cl == null) {
                continue;
            }
            // 本 loader 及父链逐级上爬（agent 可能挂在某个父 loader 上）
            for (ClassLoader cur = cl; cur != null; cur = cur.getParent()) {
                try {
                    Class<?> key = Class.forName("com.terminalbane.agent.TBKey", true, cur);
                    M_MAC = key.getMethod("macHex", String.class);
                    M_TAG = key.getMethod("minuteTag");
                    Class<?> lst = Class.forName("com.terminalbane.agent.LifeSourceTargets", true, cur);
                    M_SUBMIT = lst.getMethod("submitTrusted", String.class);
                    BOUND_LOADER = cur; // 【修378】记住绑定时用的加载器（notifyReady 要用同一份）
                    BOUND = true;
                    com.terminalbane.core.GuardEvents.reportThrottled("mac:bind",
                            "[修265 密钥桥] TbMac 桥已绑定（loader=" + cur + "）⇒ g1/g2/f5 签名链路就绪");
                    return true;
                } catch (Throwable t) {
                    tried = tried + cur + "✗ ";
                }
            }
        }
        com.terminalbane.core.GuardEvents.reportThrottled("mac:bind",
                "[修265 密钥桥] ⚠️ TbMac 桥绑定失败（已试： " + tried
                        + "）⇒ mac/tag 恒空 ⇒ g2 就绪签名必拒、g1 名单 fail-secure 只审计、f5 无标记");
        return false;
    }

    /** g1/g2 文件签名（不可用返回空串 ⇒ agent 侧按"未签名"拒绝装载，fail-secure）。 */
    public static String mac(String body) {
        try {
            return bind() ? (String) M_MAC.invoke(null, body) : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /** f5 日志滚动短码前缀（"«xxxx» "；桥断则空串=无标记，日志诚实可辨）。 */
    public static String tag() {
        try {
            return bind() ? "«" + (String) M_TAG.invoke(null) + "» " : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /** g1 内存可信通道：保活源条目当场登记（agent 侧带调用者校验）。 */
    public static void submit(String line) {
        try {
            if (bind()) {
                M_SUBMIT.invoke(null, line);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【20261222 · P0-1c】核心字段写入者静态扫描：agent 枚举 rootPkg 已加载类的原始字节，
     * 找出对 fieldSpecs（{@code ownerInternal#field;...}）做 putstatic/putfield 的第三方方法，
     * 自动登记为断源目标（调用点 + 方法体哑火）。全程异步，不阻塞调用线程。
     */
    public static void scanFieldWriters(String rootDotted, String fieldSpecsCsv) {
        try {
            if (!bind()) {
                return;
            }
            java.lang.reflect.Method m = M_SCAN;
            if (m == null) {
                try {
                    Class<?> lst = Class.forName("com.terminalbane.agent.LifeSourceTargets", true, BOUND_LOADER);
                    m = lst.getMethod("scanFieldWriters", String.class, String.class);
                    M_SCAN = m;
                } catch (Throwable t) {
                    return;
                }
            }
            m.invoke(null, rootDotted, fieldSpecsCsv);
        } catch (Throwable ignored) {
        }
    }

    /** 【修378】g2 的**内存版**：把「游戏就绪位」直投进 agent 内存（world=0 / world=1）。
     *  <p>为什么加：文件通道要过 HMAC（会话密钥），实机出现过“文件 mac 有值但 agent 校验不匹配”
     *  （疑两份 TBKey）⇒ 就绪门要靠兜底判据等到 ~179s。同 JVM 内直投**不经过密钥/文件**，一步到位；
     *  文件通道保留作兜底（agent 侧优先看内存值）。安全性由 agent 侧 {@code OursOnly} 调用者校验保证。 */
    public static void notifyReady(String line) {
        try {
            if (!bind()) {
                return;
            }
            java.lang.reflect.Method mReady = M_READY;
            if (mReady == null) {
                Class<?> ag = Class.forName("com.terminalbane.agent.TBAgent", true, BOUND_LOADER);
                mReady = ag.getMethod("markReadyInMemory", String.class);
                M_READY = mReady;
            }
            mReady.invoke(null, line);
        } catch (Throwable ignored) {
        }
    }

    /** 【修451】把「玩家在用的第三方物品命名空间」直投 agent 内存（同上：不经文件/密钥）。 */
    public static void notifyHeldNamespaces(String csv) {
        try {
            if (!bind()) {
                return;
            }
            java.lang.reflect.Method m = M_HELD;
            if (m == null) {
                Class<?> ag = Class.forName("com.terminalbane.agent.TBAgent", true, BOUND_LOADER);
                m = ag.getMethod("markHeldNamespaces", String.class);
                M_HELD = m;
            }
            m.invoke(null, csv == null ? "" : csv);
        } catch (Throwable ignored) {
        }
    }

    /** 【修451】豁免名单桥的方法缓存。 */
    private static volatile java.lang.reflect.Method M_HELD;

    /** 【修378】就绪位桥的方法缓存 + 绑定时用的加载器。 */
    private static volatile java.lang.reflect.Method M_READY;
    private static volatile ClassLoader BOUND_LOADER;
}
