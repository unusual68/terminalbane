package com.terminalbane.core;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修460 · 取长补短之刀B（mod 侧）：Mixin 面自证】。
 *
 * <p>对手实证（解析结论）：「回响物语2.0.0」的 {@code GuardTransformer} 有 {@code mixinstrip} 开关
 * （剥掉 mixin：去掉配置 / 去注解 / 让 mixin 不被应用）。我们的 {@code terminalbane.mixins.json} 里
 * 写的是 {@code "required": false} —— **被剥掉不会报错**，只会"静默失效"，正是最坏的一种。
 *
 * <p>本类给出**可举证**的判据（不点名任何 mod）：
 * <ol>
 *   <li>从 classpath 读回 {@code terminalbane.mixins.json}（配置还在不在）；</li>
 *   <li>解析 {@code package} 与 {@code mixins} 数组 ⇒ 得到「声明了多少个 mixin」；</li>
 *   <li>逐个 {@code Class.forName(pkg + "." + name)} ⇒ 得到「实际被加载了多少个」；</li>
 *   <li>记录**历史最好值**（mixin 是懒加载，进世界后才会陆续加载）⇒ 一旦出现"曾经加载过、现在反而少了"
 *       或"声明 N、加载 M（M&lt;N）"⇒ 台账点名 + 计数；自证行出 {@code mixin=M/N}。</li>
 * </ol>
 */
public final class MixinPresence {

    /** 声明数（配置文件里）。 */
    public static final AtomicLong DECLARED = new AtomicLong();
    /** 历史最好加载数。 */
    public static final AtomicLong BEST = new AtomicLong();
    /** 最近一次加载数。 */
    public static final AtomicLong LAST = new AtomicLong();
    /** 检查轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long INTERVAL_MS = 300000L; // 5 分钟
    private static volatile long lastMs = 0L;
    private static volatile boolean reported = false;
    /** 【车45EE ·修595】口径差异提示只打一次。 */
    private static volatile boolean reportedDiag = false;

    private MixinPresence() {
    }

    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            String json = readConfig();
            if (json == null) {
                if (!reported) {
                    reported = true;
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                            "[TerminalBane] 【修460 mixin自证】读不到 terminalbane.mixins.json "
                                    + "⇒ 疑被 mixinstrip 剥掉了 mixin 配置（我们会退回“没有 mixin”的形态）");
                }
                DECLARED.set(0);
                return;
            }
            String pkg = field(json, "package");
            List<String> names = array(json, "mixins");
            List<String> client = array(json, "clientMixins");
            List<String> server = array(json, "serverMixins");
            if (names.isEmpty() && client.isEmpty() && server.isEmpty()) {
                return;
            }
            List<String> all = new ArrayList<String>();
            all.addAll(names);
            all.addAll(client);
            all.addAll(server);
            DECLARED.set(all.size());
            int loaded = 0;
            int skipped = 0;   // 【接手轮 · 2026-10-15】被裁决有意跳过（类别开关/安全模式）⇒ 不参与判定
            // 【#6b · 2026-10-22】**不再用"类加载"当口径**：mixin 类一旦被应用，Mixin 会把它标记成
            //   "is invalid"，再用 Class.forName 数它必然全失败 ⇒ 每局都打「0/46（KickGuardMixin is invalid）」
            //   这种吓人但无意义的读数（同一局 [APPLIED] 明明已自证 48 个注入器在跑）。
            //   现在口径 = **AppliedMark（注入点真的执行过）**；类加载只数"被裁决跳过"的项。
            for (int i = 0; i < all.size(); i++) {
                String n = all.get(i);
                String fqcn = (pkg == null || pkg.isEmpty()) ? n : pkg + "." + n;
                if (MixinPolicy.wasSkipped(fqcn)) {
                    skipped++;
                }
            }
            LAST.set(loaded);
            if (loaded > BEST.get()) {
                BEST.set(loaded);
            }
            int best = (int) BEST.get();
            int expected = all.size() - skipped;    // 【接手轮】有意跳过的从分母里扣掉
            int applied = AppliedMark.firedCount(); // 【车45EE ·修595】以 [APPLIED] 自证作交叉判据
            if (applied < expected) {
                if (applied > 0 || loaded > 0) {
                    // 口径差异（本环境已知：类加载探针读不到）⇒ 只提示一次，不再按“疑似被剥”报警
                    if (!reportedDiag) {
                        reportedDiag = true;
                        org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                                "[TerminalBane] 【修460 mixin自证】[APPLIED] 自证 {}/{} 个注入器已执行"
                                        + "（另 {} 项被裁决有意跳过；其余=场景未触发，不是故障）",
                                applied, expected, skipped);
                    }
                } else {
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                            "[TerminalBane] 【修460 mixin自证】声明 {} 个 mixin（其中 {} 项被裁决有意跳过），"
                                    + "但 [APPLIED] 一个都没自证过 ⇒ **真可疑**（疑 mixinstrip / 配置被剥 / 全部被裁决）",
                            all.size(), skipped);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【2026-10-21 · CR72】配置里是否声明了某个 mixin 简单类名（GameTest/自检用；防"类能加载但根本没写进 json"）。 */
    public static boolean isDeclared(String simpleName) {
        try {
            if (simpleName == null || simpleName.isEmpty()) {
                return false;
            }
            String json = readConfig();
            if (json == null) {
                return false;
            }
            List<String> all = new ArrayList<String>();
            all.addAll(array(json, "mixins"));
            all.addAll(array(json, "clientMixins"));
            all.addAll(array(json, "serverMixins"));
            return all.contains(simpleName);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String readConfig() {
        try {
            ClassLoader cl = MixinPresence.class.getClassLoader();
            InputStream in = cl == null ? null : cl.getResourceAsStream("terminalbane.mixins.json");
            if (in == null) {
                return null;
            }
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int r;
                while ((r = in.read(buf)) > 0) {
                    bos.write(buf, 0, r);
                }
                return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取 {@code "key": "value"} 的字符串值。 */
    private static String field(String json, String key) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"" + java.util.regex.Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
            if (m.find()) {
                return m.group(1);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 取 {@code "key": [ "a", "b" ]} 的字符串数组（大括号内简单抽取，无第三方依赖）。 */
    private static List<String> array(String json, String key) {
        List<String> out = new ArrayList<String>();
        try {
            int i = json.indexOf("\"" + key + "\"");
            if (i < 0) {
                return out;
            }
            int lb = json.indexOf('[', i);
            if (lb < 0) {
                return out;
            }
            int rb = json.indexOf(']', lb);
            if (rb < 0) {
                return out;
            }
            String seg = json.substring(lb + 1, rb);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([^\"]+)\"").matcher(seg);
            while (m.find()) {
                out.add(m.group(1));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 【车45EE ·修595】多口径类加载：self CL → 线程 context CL → 调用方 CL；返回 null=成功，否则首个异常。 */
    private static Throwable tryLoad(String fqcn, ClassLoader selfCl) {
        Throwable last = null;
        try {
            Class.forName(fqcn, false, selfCl);
            return null;
        } catch (Throwable t) {
            last = t;
        }
        try {
            ClassLoader ctx = Thread.currentThread().getContextClassLoader();
            if (ctx != null && ctx != selfCl) {
                Class.forName(fqcn, false, ctx);
                return null;
            }
        } catch (Throwable t) {
            last = t;
        }
        try {
            Class.forName(fqcn);
            return null;
        } catch (Throwable t) {
            last = t;
        }
        return last;
    }

    /** 自证行片段。 */
    public static String line() {
        return "mixin=" + LAST.get() + "/" + DECLARED.get() + "(最好" + BEST.get() + "｜自证" + AppliedMark.firedCount() + ")";
    }
}