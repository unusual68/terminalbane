package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45CZ · 修574】<b>渲染链注入点名</b>——把「渲染第③条」（对手 coremod 往原版渲染链/HUD 里插东西）
 * 从**静默还原**升级为**点名留证**。
 *
 * <p>背景：猫的模型有三条渲染通道（{@code InCaseRendererMute} 里的归档）——
 * ①实体渲染器（我们已哑火）②渲染事件回调（修302 已治）③<b>coremod 注入原版渲染链</b>
 * （对手 jar 的 {@code RenderLevelMethodVisitor} 往 {@code LevelRenderer.renderLevel} 插
 * {@code CoreModHooks.renderAfterEntities}）。第③条此前只由「主动反注入·字节码还原」（修12/修307，
 * {@code LevelRenderer} 已在 {@code BANETRANSFORMER.VANILLA_WATCH} 名单里）**默默还原**，
 * 既看不到「被插了什么」，也看不到「是谁」。
 *
 * <p>刀法（只读、限量、就绪后）：
 * <ol>
 *   <li>每次只挑**一个**宿主类（轮转）取**运行期真实字节**（{@code retransform} 捕获，见
 *       {@link ByteSelfProof#runtimeBytesOf(Class)}）——拿到的是**经过所有 transformer 之后**的字节，
 *       所以注入痕迹看得见；</li>
 *   <li>把那一段字节里的**可打印常量串**切开，抽「包路径形状」的 token（末段首字母大写、含 '/'），
 *       过滤掉原版/Forge/JDK/我方/常见库白名单 ⇒ 剩下的就是**外部引用候选** = 注入痕迹；</li>
 *   <li>点名台账：{@code [车45CZ 渲染链点名] <宿主> 运行期字节含外部引用候选 token=…}；
 *       干净时每宿主只播报一次。</li>
 * </ol>
 *
 * <p>安全/纪律：<b>绝不在 transform() 里做</b>（本类只在 coremod-watch 线程跑）；仅在
 * {@link TBAgent#gameReadyConfirmed()} 为真后才动；每轮最多 1 次 retransform、间隔 ≥120s；
 * 只抓字节、永不改写；全部 try/catch。诚实边界：token 抽取是**启发式**，故日志一律写「候选」，
 * 不作定罪依据（定罪请结合 {@code PatcherSilence} / {@code ByteSelfProof} 的判据）。
 */
public final class RenderChainAudit {

    /** 宿主类（渲染链 + HUD + 渲染分发）。 */
    private static final String[] HOSTS = {
            "net/minecraft/client/renderer/LevelRenderer",
            "net/minecraft/client/gui/GuiGraphics",
            "net/minecraft/client/gui/components/BossHealthOverlay"
            // 【20261225】★移除 EntityRenderDispatcher★
            //   实体渲染器通过 Mixin 注入 EntityRenderDispatcher.render 是第三方模组（如真终端）的常见正常做法；
            //   审计把它的类名当“外部注入 token”后安装 mods/mmr|*|=NEUTER，会让真终端渲染调用全部哑火 ⇒ 看不见。
            //   渲染链注入封堵只保留 LevelRenderer / GuiGraphics / BossHealthOverlay 三处。
    };

    /** 白名单前缀（原版 / Forge / JDK / 我方 / 常见库）。 */
    private static final String[] WHITELIST = {
            "net/minecraft/", "net/minecraftforge/", "cpw/mods/", "org/spongepowered/",
            "java/", "javax/", "jdk/", "sun/", "com/sun/",
            "com/mojang/", "com/google/", "com/terminalbane/",
            "org/lwjgl/", "it/unimi/", "io/netty/", "org/apache/", "org/slf4j/", "org/joml/",
            "org/objectweb/", "org/antlr/", "org/xml/", "org/jetbrains/", "org/checkerframework/",
            "com/github/", "com/electronwill/", "com/ibm/", "net/jodah/", "net/kyori/",
            "kotlin/", "scala/", "net/fabricmc/"
    };

    /** 扫过的宿主次数。 */
    public static final AtomicLong SCANS = new AtomicLong();
    /** 命中「外部引用候选」的次数。 */
    public static final AtomicLong HITS = new AtomicLong();
    /** 因未就绪 / 取字节失败而跳过。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    private static final AtomicLong TURN = new AtomicLong();
    private static volatile long lastMs;
    private static volatile String lastReport = "尚未点名";

    private RenderChainAudit() {
    }

    /** 成绩单片段。 */
    public static String summaryLine() {
        try {
            if (SCANS.get() == 0L && HITS.get() == 0L) {
                return "渲染链点名=未扫（跳" + SKIPPED.get() + "）";
            }
            if (HITS.get() == 0L) {
                return "渲染链点名=干净（扫" + SCANS.get() + "｜跳" + SKIPPED.get() + "）";
            }
            return "⚠渲染链点名=命中" + HITS.get() + "（扫" + SCANS.get() + "｜最近：" + lastReport + "）"
                    + (RenderChainSeal.size() > 0 ? ("｜已封" + RenderChainSeal.size()) : "");
        } catch (Throwable t) {
            return "渲染链点名=?";
        }
    }

    /**
     * 主入口：由 coremod-watch 线程周期调用（内部自带开关 / 就绪门 / 节流）。
     */
    public static void tick() {
        try {
            AgentConfig cfg = TBAgent.liveCfg();
            if (cfg == null || !cfg.renderChainAudit) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 120000L) {
                return;
            }
            lastMs = now;
            if (!TBAgent.gameReadyConfirmed()) {
                SKIPPED.incrementAndGet();
                return;
            }
            Instrumentation inst = TBAgent.instRef();
            if (inst == null) {
                SKIPPED.incrementAndGet();
                return;
            }
            String host = HOSTS[(int) (TURN.getAndIncrement() % HOSTS.length)];
            Class<?> c = findLoaded(inst, host.replace('/', '.'));
            if (c == null) {
                SKIPPED.incrementAndGet();
                return;
            }
            byte[] cur = ByteSelfProof.runtimeBytesOf(c);
            if (cur == null) {
                SKIPPED.incrementAndGet();
                return;
            }
            SCANS.incrementAndGet();
            Set<String> bad = scan(cur);
            if (bad.isEmpty()) {
                AgentLog.infoOnce("rca-clean:" + host,
                        "[车45CZ 渲染链点名] " + host + " 运行期字节未发现外部引用候选（渲染第③条暂无注入痕）");
                return;
            }
            HITS.incrementAndGet();
            lastReport = host + "→" + bad;
            // 【车45DH · 修579】点名转封堵：按 token 推根包 → 安装目标侧哑火规则 + 主动补课
            RenderChainSeal.sealAll(cfg, host, bad);
            AgentLog.infoOnce("rca-hit:" + host + ":" + bad,
                    "[车45CZ 渲染链点名] " + host + " 运行期字节含外部引用候选 token=" + bad
                            + " ⇒ 疑 coremod 注入原版渲染链/HUD（候选为启发式，非定罪；"
                            + "还原面见『主动反注入·字节码还原』/PatcherSilence）");
        } catch (Throwable ignored) {
        }
    }

    /** 按名字找已加载类（不触发类加载）。 */
    private static Class<?> findLoaded(Instrumentation inst, String dotName) {
        try {
            for (Class<?> c : inst.getAllLoadedClasses()) {
                // 【CR85z】副本没有真实字节来源，渲染链审计会把它当"已加载的宿主"
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                if (c != null && dotName.equals(c.getName())) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 扫字节里的「包路径形状」外部引用候选（最多 3 个，去重）。 */
    static Set<String> scan(byte[] buf) {
        Set<String> out = new LinkedHashSet<String>();
        try {
            if (buf == null || buf.length == 0) {
                return out;
            }
            StringBuilder run = new StringBuilder();
            for (byte b : buf) {
                int ch = b & 0xFF;
                if (ch >= 0x20 && ch < 0x7F) {
                    run.append((char) ch);
                } else {
                    harvest(run, out);
                }
                if (out.size() >= 3) {
                    return out;
                }
            }
            harvest(run, out);
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void harvest(StringBuilder run, Set<String> out) {
        try {
            if (run.length() < 6) {
                run.setLength(0);
                return;
            }
            String s = run.toString();
            run.setLength(0);
            for (String w : s.split("[^A-Za-z0-9_/$]+")) {
                if (w.length() < 6 || w.indexOf('/') < 0) {
                    continue;
                }
                if (w.startsWith("assets/") || w.startsWith("data/") || w.endsWith("/")) {
                    continue;
                }
                int last = w.lastIndexOf('/');
                char c0 = w.charAt(0);
                if (c0 < 'a' || c0 > 'z') {
                    continue; // 包名首段小写
                }
                char t0 = w.charAt(last + 1);
                if (t0 < 'A' || t0 > 'Z') {
                    continue; // 末段是类名（首字母大写）
                }
                // 【20261224 误报修正】原始字节扫描会把泛型/方法描述符切成形如
                //   mLjava/util/concurrent/BlockingQueue、oLjava/util/concurrent/atomic/AtomicReference
                // 的垃圾 token（首段混入 L/返回值描述符）。这些被当成“外部注入源”后，
                // 不仅装出永远打不中的假规则，还触发对原版类的大批 retransform（分配风暴）。
                // 合法 Java 包段只允许小写字母/数字/下划线，这里逐段拒绝异常形状。
                if (!validPackagePath(w)) {
                    continue;
                }
                if (whitelisted(w)) {
                    continue;
                }
                out.add(w);
                if (out.size() >= 3) {
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【20261224】包路径形状校验：前 N-1 段必须是合法 Java 包段（小写字母/数字/下划线）。 */
    private static boolean validPackagePath(String w) {
        try {
            String[] seg = w.split("/");
            if (seg == null || seg.length < 2) {
                return false;
            }
            for (int i = 0; i < seg.length - 1; i++) {
                String s = seg[i];
                if (s == null || s.length() == 0) {
                    return false;
                }
                char first = s.charAt(0);
                if (first < 'a' || first > 'z') {
                    return false;
                }
                for (int j = 1; j < s.length(); j++) {
                    char c = s.charAt(j);
                    if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean whitelisted(String w) {
        for (String p : WHITELIST) {
            if (w.startsWith(p)) {
                return true;
            }
        }
        return false;
    }
}