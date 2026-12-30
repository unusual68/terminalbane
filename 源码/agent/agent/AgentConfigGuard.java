package com.terminalbane.agent;

/**
 * 【CR85g · roadmap 4.1】{@code AgentConfig} 的**令牌 / 防改 / 关键差异**这一块（从大类里搬出来）。
 *
 * <p>搬的是：配置加载活动打戳、{@code acceptNextReload} 的同域校验、守卫令牌的签发/校验、
 * 关键键的降级拦截与差异摘要。状态（盐/时间戳/一次性放行）随方法一起搬 ⇒ 语义与原来完全一致。
 * {@code AgentConfig} 里保留同名 public 方法作**薄委托**（调用点零改动）。
 */
final class AgentConfigGuard {

    private AgentConfigGuard() {
    }

    private static final int[] SALT_ENC = {0x63, 0x75, 0x3A, 0x70, 0x62, 0x76, 0x65, 0x73, 0x3A, 0x26, 0x21, 0x26};
    private static volatile long LAST_GUARD_TS = 0L;
    private static volatile long LAST_LOAD_ACTIVITY = 0L;
    private static volatile boolean ACCEPT_ONCE;

public static long lastLoadActivityMs() {
        return LAST_LOAD_ACTIVITY;
    }

public static void markLoadActivity() {
        // 【修1024 A4/P0-3】合法写通道打戳必须校验调用者：否则第三方（或本机脚本反射）先调它一次，
        //   就能拿到 15s "合法写窗口"，再直写 cfg 安全键而不被 SecurityFloor 还原。
        OursOnly.requireTrusted("AgentConfig.markLoadActivity");
        LAST_LOAD_ACTIVITY = TrustedClock.monoMillis();
        LAST_GUARD_TS = LAST_LOAD_ACTIVITY;
    }

public static void acceptNextReload() {
        // 【修1024 A4】双闸：本域判据（callerTrusted555，已改来源校验）+ 失败关闭的 OursOnly。
        OursOnly.requireTrusted("AgentConfig.acceptNextReload");
        if (!callerTrusted555()) {
            AgentLog.warn("[修555] 拒绝非本域的 acceptNextReload 调用"
                    + "（第三方可能试图打开“免令牌”窗口）；已忽略");
            return;
        }
        ACCEPT_ONCE = true;
    }

private static boolean callerTrusted555() {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String cn = st[i].getClassName();
                if (cn == null) {
                    continue;
                }
                if (cn.startsWith("com.terminalbane.agent.") || cn.startsWith("java.")
                        || cn.startsWith("jdk.") || cn.startsWith("sun.")
                        || cn.startsWith("org.apache.logging.")) {
                    continue;
                }
                // 【修1024 A4】旧实现只看包名前缀 ⇒ 第三方把类命名成 com.terminalbane.hack 即可冒名。
                //   现在要求"真从我方 jar/agent jar 来"（OursOnly 失败关闭的来源判定）。
                return OursOnly.isOursClass(cn);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

private static String salt() {
        // 【第32轮修244 g3】令牌盐会话化：TBKey 进程内密钥派生（算法可逆也造不出伪令牌）；失败退回旧盐。
        try {
            String k = TBKey.macHex("guardSalt");
            if (k != null && k.length() >= 16) {
                return k.substring(0, 16);
            }
        } catch (Throwable ignored) {
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < SALT_ENC.length; i++) {
            sb.append((char) (SALT_ENC[i] ^ 0x17));
        }
        return sb.toString();
    }

public static String makeGuardToken(long ts) {
        return ts + ":" + crcHex(ts + "|" + salt() + "|tb");
    }

public static boolean checkGuardToken(String token, long now) {
        if (token == null) {
            return false;
        }
        try {
            String t = token.trim();
            int i = t.indexOf(':');
            if (i <= 0 || i >= t.length() - 1) {
                return false;
            }
            long ts = Long.parseLong(t.substring(0, i).trim());
            if (ts <= 0L || now - ts > 5 * 60 * 1000L || ts - now > 60 * 1000L) {
                return false;
            }
            if (!crcHex(ts + "|" + salt() + "|tb").equalsIgnoreCase(t.substring(i + 1).trim())) {
                return false;
            }
            if (ts <= LAST_GUARD_TS) {
                return false; // 重放保护（内存态；重启后靠时间窗兜底）
            }
            LAST_GUARD_TS = ts;
            return true;
        } catch (Throwable t2) {
            return false;
        }
    }

public static int rejectUnsafeDowngrades(AgentConfig o, AgentConfig n, String token, long now) {
        if (o == null || n == null) {
            return 0;
        }
        int rej = 0;
        try {
            // 【车45BG ·修551】同进程直通（mod 写完配置后调 acceptNextReload）：桥活着=同进程=可信
            if (ACCEPT_ONCE) {
                ACCEPT_ONCE = false;
                AgentLog.info("[配置审计] 同进程写通道：本次重载免令牌放行");
                return 0;
            }
            if (checkGuardToken(token, now)) {
                return 0;
            }
            // 【车45BG ·修551】手改信任：无令牌的关键项变更**不再静默回滚**，只告警留证。
            //（原行为=一律回滚 ⇒ 用户关机手改后，运行期热重载会把 false 改回 true = 假象）
            // 【审查 P1-6】必须读**旧配置**的信任位：读新配置会让"在同一份被篡改文件里写
            //   manualEditTrust=true"直接解锁所有关键项回滚（闸门自己不受保护）。
            if (o.manualEditTrust) {
                AgentLog.warn("[配置审计] 检测到无令牌的关键项变更（manualEditTrust=true ⇒ 放行、不回滚）："
                        + diffCritical(o, n));
                return 0;
            }
            for (int i = 0; i < AgentConfig.GUARD_BOOL_KEYS.length; i++) {
                String k = AgentConfig.GUARD_BOOL_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    boolean a = f.getBoolean(o);
                    boolean b = f.getBoolean(n);
                    if (a && !b) {
                        f.setBoolean(n, true);
                        rej++;
                        AgentLog.warn("[配置审计] 拒绝未知来源的守卫降级：" + k + " true→false（缺/错令牌，保留 true）");
                    }
                } catch (Throwable ignored) {
                }
            }
            for (int i = 0; i < AgentConfig.GUARD_LIST_KEYS.length; i++) {
                String k = AgentConfig.GUARD_LIST_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    Object a = f.get(o);
                    Object b = f.get(n);
                    if (!listSig(a).equals(listSig(b))) {
                        if (b instanceof java.util.List && a instanceof java.util.List) {
                            java.util.List bl = (java.util.List) b;
                            bl.clear();
                            bl.addAll((java.util.List) a);
                        } else {
                            f.set(n, a);
                        }
                        rej++;
                        AgentLog.warn("[配置审计] 拒绝未知来源的名单变更：" + k + "（缺/错令牌，已回滚为旧值）");
                    }
                } catch (Throwable ignored) {
                }
            }
            // 【修1069】★档位键守卫★：旧版 GUARD 名单全是 bool/list，第三方直改配置文件把
            //   interceptionTier 从 2→0 不触发任何回滚（等于绕过修1050 的降档守卫直接关停字节层）。
            //   口径与修1050 对齐：**只拦"降到 0（观测档 = agent 一个字节都不改）"**——这是最省力的
            //   赢法；1↔2 互切放行（APK/热重载的合法降档不受影响）。合法降到 0 走 K 菜单契约
            //   （setInterceptionTier 带 OursOnly + downgradeToZeroAllowed 判据）或 guardToken。
            for (int i = 0; i < AgentConfig.GUARD_INT_KEYS.length; i++) {
                String k = AgentConfig.GUARD_INT_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    int a = f.getInt(o);
                    int b = f.getInt(n);
                    if (b <= 0 && a > 0) {
                        f.setInt(n, a);
                        rej++;
                        AgentLog.warn("[配置审计] 拒绝未知来源的档位关停：" + k + " " + a + "→" + b
                                + "（降到 0 = 观测档，字节层全停；缺/错令牌已回滚为 " + a
                                + "。合法降档请走游戏内档位按钮）");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return rej;
    }

public static String diffCritical(AgentConfig o, AgentConfig n) {
        if (o == null || n == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try {
            for (int i = 0; i < AgentConfig.GUARD_BOOL_KEYS.length; i++) {
                String k = AgentConfig.GUARD_BOOL_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    boolean a = f.getBoolean(o);
                    boolean b = f.getBoolean(n);
                    if (a != b) {
                        sb.append(k).append('=').append(a).append("→").append(b).append("; ");
                    }
                } catch (Throwable ignored) {
                }
            }
            for (int i = 0; i < AgentConfig.GUARD_LIST_KEYS.length; i++) {
                String k = AgentConfig.GUARD_LIST_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    Object a = f.get(o);
                    Object b = f.get(n);
                    if (a instanceof java.util.List && b instanceof java.util.List) {
                        int na = ((java.util.List) a).size();
                        int nb = ((java.util.List) b).size();
                        if (na != nb) {
                            sb.append(k).append(".size=").append(na).append("→").append(nb).append("; ");
                        }
                    } else if (!listSig(a).equals(listSig(b))) {
                        sb.append(k).append(" 变更; ");
                    }
                } catch (Throwable ignored) {
                }
            }
            // 【修1069】档位键变更也进 diff 描述（与守卫循环同名单）
            for (int i = 0; i < AgentConfig.GUARD_INT_KEYS.length; i++) {
                String k = AgentConfig.GUARD_INT_KEYS[i];
                try {
                    java.lang.reflect.Field f = AgentConfig.class.getField(k);
                    int a = f.getInt(o);
                    int b = f.getInt(n);
                    if (a != b) {
                        sb.append(k).append('=').append(a).append("→").append(b).append("; ");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString().trim();
    }

private static String listSig(Object v) {
        try {
            if (v instanceof java.util.List) {
                StringBuilder sb = new StringBuilder();
                java.util.List l = (java.util.List) v;
                for (int i = 0; i < l.size(); i++) {
                    Object x = l.get(i);
                    String s;
                    try {
                        java.lang.reflect.Method m = x.getClass().getMethod("describe");
                        s = String.valueOf(m.invoke(x));
                    } catch (Throwable t) {
                        s = String.valueOf(x);
                    }
                    sb.append(s).append('\n');
                }
                return sb.toString();
            }
            return String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

private static String crcHex(String s) {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return Long.toHexString(c.getValue());
    }
}
