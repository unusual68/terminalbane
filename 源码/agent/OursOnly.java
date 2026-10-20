package com.terminalbane.agent;

/**
 * 【第32轮修240 e6/桥接鉴权】调用者校验：类名 + codeSource <b>双判据</b>（防"包名伪装 com.terminalbane.*"）。
 * <p>跳帧规则：{@code java.* / jdk.* / sun.*}（反射与线程底座帧）与 {@code com.terminalbane.agent.*}（我方自身帧）
 * 全部跳过 —— 于是"mod 侧经反射桥调用"停在 mod 帧（com.terminalbane.core.*），
 * 第三方直调停在它自己的帧；纯内部调用栈（无外部帧）⇒ 信任。
 * <p>第二判据：命中的类必须真从我方 jar 来（ProtectionDomain.codeSource 位置含 terminalbane-agent / terminalbane-1.0）。
 * <p>诚实边界：getStackTrace 可被"堆栈净化"类对手 hook（修157 形态）；agent 域读不到 Throwable.stackTrace
 * 私有字段（java.base 未 open）⇒ 此为<b>名称+来源双判据，非密码学证明</b>；jar 级信任根在修249 补。
 */
public final class OursOnly {

    private OursOnly() {
    }

    /** 底座/框架/游戏帧：合法调用链上必然出现，不算第三方。 */
    private static boolean benign(String c) {
        return c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.")
                || c.startsWith("javax.") || c.startsWith("com.sun.")
                || c.startsWith("net.minecraft.") || c.startsWith("net.minecraftforge.")
                || c.startsWith("cpw.mods.") || c.startsWith("org.spongepowered.")
                || c.startsWith("mio.") || c.startsWith("com.mojang.") || c.startsWith("io.netty.")
                || c.startsWith("org.lwjgl.") || c.startsWith("com.google.") || c.startsWith("kotlin.")
                || c.startsWith("it.unimi.") || c.startsWith("oshi.") || c.startsWith("com.electronwill.");
    }

    /** 判据②：打着 com.terminalbane.* 名字的类必须真从我方 jar 来（防包名伪装）。 */
    private static boolean fromOurJar(String c) {
        try {
            Class<?> k = TBAgent.loadedClass(c);
            if (k == null) {
                return true; // 启动早期索引未建 / 内部合成名（$$Lambda 等）：名称判定兜底
            }
            java.security.CodeSource cs = k.getProtectionDomain().getCodeSource();
            String loc = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString();
            return loc.length() == 0 || loc.contains("terminalbane-agent") || loc.contains("terminalbane-1.0");
        } catch (Throwable t) {
            return true;
        }
    }

    /** 最近的非良帧（= 嫌疑调用者，供日志点名）。 */
    static String caller() {
        StackTraceElement[] st = new Throwable().getStackTrace();
        for (int i = 0; i < st.length; i++) {
            String c = st[i].getClassName();
            if (!benign(c) && !c.startsWith("com.terminalbane.")) {
                return c;
            }
        }
        return null;
    }

    /**
     * 信任判定：<b>全栈扫描</b> —— 栈上只允许 底座 ∪ 框架 ∪ 游戏 ∪ 我方；
     * 任何第三方帧在调用链上 ⇒ 不信任（transform 链/mod 事件链/反射桥的合法链路里绝不含第三方帧）。
     */
    public static boolean trusted() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String c = st[i].getClassName();
                if (benign(c)) {
                    continue;
                }
                if (c.startsWith("com.terminalbane.")) {
                    if (!fromOurJar(c)) {
                        return false; // 判据②：伪装包名
                    }
                    continue;
                }
                return false; // 第三方帧在链上 ⇒ 拒
            }
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    public static void requireTrusted(String what) {
        if (!trusted()) {
            String bad = caller();
            AgentLog.warn("[修240] 越权调用已拒绝：" + what
                    + "（嫌疑调用者 " + (bad == null ? "?" : bad) + "）");
            throw new SecurityException("TerminalBane: untrusted caller for " + what);
        }
    }
}
