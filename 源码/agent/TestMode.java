package com.terminalbane.agent;

/**
 * 【接手轮 · 2026-10-15】**测试态闸门**：容器里跑单测时，把"取证输出"改道到 /tmp。
 *
 * <p><b>事故（已定案，见 {@code 交接材料/事故-证据污染-容器自检写进设备取证文件.md}）</b>：
 * 容器把 {@code /storage/emulated/0} 以 <b>rw</b> 挂进来，而 {@link AgentLog} 与
 * {@link ActionLedger} 的默认路径就是设备上的 {@code FCL/terminalbane-agent.log} 与
 * {@code FCL/terminalbane-actions.log} ⇒ 容器里的 JVM 与手机上的游戏<b>写同一份取证文件</b>。
 *
 * <p>后果不是"日志变脏"这么轻：单测用的宿主类名与真对手类名<b>一模一样</b>
 * （{@code TestWardSealHelper} 直接读真的 {@code net/minecraft/world/entity/LivingEntity.class}
 * 当宿主，{@code TestYukariRepro} 直接读真的 {@code net.minecraft.FantasyBoundary.util.YukariList}），
 * 于是污染行与实机行<b>在内容上不可区分</b> —— 已经造成一条归档定因（{@code 事故-2218 §3}）
 * 站在污染证据上。
 *
 * <p>本类只做两件事：①判定"是否测试态"；②把设备路径改道到 {@code /tmp/tb-test/}。
 * 判据：系统属性 {@code -Dtb.test=1}（大小写不敏感）或环境变量 {@code TB_TEST} 非空且非 0。
 *
 * <p><b>对游戏零影响</b>：不设这两个判据时 {@link #on()} 恒 false，{@link #redirect} 原样返回。
 * 另：{@code tools/selfcheck.sh} 与 {@code tools/mutation-test.sh} 已显式带上这两个判据
 * （设备端 {@code 源码/build.sh} 早就带了 {@code -Dtb.logFile=…}，容器侧入口漏了 —— 本类只是兜底）。
 */
final class TestMode {

    private TestMode() {
    }

    /** 是否处于"容器里跑测试"的态（异常一律按"非测试态"处理 = 最保守）。 */
    static boolean on() {
        try {
            String p = System.getProperty("tb.test", "");
            if ("1".equals(p) || "true".equalsIgnoreCase(p) || "yes".equalsIgnoreCase(p)) {
                return true;
            }
        } catch (Throwable ignored) {
            /* 允许：属性读失败 ⇒ 按"非测试态"（宁可不改道，也不改变实机行为） */
        }
        try {
            String e = System.getenv("TB_TEST");
            return e != null && e.length() > 0 && !"0".equals(e) && !"false".equalsIgnoreCase(e);
        } catch (Throwable ignored) {
            /* 允许：受限环境下 getenv 可能抛 ⇒ 同上，按"非测试态" */
        }
        return false;
    }

    /** 测试态下把"设备取证路径"改道到 {@code /tmp/tb-test/…}（保留原目录结构，便于比对）。 */
    static String redirect(String path) {
        try {
            if (path == null || path.length() == 0 || !on()) {
                return path;
            }
            if (path.startsWith(DEVICE_PREFIX)) {
                return TMP_PREFIX + path.substring(DEVICE_PREFIX.length());
            }
            return path;
        } catch (Throwable ignored) {
            /* 允许：改道失败就按原路径（不因为一个路径判断把测试搞崩） */
            return path;
        }
    }

    /** 写进**文件**的行首标记（测试态才加）：事后一眼可辨"这行不是实机跑的"。 */
    static String marker() {
        return on() ? "[TEST] " : "";
    }

    /** 设备取证根目录（与 {@link AgentLog} / {@link ActionLedger} 的默认值一致）。 */
    static final String DEVICE_PREFIX = "/storage/emulated/0/";
    /** 测试态落盘根目录。 */
    static final String TMP_PREFIX = "/tmp/tb-test/";
}
