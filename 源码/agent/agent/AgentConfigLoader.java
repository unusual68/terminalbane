package com.terminalbane.agent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.Properties;

/**
 * 【CR85g · roadmap 4.1】{@code AgentConfig} 的**读写实现**（从 3491 行的大类里搬出来）。
 *
 * <p>搬走的是「怎么读配置 / 怎么写默认配置 / 怎么洗脏配置」这一整块：
 * {@code load()}（约 1100 行）、{@code writeDefault()}、{@code writeKeyManifest()} 与它们的私有工具方法。
 * <b>字段与对外 API 仍在 {@code AgentConfig}</b>（字段是兼容面，不能搬；审计脚本也按它数键）。
 *
 * <p>行为零改动：搬的是方法体，调用点只多一层委托。
 */
final class AgentConfigLoader {

    /** 【修1050】审查 P0-3：配置文件里**显式写的** interceptionTier；-1 = 没写。 */
    static volatile int CONFIGURED_TIER = -1;

    /** 【修915】`@third#<owner>|<m>|<d>=<act>` → `@third#*|<m>|<d>=<act>`（只换 owner 段）。 */
    private static String starOwnerRule(String rule) {
        try {
            if (rule == null) {
                return null;
            }
            int hash = rule.indexOf('#');
            if (hash <= 0) {
                return null;
            }
            String filter = rule.substring(0, hash);
            String rest = rule.substring(hash + 1);
            if (!filter.contains("@third")) {
                filter = filter + ",@third";
            }
            int bar = rest.indexOf('|');
            if (bar < 0) {
                return null;
            }
            return filter + "#*" + rest.substring(bar);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【修975】外置追加规则文件（不用重编 agent 就能加规则）。 */
    public static final String EXTRA_RULES_FILE = "/storage/emulated/0/FCL/terminalbane-rules-extra.txt";

    private AgentConfigLoader() {
    }

    public static AgentConfig load(String path) {
        AgentConfig cfg = new AgentConfig();
        int interfereTailStart = -1;   // 【CS43】第二套「拦/哑火」规则块起点（interfereRules=false 时整段丢弃）
        for (String s : AgentConfig.DEFAULT_PREFIXES) {
            cfg.prefixes.add(s);
        }
        for (String s : AgentConfig.DEFAULT_SEAL_METHODS) {
            cfg.sealMethods.add(s);
        }
        for (String s : AgentConfig.DEFAULT_SEAL_CLASSES) {
            cfg.sealClasses.add(s);
        }
        for (String s : AgentConfig.DEFAULT_CALL_FIXES) {
            CallFix fx = CallFix.parse(s);
            if (fx != null && fx.usable()) {
                cfg.callFixes.add(fx);
            }
        }
        // 【修975】★规则外置：不用重编 agent 就能加规则★
        //   现状：308 条内置规则编译进 AgentConfig，加一条（例如今天外部模组 dx2d 的 native 哑火）
        //   就得重编 + 重装 926KB 的 agent.jar。现在多一个追加文件，格式与内置一致：
        //     /storage/emulated/0/FCL/terminalbane-rules-extra.txt
        //   每行一条（# 开头为注释），启动时追加到规则表；文件不存在时自动写一份带示例的表头。
        try {
            // 【修1050】审查 P1-4：外置规则文件迁到**私有状态目录**。
            //   旧位置 /storage/emulated/0/FCL 公共可写 ⇒ 任何 App 写一行
            //   `@third#owner|m|d=NEUTER` 就能对第三方类做字节级哑火（破坏盟友/伪造"封印已生效"）。
            //   现在：StateDir 优先；旧路径只在私有文件不存在时兼容读取（每次都会告警）。
            java.io.File extra = StateDir.file("terminalbane-rules-extra.txt");
            java.io.File legacyExtra = new java.io.File(EXTRA_RULES_FILE);
            boolean usingLegacy = false;
            if (!extra.isFile() && legacyExtra.isFile()) {
                extra = legacyExtra;
                usingLegacy = true;
                AgentLog.warn("[修1050 外置规则] 仍在使用**公共可写**目录里的旧规则文件："
                        + EXTRA_RULES_FILE + " ⇒ 建议迁到 " + StateDir.dir().getAbsolutePath());
            }
            if (!extra.isFile()) {
                try {
                    extra.getParentFile().mkdirs();
                    java.io.FileOutputStream o = new java.io.FileOutputStream(extra);
                    try {
                        o.write(("# TerminalBane agent 追加规则（【修975】外置）\n"
                                + "# 每行一条，格式与内置一致：\n"
                                + "#   @third#com/example/mod/Class|methodName|*=NEUTER\n"
                                + "#   @third#com/example/mod/Class|methodName|(I)V=BLOCK\n"
                                + "# # 开头为注释；改完重启游戏生效（agent 在启动期装配规则）。\n")
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    } finally {
                        o.close();
                    }
                } catch (Throwable ignored) {
                    /* 允许：写不出示例不影响加载 */
                }
            }
            int added = 0;
            // 【修1050】规则文件同样要过完整性：签名不符 ⇒ 整份忽略（不是"跳过坏行"——那是只挡一半）
            int rulesSig = ConfigSig.verify(extra.getAbsolutePath());
            if (rulesSig == ConfigSig.TAMPERED) {
                AgentLog.warn("[修1050 外置规则] 规则文件签名不符 ⇒ **整份忽略**（可能是第三方写的）："
                        + extra.getAbsolutePath());
                ActionLedger.record("rulesTamper", extra.getAbsolutePath());
            } else if (extra.isFile()) {
                for (String ln : java.nio.file.Files.readAllLines(extra.toPath())) {
                    String one = ln == null ? "" : ln.trim();
                    if (one.isEmpty() || one.startsWith("#")) {
                        continue;
                    }
                    try {
                        CallFix fx = CallFix.parse(one);
                        if (fx != null && fx.usable()) {
                            cfg.callFixes.add(fx);
                            added++;
                        }
                    } catch (Throwable ignored) {
                        /* 允许：单条坏规则跳过 */
                    }
                }
                if (!usingLegacy) {
                    ConfigSig.sign(extra.getAbsolutePath());
                }
            }
            if (added > 0) {
                AgentLog.info("[修975 外置规则] 已从 " + extra.getAbsolutePath() + " 追加 " + added + " 条规则");
            }
        } catch (Throwable ignored) {
            /* 允许：外置规则失败不影响内置 */
        }
        // ===== 【车45BY ·修562】★总闸：interfereRules=false ⇒一个「拦/哑火」规则块都不追加★ =====
        //  实机教训：下面这些块是“开局先入 / 就绪补入”的，**不受** tableSilence/renderSilence/patcherSilence
        //  等开关控制 ⇒ 即使配置文件里全关掉，我们仍在把第三方代码里的 Instrumentation / defineClass /
        //  MH 循环 / Executors / URLClassLoader / 文件删除 / 线程冻结 … 调用改成「拦 / 哑火」
        //  ⇒ 内容 mod 的物品注册/渲染/功能会**静默失效**（“物品全空白”的典型成因）。
        //  所以给它们一个总闸：默认 true＝保持现状；要「最小影响其它模组」就设 false。
        boolean interfere = true;
        try {
            java.io.File _pf = new java.io.File(path);
            if (_pf.isFile()) {
                java.util.Properties _pp = new java.util.Properties();
                // 【2026-10-21 · 评审 P1-3】按 UTF-8 读：Properties.load(InputStream) 是 ISO-8859-1，
                //   中文注释/值会变乱码（实机 heldNsExtra 的乱码 token 就是这个）。
                try (java.io.Reader _pr = new java.io.InputStreamReader(
                        new java.io.FileInputStream(_pf), java.nio.charset.StandardCharsets.UTF_8)) {
                    _pp.load(_pr);
                }
                interfere = !"false".equalsIgnoreCase(stripComment(_pp.getProperty("interfereRules", "true")));
            }
        } catch (Throwable ignored) {
        }
        if (!interfere) {
            AgentLog.warn("【车45BY ·修562】interfereRules=false ⇒ 跳过全部「拦/哑火」调用点规则块"
                    + "（文件护卫/线程池守卫/仪器面封锁/远程装载/类定义封锁/伪死防护/命令解锁/白闪抑制/"
                    + "军火库哑火/能拦则拦/线程冻结/attach面/实体表）—— 只保留 DEFAULT 与你自己写的 callFixes");
        }
        if (interfere) {
        // 【第32轮修89】命令解锁：追加一条"通用"调用点规则 ——
        // 把**任何人对** {@code CommandEvent.setCanceled}（取消命令）的调用在字节码层哑火。
        // 实测：某内容模组 的 MyHelper#onCommand 会在"服务器负载重 / 命令来自其它模组"时
        // setCanceled(true) ⇒ 玩家敲的 /say 等命令直接"没反应"。
        if (cfg.blockCommandCancel) {
            try {
                CallFix fx = CallFix.parse("*#net/minecraftforge/event/CommandEvent|setCanceled|*=NEUTER");
                if (fx != null && fx.usable()) {
                    cfg.callFixes.add(fx);
                    AgentLog.info("[命令解锁] 已追加调用点规则：CommandEvent.setCanceled → 哑火");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修95】屏幕白闪抑制：把「任何第三方 ScreenFlash 类对 setScreenFlash 的调用」哑火 ——
        // 对手用它把整个屏幕刷成白色（全屏白覆盖，糊脸）。判据 = 类名 / 方法名模式（@third = 只动第三方类），不点名任何 mod。
        if (cfg.screenFlashGuard) {
            try {
                CallFix sfx = CallFix.parse("@third#screenflash|setScreenFlash|*=NEUTER");
                if (sfx != null && sfx.usable()) {
                    cfg.callFixes.add(sfx);
                    AgentLog.info("[白闪抑制] 已追加调用点规则：ScreenFlash.setScreenFlash → 哑火");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修105】封锁第三方 Unsafe（默认关；通用做法的 AntiUNSAFE）——
        // 开启后对「之后加载的第三方类」生效：getUnsafe() 调用 / theUnsafe 字段读取 → 哑火。
        if (cfg.blockThirdPartyUnsafe) {
            try {
                for (String r : AgentConfig.DEFAULT_UNSAFE_BLOCKS) {
                    CallFix ux = CallFix.parse(r);
                    if (ux != null && ux.usable()) {
                        cfg.callFixes.add(ux);
                        AgentLog.info("[Unsafe封锁] 已追加规则：" + r);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【修919】★通用直杀调用面★（第三方类里 killPlayer/killEntity/removePlayer… ⇒ 哑火）
        if (cfg.staticKillSeal) {
            try {
                int n = 0;
                for (String r : AgentConfig.DEFAULT_STATIC_KILL_BLOCKS) {
                    CallFix kx = CallFix.parse(r);
                    if (kx != null && kx.usable()) {
                        cfg.callFixes.add(kx);
                        n++;
                    }
                }
                if (n > 0) {
                    AgentLog.info("[修919 直杀面封印] 已追加 " + n + " 条通用规则（第三方类）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【修915】★通配版原生原子/内存规则★
        //   点名规则的 owner 是"某个具体类"；这里把同一批规则**自动派生**一份 owner=`*` 的版本
        //   （仍只作用于第三方类），换包名/换壳类也照样被桥住或哑火。
        if (cfg.nativeAtomicSeal) {
            try {
                int addedStar = 0;
                for (String r : AgentConfig.DEFAULT_NATIVE_BLOCKS) {
                    String star = starOwnerRule(r);
                    if (star == null) {
                        continue;
                    }
                    CallFix gx = CallFix.parse(star);
                    if (gx == null || !gx.usable()) {
                        continue;
                    }
                    boolean dup = false;
                    for (int i2 = 0; i2 < cfg.callFixes.size(); i2++) {
                        CallFix ex = cfg.callFixes.get(i2);
                        if (ex.ownerPattern.equals(gx.ownerPattern) && ex.methodPattern.equals(gx.methodPattern)
                                && ex.descPattern.equals(gx.descPattern)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        cfg.callFixes.add(gx);
                        addedStar++;
                    }
                }
                if (addedStar > 0) {
                    AgentLog.info("[修915 通配原生规则] 已派生 " + addedStar + " 条 owner=* 规则（仅第三方类）");
                }
            } catch (Throwable ignored) {
            }
        }
        if (cfg.restorerSeal) {
            try {
                int added = 0;
                for (String r : AgentConfig.DEFAULT_NATIVE_BLOCKS) {
                    CallFix wx = CallFix.parse(r);
                    if (wx == null || !wx.usable()) {
                        continue;
                    }
                    boolean dup = false;
                    for (int i2 = 0; i2 < cfg.callFixes.size(); i2++) {
                        CallFix ex = cfg.callFixes.get(i2);
                        if (ex.ownerPattern.equals(wx.ownerPattern) && ex.methodPattern.equals(wx.methodPattern)
                                && ex.descPattern.equals(wx.descPattern)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        cfg.callFixes.add(wx);
                        added++;
                    }
                }
                if (added > 0) {
                    AgentLog.info("[默认规则] 已追加内置调用点规则 " + added + " 条");
                }
            } catch (Throwable ignored) {
            }
        }
        // 通用防伪造死亡/防踢规则（结构性，默认不点名任何第三方类）
        try {
            int added191 = 0;
            for (String r : AgentConfig.DEFAULT_FAKEDEATH_BLOCKS) {
                CallFix fx = CallFix.parse(r);
                if (fx == null || !fx.usable()) {
                    continue;
                }
                boolean dup191 = false;
                for (int i191 = 0; i191 < cfg.callFixes.size(); i191++) {
                    CallFix ex191 = cfg.callFixes.get(i191);
                    if (ex191.ownerPattern.equals(fx.ownerPattern) && ex191.methodPattern.equals(fx.methodPattern)
                            && ex191.descPattern.equals(fx.descPattern)) {
                        dup191 = true;
                        break;
                    }
                }
                if (!dup191) {
                    cfg.callFixes.add(fx);
                    added191++;
                }
            }
            if (added191 > 0) {
                AgentLog.info("[伪死防护] 已追加调用点规则：killPlayer/forceHurt/safeEntity/换类工具/内嵌agent面/自定义通道静音 → 哑火（" + added191 + " 条）");
            }
        } catch (Throwable ignored) {
        }
        // 【第32轮修165】“能拦则拦”：MH循环构造 / 类定义 / 隐藏类直呼 → 拦（原来只记日志）
        if (cfg.reflectGuard) {
            try {
                int added165 = 0;
                for (String r : AgentConfig.DEFAULT_HARD_INVOKE_BLOCKS) {
                    CallFix hx = CallFix.parse(r);
                    if (hx == null || !hx.usable()) {
                        continue;
                    }
                    boolean dup165 = false;
                    for (int i165 = 0; i165 < cfg.callFixes.size(); i165++) {
                        CallFix ex = cfg.callFixes.get(i165);
                        if (ex.ownerPattern.equals(hx.ownerPattern) && ex.methodPattern.equals(hx.methodPattern)
                                && ex.descPattern.equals(hx.descPattern)) {
                            dup165 = true;
                            break;
                        }
                    }
                    if (!dup165) {
                        cfg.callFixes.add(hx);
                        added165++;
                    }
                }
                if (added165 > 0) {
                    AgentLog.info("[能拦则拦] 已追加调用点规则：MH循环 / 类定义 / 隐藏类直呼 → 拦（" + added165 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修166】文件护卫：第三方 NIO 删除/移动我方文件 → 拦（改指 HookBridge 包装；按路径选择性判）
        if (cfg.fileGuard) {
            try {
                int added166 = 0;
                for (String r : AgentConfig.DEFAULT_FILE_GUARD_BLOCKS) {
                    CallFix fx166 = CallFix.parse(r);
                    if (fx166 == null || !fx166.usable()) {
                        continue;
                    }
                    boolean dup166 = false;
                    for (int i166 = 0; i166 < cfg.callFixes.size(); i166++) {
                        CallFix ex = cfg.callFixes.get(i166);
                        if (ex.ownerPattern.equals(fx166.ownerPattern) && ex.methodPattern.equals(fx166.methodPattern)
                                && ex.descPattern.equals(fx166.descPattern)) {
                            dup166 = true;
                            break;
                        }
                    }
                    if (!dup166) {
                        cfg.callFixes.add(fx166);
                        added166++;
                    }
                }
                if (added166 > 0) {
                    AgentLog.info("[文件护卫] 已追加调用点规则：Files.delete/deleteIfExists/move → 拦（" + added166 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修166】兜底：第三方 removeShutdownHook → 哑火（不许拆我们的关服钩）
        if (cfg.exitGuard) {
            try {
                CallFix rsh = CallFix.parse("@third#java/lang/Runtime|removeShutdownHook|(Ljava/lang/Thread;)Z=NEUTER");
                if (rsh != null && rsh.usable()) {
                    boolean dupR = false;
                    for (int iR = 0; iR < cfg.callFixes.size(); iR++) {
                        CallFix ex = cfg.callFixes.get(iR);
                        if (ex.ownerPattern.equals(rsh.ownerPattern) && ex.methodPattern.equals(rsh.methodPattern)
                                && ex.descPattern.equals(rsh.descPattern)) {
                            dupR = true;
                            break;
                        }
                    }
                    if (!dupR) {
                        cfg.callFixes.add(rsh);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修167】线程池守卫：第三方 Executors.new* / ForkJoinPool.execute|submit|invoke → 哑火（防绕过 threadBlock 的池化线程）
        if (cfg.poolGuard) {
            try {
                int added167 = 0;
                for (String r : AgentConfig.DEFAULT_POOL_GUARD_BLOCKS) {
                    CallFix fx167 = CallFix.parse(r);
                    if (fx167 == null || !fx167.usable()) {
                        continue;
                    }
                    boolean dup167 = false;
                    for (int i167 = 0; i167 < cfg.callFixes.size(); i167++) {
                        CallFix ex = cfg.callFixes.get(i167);
                        if (ex.ownerPattern.equals(fx167.ownerPattern) && ex.methodPattern.equals(fx167.methodPattern)
                                && ex.descPattern.equals(fx167.descPattern)) {
                            dup167 = true;
                            break;
                        }
                    }
                    if (!dup167) {
                        cfg.callFixes.add(fx167);
                        added167++;
                    }
                }
                if (added167 > 0) {
                    AgentLog.info("[线程池守卫] 已追加调用点规则：Executors.new* / ForkJoinPool 提交 → 拦（" + added167 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
// 【第32轮修168】仪器面封锁：第三方对 Instrumentation 的调用 → 哑火（开局先入；有文件时由“解析后的兜底块”按开关补齐）
        if (cfg.instrGuard) {
            try {
                int added168 = 0;
                for (String r : AgentConfig.DEFAULT_INSTR_BLOCKS) {
                    CallFix fx168 = CallFix.parse(r);
                    if (fx168 == null || !fx168.usable()) {
                        continue;
                    }
                    boolean dup168 = false;
                    for (int i168 = 0; i168 < cfg.callFixes.size(); i168++) {
                        CallFix ex = cfg.callFixes.get(i168);
                        if (ex.ownerPattern.equals(fx168.ownerPattern) && ex.methodPattern.equals(fx168.methodPattern)
                                && ex.descPattern.equals(fx168.descPattern)) {
                            dup168 = true;
                            break;
                        }
                    }
                    if (!dup168) {
                        cfg.callFixes.add(fx168);
                        added168++;
                    }
                }
                if (added168 > 0) {
                    AgentLog.info("[仪器面封锁] 已追加调用点规则：Instrumentation 变压器/重定义/模块开放 → 拦（" + added168 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修169】远程装载面：第三方 URLClassLoader newInstance / addURL → 哑火（防“下载即加载”）
        if (cfg.guardClassLoader) {
            try {
                int added169 = 0;
                for (String r : AgentConfig.DEFAULT_REMOTE_BLOCKS) {
                    CallFix fx169 = CallFix.parse(r);
                    if (fx169 == null || !fx169.usable()) {
                        continue;
                    }
                    boolean dup169 = false;
                    for (int i169 = 0; i169 < cfg.callFixes.size(); i169++) {
                        CallFix ex = cfg.callFixes.get(i169);
                        if (ex.ownerPattern.equals(fx169.ownerPattern) && ex.methodPattern.equals(fx169.methodPattern)
                                && ex.descPattern.equals(fx169.descPattern)) {
                            dup169 = true;
                            break;
                        }
                    }
                    if (!dup169) {
                        cfg.callFixes.add(fx169);
                        added169++;
                    }
                }
                if (added169 > 0) {
                    AgentLog.info("[远程装载] 已追加调用点规则：URLClassLoader newInstance/addURL → 拦（" + added169 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修170】类定义封锁：第三方 defineClass 全形态 → 改指 HookBridge 包装（一律拦）
        if (cfg.defineGuard) {
            try {
                int added170 = 0;
                for (String r : AgentConfig.DEFAULT_DEFINE_BLOCKS) {
                    CallFix fx170 = CallFix.parse(r);
                    if (fx170 == null || !fx170.usable()) {
                        continue;
                    }
                    boolean dup170 = false;
                    for (int i170 = 0; i170 < cfg.callFixes.size(); i170++) {
                        CallFix ex = cfg.callFixes.get(i170);
                        if (ex.ownerPattern.equals(fx170.ownerPattern) && ex.methodPattern.equals(fx170.methodPattern)
                                && ex.descPattern.equals(fx170.descPattern)) {
                            dup170 = true;
                            break;
                        }
                    }
                    if (!dup170) {
                        cfg.callFixes.add(fx170);
                        added170++;
                    }
                }
                if (added170 > 0) {
                    AgentLog.info("[类定义封锁] 已追加调用点规则：defineClass → 拦（" + added170 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修168】线程冻结面：第三方 suspend/resume 其它线程 → 哑火
        if (cfg.threadBlock) {
            try {
                for (String r : AgentConfig.DEFAULT_THREAD_FREEZE_BLOCKS) {
                    CallFix tf = CallFix.parse(r);
                    if (tf != null && tf.usable() && !cfg.callFixes.contains(tf)) {
                        cfg.callFixes.add(tf);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修149/151】attach / 实体表判定：开局无条件先入
        //（无配置文件场景也生效；有文件时会被“解析后的兜底块”按开关重新补齐）
        if (cfg.attachGuard) {
            try {
                for (String r : AgentConfig.DEFAULT_ATTACH_BLOCKS) {
                    CallFix ax = CallFix.parse(r);
                    if (ax != null && ax.usable() && !cfg.callFixes.contains(ax)) {
                        cfg.callFixes.add(ax);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【修1003】写准入：开局无条件先入（拿到 Unsafe 也不许往我们身上写）
        if (cfg.accessAcl) {
            try {
                for (String r : AgentConfig.DEFAULT_ACCESS_ACL) {
                    CallFix ac = CallFix.parse(r);
                    if (ac != null && ac.usable() && !cfg.callFixes.contains(ac)) {
                        cfg.callFixes.add(ac);
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：静态规则表 parse 失败属构建期问题（影子同步审计覆盖），运行期再抛只会更糟。 */
            }
        }
        // 【修627 · A3 补口】Unsafe 枚举式获取：开局无条件先入（自毁链最后一环，默认开）
        if (cfg.unsafeEnumGuard) {
            try {
                for (String r : AgentConfig.DEFAULT_UNSAFE_ENUM_BLOCKS) {
                    CallFix ue = CallFix.parse(r);
                    if (ue != null && ue.usable() && !cfg.callFixes.contains(ue)) {
                        cfg.callFixes.add(ue);
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：规则表本身是静态常量，parse 失败只可能是常量写错 —— 那是构建期问题，
                   由影子同步审计（tools/shadow-sync-audit.py）兜底；运行期再抛只会更糟。 */
            }
        }
        if (cfg.entityGuardBypass) {
            try {
                for (String r : AgentConfig.DEFAULT_ENTITYGUARD_BLOCKS) {
                    CallFix eg = CallFix.parse(r);
                    if (eg != null && eg.usable() && !cfg.callFixes.contains(eg)) {
                        cfg.callFixes.add(eg);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        } // 【车45BY ·修562】「拦/哑火」规则块总闸（interfereRules）到此结束
        try {
            // 【车45BW ·修561】先把配置里的「值后跟注释」规范掉，再解析：否则修556 的严格解析会把
            //  `renderSilence=false  # 【车45BR…】` 判为非法 ⇒ 回退**默认 true** ⇒ 关掉的开关又被打开
            //（实机铁证：45BE/45BH/45BR 三轮的“关闭”全部没生效）。
            // 【修1050】审查 P0-8：配置文件完整性（TOFU + 篡改检测）
            //   公共可写目录里的 properties 零签名 ⇒ 任何 App 写一行 enabled=false 就关停 agent。
            //   这里：无签名 ⇒ 接受并签名；签名不符 ⇒ 安全键回滚为上次已签名副本，其余接受，并告警留档。
            //   注意顺序：**必须在 sanitizeConfigFile 之前判签名** —— sanitize 会改写文件正文，
            //   先改再判会把"我们自己规范化"误判成"第三方篡改"。
            try {
                int sig = ConfigSig.verify(path);
                if (sig == ConfigSig.TAMPERED) {
                    AgentLog.warn("[修1050 配置完整性] 配置文件签名不符（可能被第三方改过）：" + path
                            + " ⇒ 安全键将回滚为上次已签名值");
                    ActionLedger.record("configTamperSeen", path);
                    int rolled = ConfigSig.pinSafetyKeys(path);
                    if (rolled == 0) {
                        AgentLog.warn("[修1050 配置完整性] 无安全键变更（或上次副本缺失）⇒ 接受当前文件");
                    }
                } else if (sig == ConfigSig.UNSIGNED) {
                    AgentLog.info("[修1050 配置完整性] 首次读取未签名配置 ⇒ 接受并签名（TOFU）：" + path);
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:configSig");
            }
            sanitizeConfigFile(path);
            File f = new File(path);
            if (f.isFile()) {
                Properties p = new Properties();
                // 【2026-10-21 · 评审 P1-3】UTF-8 读（Properties.load(InputStream) 是 ISO-8859-1）。
                try (java.io.Reader in = new java.io.InputStreamReader(
                        new FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8)) {
                    p.load(in);
                }
                AgentConfig.markLoadActivity(); // 【第32轮修240 e6】配置装载活动戳（GuardDog：2 秒内不算开关漂移）
                // 【修986】结构全返回里"定向压 true"的方法名（逗号分隔）
                try {
                    String ft986 = p.getProperty("structuralForceTrue", null);
                    if (ft986 != null) {
                        cfg.structuralForceTrue.clear();
                        for (String one : ft986.split(",")) {
                            String t = one.trim();
                            if (!t.isEmpty()) {
                                cfg.structuralForceTrue.add(t.toLowerCase(java.util.Locale.ROOT));
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                // 【修985】结构全返回的返回类型档位（默认 V,Z = 旧行为）
                try {
                    // 【修990】文件命令通道默认关（命令走桥 /tb/agent-cmd）
                    cfg.cmdFileEnabled = readBool(p, "cmdFileEnabled", cfg.cmdFileEnabled);
                    cfg.moduleWatch = readBool(p, "moduleWatch", cfg.moduleWatch);   // 【修994】
                    String m985 = p.getProperty("structuralMode", cfg.structuralMode);
                    if (m985 != null && !m985.trim().isEmpty()) {
                        cfg.structuralMode = m985.trim().toUpperCase(java.util.Locale.ROOT);
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                cfg.enabled = readBool(p, "enabled", cfg.enabled);
                cfg.exitGuard = readBool(p, "exitGuard", cfg.exitGuard);
                cfg.threadBlock = readBool(p, "threadBlock", cfg.threadBlock);
                cfg.threadMark = readBool(p, "threadMark", cfg.threadMark);
                cfg.autoScope = readBool(p, "autoScope", cfg.autoScope);
                cfg.verbose = readBool(p, "verbose", cfg.verbose);
                cfg.quietRewriteLogs = readBool(p, "quietRewriteLogs", cfg.quietRewriteLogs);
                cfg.injectSweep = readBool(p, "injectSweep", cfg.injectSweep);
                cfg.injectSweepIntervalMs = Math.max(5000, readInt(p, "injectSweepIntervalMs", (int) cfg.injectSweepIntervalMs));
                cfg.nativeAudit = readBool(p, "nativeAudit", cfg.nativeAudit);
                cfg.neutralizeEnemyTransformers =
                        readBool(p, "neutralizeEnemyTransformers", cfg.neutralizeEnemyTransformers);
                cfg.nativeAuditIntervalMs = Math.max(3000, readInt(p, "nativeAuditIntervalMs", (int) cfg.nativeAuditIntervalMs));
                cfg.nativeAuditModsScan = readBool(p, "nativeAuditModsScan", cfg.nativeAuditModsScan);
                cfg.originTriple = readBool(p, "originTriple", cfg.originTriple); // 【第32轮修215】
                cfg.bootstrapDistrust = readBool(p, "bootstrapDistrust", cfg.bootstrapDistrust); // 【第32轮修215】
                cfg.dynamicAudit = readBool(p, "dynamicAudit", cfg.dynamicAudit); // 【第32轮修215】
                cfg.mixinShape = readBool(p, "mixinShape", cfg.mixinShape); // 【第32轮修215】
                cfg.lifeSourceTargets = readBool(p, "lifeSourceTargets", cfg.lifeSourceTargets); // 【第32轮修216】
                cfg.lifeSourceMethodCut = readBool(p, "lifeSourceMethodCut", cfg.lifeSourceMethodCut); // 【第32轮修225】
                cfg.busAudit = readBool(p, "busAudit", cfg.busAudit); // 【第32轮修226】
                cfg.antiProbe = readBool(p, "antiProbe", cfg.antiProbe); // 【第32轮修217】
                cfg.nativeGuard = readBool(p, "nativeGuard", cfg.nativeGuard); // 【第32轮修219】
                cfg.overwriteSeal = readBool(p, "overwriteSeal", cfg.overwriteSeal); // 【第32轮修220】
                cfg.injectRetrofit = readBool(p, "injectRetrofit", cfg.injectRetrofit); // 【第32轮修221】
                String naAllow213 = AgentConfig.trim(p.getProperty("nativeAuditAllow", ""));
                if (naAllow213.length() > 0) {
                    cfg.nativeAuditAllow = naAllow213;
                }
                cfg.techMaster = readBool(p, "techMaster", cfg.techMaster);
                cfg.interfereRules = readBool(p, "interfereRules", cfg.interfereRules); // 【车45BY ·修562】规则块总闸
                cfg.autoWrapGuard = readBool(p, "autoWrapGuard", cfg.autoWrapGuard);
                cfg.autoWrapLog = readBool(p, "autoWrapLog", cfg.autoWrapLog);
                cfg.mixinGuard = readBool(p, "mixinGuard", cfg.mixinGuard);
                cfg.globalMixinStrip = readBool(p, "globalMixinStrip", cfg.globalMixinStrip);
                cfg.mixinSeal = readBool(p, "mixinSeal", cfg.mixinSeal);
                // 【车45CL ·修566】mixinGuard 的点名范围（默认 true = 只对点名目标动手）
                cfg.mixinGuardOnlyDrill = readBool(p, "mixinGuardOnlyDrill", cfg.mixinGuardOnlyDrill);
                // 【车45CO ·修568】攻击面类机制的通用点名范围（默认 true）
                cfg.onlyDrillScope = readBool(p, "onlyDrillScope", cfg.onlyDrillScope);
                cfg.vanillaHostSeal = readBool(p, "vanillaHostSeal", cfg.vanillaHostSeal);   // 【CS46】封原版宿主（默认禁）
                cfg.pipelineReorder = readBool(p, "pipelineReorder", cfg.pipelineReorder);   // 【CS47】启动期抢管道末位
                String mgDrill567 = p.getProperty("mixinGuardDrillMods");
                if (mgDrill567 != null) {
                    cfg.mixinGuardDrillMods = mgDrill567.trim();
                }
                cfg.modTickSeal = readBool(p, "modTickSeal", cfg.modTickSeal);
                cfg.pseudoInstrSeal = readBool(p, "pseudoInstrSeal", cfg.pseudoInstrSeal); // 【第32轮修234】
                cfg.blockThirdPartyUnsafe = readBool(p, "blockThirdPartyUnsafe", cfg.blockThirdPartyUnsafe); // 【第32轮修105】
                String wIntv = p.getProperty("watchIntervalMs");
                if (wIntv != null && wIntv.trim().length() > 0) {
                    try {
                        cfg.watchIntervalMs = Math.max(300000L, Long.parseLong(wIntv.trim()));
                    } catch (Throwable ignored) {
                    }
                }
                String iTtl = p.getProperty("indexTtlMs");
                if (iTtl != null && iTtl.trim().length() > 0) {
                    try {
                        cfg.indexTtlMs = Math.max(1000L, Long.parseLong(iTtl.trim()));
                    } catch (Throwable ignored) {
                    }
                }
                String wSettle = p.getProperty("watchSettleMs");
                if (wSettle != null && wSettle.trim().length() > 0) {
                    try {
                        cfg.watchSettleMs = Math.max(0L, Long.parseLong(wSettle.trim()));
                    } catch (Throwable ignored) {
                    }
                }
                String mtAllow = p.getProperty("modTickSealAllow");
                if (mtAllow != null) {
                    cfg.modTickSealAllow = mtAllow.trim();
                }
                cfg.retrofitVanilla = readBool(p, "retrofitVanilla", cfg.retrofitVanilla);
                cfg.retrofitDelayMs = Math.max(120000L, readLong(p, "retrofitDelayMs", cfg.retrofitDelayMs));
                cfg.retrofitIntervalMs = Math.max(300000L, readLong(p, "retrofitIntervalMs", cfg.retrofitIntervalMs));
                // This maintenance pass has no self-discovery behavior. Even if an old
                // properties file enabled it, only the explicit drill target set is eligible.
                if (cfg.onlyDrillScope && cfg.drillScopeCsv().trim().isEmpty()) {
                    cfg.retrofitVanilla = false;
                }
                cfg.retrofitRequireWorld = readBool(p, "retrofitRequireWorld", cfg.retrofitRequireWorld);
                cfg.retrofitReadyTimeoutMs = readLong(p, "retrofitReadyTimeoutMs", cfg.retrofitReadyTimeoutMs);
                String mgAllow = p.getProperty("mixinGuardAllow");
                if (mgAllow != null) {
                    cfg.mixinGuardAllow = mgAllow.trim();
                }
                cfg.restoreClasses = readBool(p, "restoreClasses", cfg.restoreClasses);
                cfg.protectSelf = readBool(p, "protectSelf", cfg.protectSelf); // 【第32轮修88】
                cfg.blockCommandCancel = readBool(p, "blockCommandCancel", cfg.blockCommandCancel); // 【第32轮修89】
                cfg.screenFlashGuard = readBool(p, "screenFlashGuard", cfg.screenFlashGuard); // 【第32轮修95】
                cfg.interceptWhile = readBool(p, "interceptWhile", cfg.interceptWhile); // 【第32轮修148】
                cfg.reflectGuard = readBool(p, "reflectGuard", cfg.reflectGuard); // 【第32轮修148】
                cfg.attachGuard = readBool(p, "attachGuard", cfg.attachGuard); // 【第32轮修149】
                cfg.vanillaRefAudit = readBool(p, "vanillaRefAudit", cfg.vanillaRefAudit); // 【第32轮修150】
                cfg.reflectNames = AgentConfig.trim(p.getProperty("reflectNames", cfg.reflectNames)); // 【第32轮修150】
                cfg.entityGuardBypass = readBool(p, "entityGuardBypass", cfg.entityGuardBypass); // 【第32轮修151】
                cfg.hiddenAudit = readBool(p, "hiddenAudit", cfg.hiddenAudit); // 【第32轮修152】
                cfg.restorerSeal = readBool(p, "restorerSeal", cfg.restorerSeal); // 【第32轮修159】
                cfg.nativeAtomicSeal = readBool(p, "nativeAtomicSeal", cfg.nativeAtomicSeal); // 【修915】
                cfg.guardToken = AgentConfig.trim(p.getProperty("tbGuardToken", cfg.guardToken)); // 【第32轮修161】
                cfg.manualEditTrust = readBool(p, "manualEditTrust", cfg.manualEditTrust); // 【车45BG ·修551】手改信任
                // 【车45BJ ·修554】六类“常开手段”的开关（默认 true=现状）
                cfg.lateSweep = readBool(p, "lateSweep", cfg.lateSweep);
                cfg.sealEmergencyRewrite = readBool(p, "sealEmergencyRewrite", cfg.sealEmergencyRewrite);
                cfg.indyCallsiteLog = readBool(p, "indyCallsiteLog", cfg.indyCallsiteLog);
                cfg.lambdaSentinel = readBool(p, "lambdaSentinel", cfg.lambdaSentinel);
                cfg.neutralizerWatch = readBool(p, "neutralizerWatch", cfg.neutralizerWatch);
                cfg.hiddenClassLog = readBool(p, "hiddenClassLog", cfg.hiddenClassLog);
                cfg.coremodRegistryLog = readBool(p, "coremodRegistryLog", cfg.coremodRegistryLog);
                // 【车45BO ·修557】修328 误封修补：开关 + 点名范围 + 手工豁免
                cfg.rebuildSilence = readBool(p, "rebuildSilence", cfg.rebuildSilence);
                cfg.rebuildSilenceOnlyDrill = readBool(p, "rebuildSilenceOnlyDrill", cfg.rebuildSilenceOnlyDrill);
                cfg.heldNsExtra = AgentConfig.trim(p.getProperty("heldNsExtra", cfg.heldNsExtra));
                // 【修626-R】451 豁免总闸（默认 false = 取消豁免；用户指令）
                cfg.heldExempt = readBool(p, "heldExempt", cfg.heldExempt);
                cfg.preReadyDefense = readBool(p, "preReadyDefense", cfg.preReadyDefense);
                cfg.autoSealInjected = readBool(p, "autoSealInjected", cfg.autoSealInjected);
                cfg.stripOverridesAuto = readBool(p, "stripOverridesAuto", cfg.stripOverridesAuto);
                cfg.startupPrefixScan = readBool(p, "startupPrefixScan", cfg.startupPrefixScan);
                cfg.fingerprintSeal = readBool(p, "fingerprintSeal", cfg.fingerprintSeal);
                cfg.fingerprintTokens = AgentConfig.trim(p.getProperty("fingerprintTokens", cfg.fingerprintTokens));
                cfg.noRetreatCritical = readBool(p, "noRetreatCritical", cfg.noRetreatCritical);
                cfg.behaviorSeal = readBool(p, "behaviorSeal", cfg.behaviorSeal);
                cfg.preSealVerify = readBool(p, "preSealVerify", cfg.preSealVerify);
                cfg.crashAutoExclude = readBool(p, "crashAutoExclude", cfg.crashAutoExclude);
                cfg.crashRecentMax = readInt(p, "crashRecentMax", cfg.crashRecentMax);
                cfg.noSealTtlHours = readInt(p, "noSealTtlHours", cfg.noSealTtlHours);
                cfg.noSealStrikes = readInt(p, "noSealStrikes", cfg.noSealStrikes);
                cfg.trustPublicFlags = readBool(p, "trustPublicFlags", cfg.trustPublicFlags);
                cfg.jarPreflight = readBool(p, "jarPreflight", cfg.jarPreflight);
                cfg.neverTouch = p.getProperty("neverTouch", cfg.neverTouch == null ? "" : cfg.neverTouch);
                cfg.neverTouchDefault = readBool(p, "neverTouchDefault", cfg.neverTouchDefault);
                // 【修662】盟友 mod 名单：命中者一个字节都不改（判据在 InterventionPolicy.decide）
                cfg.allyMods = p.getProperty("allyMods", cfg.allyMods == null ? "" : cfg.allyMods);
                cfg.allyExecAudit = readBool(p, "allyExecAudit", cfg.allyExecAudit); // 【修690 D1】盟友执行代只审计
                cfg.allyStrictSource = readBool(p, "allyStrictSource", cfg.allyStrictSource); // 【修690 D1】执行代来源双证
                cfg.orphanLoaderAudit = readBool(p, "orphanLoaderAudit", cfg.orphanLoaderAudit); // 【修690 D3】私生加载器审计
                cfg.launchPipeBodyAudit = readBool(p, "launchPipeBodyAudit", cfg.launchPipeBodyAudit); // 【修690 D2】TCL 方法体自证
                cfg.criticalMethodBaseline = readBool(p, "criticalMethodBaseline", cfg.criticalMethodBaseline); // 【修690 D4】
                cfg.criticalMethodRestore = readBool(p, "criticalMethodRestore", cfg.criticalMethodRestore); // 【修690 D4】
                cfg.logMaxLines = readInt(p, "logMaxLines", cfg.logMaxLines);
                cfg.safeMode = readBool(p, "safeMode", cfg.safeMode);
                // 【修626-BQ】★对齐 mod 侧★：标记文件与系统属性也能让 agent 进安全模式
                //   （此前只有 mod 的 mixin 会看标记文件 ⇒ "放个文件就全关"是假的 ✗）
                try {
                    if (new java.io.File("/storage/emulated/0/FCL/terminalbane-safemode.txt").isFile()) {
                        cfg.safeMode = true;
                        AgentLog.warn("[修626-BQ 安全模式] 检测到标记文件 terminalbane-safemode.txt ⇒ agent 也进安全模式（不装 transformer）");
                    }
                    if ("1".equals(System.getProperty("terminalbane.safeMode", "0"))) {
                        cfg.safeMode = true;
                        AgentLog.warn("[修626-BQ 安全模式] 检测到 -Dterminalbane.safeMode=1 ⇒ agent 也进安全模式");
                    }
                } catch (Throwable ignored) {
                }
                cfg.proposeOnly = readBool(p, "proposeOnly", cfg.proposeOnly);
                // 【CR86a】拦截档位（与 mod 侧同名同刻度）：0 观测 / 1 防御 / 2 标准。
                //   非法值一律夹回 0..2 —— 写错数字不该变成"意外的全开"或"意外的全关"。
                cfg.interceptionTier = Math.max(0, Math.min(2,
                        readInt(p, "interceptionTier", cfg.interceptionTier)));
                // 【修1050】审查 P0-3：记下"配置文件里显式写的档位"（写的是几就是几，没写 = -1）。
                //   运行期降档时用它判断"这是不是用户自己的选择"——对手反射调 setInterceptionTier(0)
                //   不会同时改配置文件，于是会被降档守卫拦下。
                try {
                    String tierRaw = AgentConfig.trim(p.getProperty("interceptionTier", ""));
                    CONFIGURED_TIER = tierRaw.length() == 0 ? -1 : Integer.parseInt(tierRaw);
                } catch (Throwable ignored) {
                    CONFIGURED_TIER = -1;
                }
                cfg.mixinSealNeedsAttribution = readBool(p, "mixinSealNeedsAttribution", cfg.mixinSealNeedsAttribution);
                // 【审查 P0-3】这两个"逃生闸"原来**从未被读**（属假开关）：现在真正生效
                cfg.learnOpponentJars = readBool(p, "learnOpponentJars", cfg.learnOpponentJars);
                cfg.opponentJarAllReturn = readBool(p, "opponentJarAllReturn", cfg.opponentJarAllReturn);
                // 【修 · 全返回对实体没生效】之前这个字段根本没有从 properties 读：文件写 true 启动后仍是
                //   AgentConfig 默认 false；修了 explicit 之后更会把"用户写了 true"卡死在 false。
                cfg.allReturnStructural = readBool(p, "allReturnStructural", cfg.allReturnStructural);
                // 【修 · 全返回关闭不同步】记住"用户是否显式写了 allReturnStructural"：
                //   只要文件里存在这个键（true 或 false）就是显式设定；未写才由策略（学到对手）决定。
                cfg.allReturnStructuralExplicit = p.getProperty("allReturnStructural") != null;
                // 【全返回 · 打开即生效】自动对 /mods/ 外部模组类应用结构全返回
                cfg.allReturnAuto = readBool(p, "allReturnAuto", cfg.allReturnAuto);
                // 【20261224 · 回响对等】Java 层拦截开关（默认 true；文件可覆盖；mod runtimeOnly 热写）
                cfg.echoClinitCatch = readBool(p, "echoClinitCatch", cfg.echoClinitCatch);
                cfg.echoFmlSink = readBool(p, "echoFmlSink", cfg.echoFmlSink);
                cfg.echoModelFallback = readBool(p, "echoModelFallback", cfg.echoModelFallback);
                cfg.echoFieldProtect = readBool(p, "echoFieldProtect", cfg.echoFieldProtect);
                cfg.echoLoopGuard = readBool(p, "echoLoopGuard", cfg.echoLoopGuard);
                cfg.refSealOpponents = readBool(p, "refSealOpponents", cfg.refSealOpponents);
                cfg.autoSealNeedsApproval = readBool(p, "autoSealNeedsApproval", cfg.autoSealNeedsApproval); // 【修626-CS】自动封印须先批准
                String so626w = AgentConfig.trim(p.getProperty("stripOverrides", ""));
                if (so626w.length() > 0) {
                    cfg.stripOverrides.clear();
                    for (String one : so626w.split("[,;\\s]+")) {
                        if (one.trim().length() > 3) {
                            cfg.stripOverrides.add(one.trim());
                        }
                    }
                }
                cfg.transformerHeartbeat = readBool(p, "transformerHeartbeat", cfg.transformerHeartbeat); // 【第32轮修161】
                cfg.integrityAudit = readBool(p, "integrityAudit", cfg.integrityAudit); // 【第32轮修161】
                cfg.fileGuard = readBool(p, "fileGuard", cfg.fileGuard); // 【第32轮修166】
                cfg.indyHardSeal = readBool(p, "indyHardSeal", cfg.indyHardSeal); // 【修349-W14】动态调用点整类封印（默认关）
                cfg.poolGuard = readBool(p, "poolGuard", cfg.poolGuard); // 【第32轮修167】
                cfg.instrGuard = readBool(p, "instrGuard", cfg.instrGuard); // 【第32轮修168】
                cfg.selfBaseline = readBool(p, "selfBaseline", cfg.selfBaseline); // 【第32轮修169】
                cfg.selfBodyGuard = readBool(p, "selfBodyGuard", cfg.selfBodyGuard); // 【修1276】
                cfg.defineGuard = readBool(p, "defineGuard", cfg.defineGuard); // 【第32轮修170】
                cfg.counterIntel = readBool(p, "counterIntel", cfg.counterIntel); // 【第32轮修173】
                try {
                    cfg.heartbeatIntervalMs = Integer.parseInt(AgentConfig.trim(p.getProperty("heartbeatIntervalMs",
                            String.valueOf(cfg.heartbeatIntervalMs))));
                    // 【CR88h】注释里写了"下限 2000"，但代码一直没钳 —— 写 1 会让心跳线程
                    // 每毫秒写一次盘（实机会卡到没法玩）。按注释补上钳制。
                    if (cfg.heartbeatIntervalMs < 2000) {
                        AgentLog.warn("[配置] heartbeatIntervalMs=" + cfg.heartbeatIntervalMs
                                + " 低于下限 ⇒ 按 2000ms 处理");
                        cfg.heartbeatIntervalMs = 2000;
                    }
                } catch (Throwable ignored) {
                }
                // ── 【修1024】控制面 / 档位对齐 / 自证健康 新键（与 AgentConfig 字段、Template 三处齐）──
                cfg.agentCmdSigRequired = readBool(p, "agentCmdSigRequired", cfg.agentCmdSigRequired);
                cfg.securityFloor = readBool(p, "securityFloor", cfg.securityFloor);
                cfg.tierAlignWithMod = readBool(p, "tierAlignWithMod", cfg.tierAlignWithMod);
                try {
                    cfg.heartbeatQuickMs = Integer.parseInt(AgentConfig.trim(p.getProperty("heartbeatQuickMs",
                            String.valueOf(cfg.heartbeatQuickMs))));
                    if (cfg.heartbeatQuickMs < 1000) {
                        cfg.heartbeatQuickMs = 1000;   // 快检下限 1s：再低就是纯烧 CPU
                    }
                    if (cfg.heartbeatQuickMs > 10000) {
                        cfg.heartbeatQuickMs = 10000;  // 快检上限 10s：再高就失去"空窗 ≤10s"的意义
                    }
                } catch (Throwable t) {
                    AgentLog.count("silent:config");
                }
                cfg.guardNative = readBool(p, "guardNative", cfg.guardNative);
                cfg.guardJna = readBool(p, "guardJna", cfg.guardJna);
                cfg.guardUnsafe = readBool(p, "guardUnsafe", cfg.guardUnsafe);
                cfg.guardAsm = readBool(p, "guardAsm", cfg.guardAsm);
                cfg.guardJavassist = readBool(p, "guardJavassist", cfg.guardJavassist);
                cfg.guardClassLoader = readBool(p, "guardClassLoader", cfg.guardClassLoader);
                cfg.guardModLauncher = readBool(p, "guardModLauncher", cfg.guardModLauncher);
                cfg.guardMixin = readBool(p, "guardMixin", cfg.guardMixin);
                cfg.strictBlock = readBool(p, "strictBlock", cfg.strictBlock);
                cfg.resolveGate = readBool(p, "resolveGate", cfg.resolveGate);
                String md = AgentConfig.trim(p.getProperty("modsDir", ""));
                if (md.length() > 0) {
                    cfg.modsDir = md;
                }
                String extra = AgentConfig.trim(p.getProperty("extraPrefixes", ""));
                if (extra.length() > 0) {
                    for (String s : extra.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.prefixes.add(s.trim());
                        }
                    }
                }
                String sm = p.getProperty("sealMethods");
                if (sm != null) {
                    cfg.sealMethods.clear();
                    for (String s : sm.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.sealMethods.add(s.trim());
                        }
                    }
                }
                String sc = AgentConfig.trim(p.getProperty("sealClasses", ""));
                if (sc.length() > 0) {
                    for (String s : sc.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.sealClasses.add(s.trim());
                        }
                    }
                }
                String st = AgentConfig.trim(p.getProperty("sealTargets", ""));
                if (st.length() > 0) {
                    for (String s : st.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.sealTargets.add(s.trim());
                        }
                    }
                }
                // 【修744】就绪门豁免名单（逗号分隔；小写斜杠子串）——只给"必须提前拦"的类用
                String prc = AgentConfig.trim(p.getProperty("preReadyCallFixAllow", ""));
                if (prc.length() > 0) {
                    for (String s : prc.split(",")) {
                        String t = AgentConfig.trim(s);
                        if (t.length() > 0) {
                            cfg.preReadyCallFixAllow.add(t.replace('.', '/').toLowerCase(java.util.Locale.ROOT));
                        }
                    }
                }
                // 【第32轮修91】结构全返回（白名单触发）
                // 【审查 P0-2】安全默认由模板提供；**用户显式 true 必须生效**；显式 false 只用于阻止自动打开（见 OpponentJars.mergeInto）。
                //   原来这里的强制 false 与 explicit 判据组成三重互锁 ⇒ 本轮"学到对手⇒结构全返回"永远不可达。
                // 【修300 · All-return 接线（B 路线）】守卫 / 表对象自动哑火（开关 ＋ 阈值 ＋ 两张词表）
                cfg.tableSilence = readBool(p, "tableSilence", cfg.tableSilence);
                String tsm = AgentConfig.trim(p.getProperty("tableSilenceMax", ""));
                if (tsm.length() > 0) {
                    try {
                        cfg.tableSilenceMax = Integer.parseInt(tsm.trim());
                    } catch (Throwable ignored) {
                    }
                }
                String tsg = AgentConfig.trim(p.getProperty("tableSilenceGuardWords", ""));
                if (tsg.length() > 0) {
                    cfg.tableSilenceGuardWords = tsg;
                }
                String tsb = AgentConfig.trim(p.getProperty("tableSilenceBoxWords", ""));
                if (tsb.length() > 0) {
                    cfg.tableSilenceBoxWords = tsb;
                }
                // 【修302 · 深挖渲染回调】渲染事件回调的方法级哑火（开关 + 放开档 + 阈值）
                cfg.renderSilence = readBool(p, "renderSilence", cfg.renderSilence);
                cfg.renderSilenceAll = readBool(p, "renderSilenceAll", cfg.renderSilenceAll);
                String rsm = AgentConfig.trim(p.getProperty("renderSilenceMax", ""));
                if (rsm.length() > 0) {
                    try {
                        cfg.renderSilenceMax = Integer.parseInt(rsm.trim());
                    } catch (Throwable ignored) {
                    }
                }
                // 【修304/305】对手 coremod 补丁器旁路（开关 ＋ 放开档 ＋ 阈值）
                cfg.patcherSilence = readBool(p, "patcherSilence", cfg.patcherSilence);
                cfg.patcherSilenceAll = readBool(p, "patcherSilenceAll", cfg.patcherSilenceAll);
                String psm = AgentConfig.trim(p.getProperty("patcherSilenceMax", ""));
                if (psm.length() > 0) {
                    try {
                        cfg.patcherSilenceMax = Integer.parseInt(psm.trim());
                    } catch (Throwable ignored) {
                    }
                }
                // 【车45CZ · 修574】渲染链注入点名（默认开）
                cfg.renderChainAudit = readBool(p, "renderChainAudit", cfg.renderChainAudit);
                cfg.renderChainSeal = readBool(p, "renderChainSeal", cfg.renderChainSeal); // 【车45DH · 修579】
                cfg.jvmtiSelfGuard = readBool(p, "jvmtiSelfGuard", cfg.jvmtiSelfGuard); // 【车45DJ · 修581】
                cfg.ffmFormProbe = readBool(p, "ffmFormProbe", cfg.ffmFormProbe); // 【车45DJ · 修581】
                cfg.bootHeal = readBool(p, "bootHeal", cfg.bootHeal); // 【车45DO · 修585】
                cfg.reentryRepair = readBool(p, "reentryRepair", cfg.reentryRepair); // 【修670】
                cfg.classNameGuard = readBool(p, "classNameGuard", cfg.classNameGuard); // 【修741】
                cfg.safeModeRepair = readBool(p, "safeModeRepair", cfg.safeModeRepair); // 【修671】
                cfg.ffmDowngrade = readBool(p, "ffmDowngrade", cfg.ffmDowngrade); // 【车45DS · 修588】
                cfg.ffmDowngradeEscalate = readBool(p, "ffmDowngradeEscalate", cfg.ffmDowngradeEscalate); // 【车45EA · 修592】
                // 【修308】原版类内的非白名单调用点（coremod 注入痕）⇒ 哑火 ＋ 白名单追加
                cfg.vanillaThirdPartyNeuter = readBool(p, "vanillaThirdPartyNeuter", cfg.vanillaThirdPartyNeuter);
                cfg.callFixOff = readBool(p, "callFixOff", cfg.callFixOff);   // 【CS36】调用点修复总开关
                // 【20261224】改血读锁 getter 闸门 / 反射缓存盾开关（默认 true）
                cfg.healthGetterShield = readBool(p, "healthGetterShield", cfg.healthGetterShield);
                cfg.reflectCacheShield = readBool(p, "reflectCacheShield", cfg.reflectCacheShield);
                cfg.antiPurge = readBool(p, "antiPurge", cfg.antiPurge);      // 【CS43】配置防改守卫开关
                // 【修314-B】调用点替换试点（HookBridge 桥）
                cfg.bridgeGuards = readBool(p, "bridgeGuards", cfg.bridgeGuards);
                cfg.bridgePrecheck = readBool(p, "bridgePrecheck", cfg.bridgePrecheck);
                // 【CR88b · A2】字段写重定向（第三方写我方配置字段 ⇒ 丢弃/改指写闸）
                cfg.fieldWriteGuard = readBool(p, "fieldWriteGuard", cfg.fieldWriteGuard);
                // 【CR88c · A1】字段读重定向（外部模组 FieldHandler.getField → 真实读；第三方读我方开关 → 默认值）
                cfg.fieldReadGuard = readBool(p, "fieldReadGuard", cfg.fieldReadGuard);
                // 【修628 · A3 补口】Unsafe 枚举式获取封锁（getDeclaredFields 按类型取 theUnsafe）
                cfg.unsafeEnumGuard = readBool(p, "unsafeEnumGuard", cfg.unsafeEnumGuard);
                // 【修1003】写准入（反射 / Unsafe 落笔 → AccessAcl）
                cfg.accessAcl = readBool(p, "accessAcl", cfg.accessAcl);
                // 【修1005】组合规则（只留证）：NAME|TYPE|REQ|p1;p2;… ，多条用 ~ 分隔
                cfg.comboAudit = readBool(p, "comboAudit", cfg.comboAudit);
                cfg.comboRules.clear();
                String comboRaw = AgentConfig.trim(p.getProperty("comboRules", ""));
                if (!comboRaw.isEmpty()) {
                    for (String s : comboRaw.split(java.util.regex.Pattern.quote(AgentConfig.CALL_FIX_SEPARATOR))) {
                        if (!s.trim().isEmpty()) {
                            cfg.comboRules.add(s.trim());
                        }
                    }
                }
                ComboScan.reset();
                // 【修628 · A1 补口】实体存储写拦截（第三方换 byId/byUuid/entityMap/position 引用 → 丢弃）
                cfg.entityStoreWriteGuard = readBool(p, "entityStoreWriteGuard", cfg.entityStoreWriteGuard);
                // 【修633】自证扫描总闸（原来只有 -Dtb.auditSweep 系统属性 ⇒ 用户改不了 ⇒ 四套扫描从未跑过）
                cfg.auditSweep = readBool(p, "auditSweep", cfg.auditSweep);
                String owe = AgentConfig.trim(p.getProperty("ownerWhitelistExtra", ""));
                if (owe.length() > 0) {
                    cfg.ownerWhitelistExtra = owe;
                }
                // 【接手轮 · 2026-10-17】显式写死的对手特征段（下一局开局即生效，不必等它再露面）
                String otk = AgentConfig.trim(p.getProperty("opponentTokens", ""));
                if (otk.length() > 0) {
                    for (String s : otk.split("[,;\\s]+")) {
                        if (s.trim().length() >= 4) {
                            OpponentJars.addExplicit(s.trim());
                        }
                    }
                }
                String srt = AgentConfig.trim(p.getProperty("structuralTargets", ""));
                if (srt.length() > 0) {
                    for (String s : srt.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.structuralTargets.add(s.trim());
                        }
                    }
                }
                String lf = AgentConfig.trim(p.getProperty("logFile", ""));
                if (lf.length() > 0) {
                    cfg.logFile = lf;
                }
                // 第28轮修18：调用点修复规则（逗号会撞描述符，所以用 ~ 分隔多条）
                String cf = p.getProperty("callFixes");
                if (cf != null) {
                    cfg.callFixes.clear();
                    for (String s : cf.split(AgentConfig.CALL_FIX_SEPARATOR)) {
                        CallFix fx = CallFix.parse(s);
                        if (fx == null) {
                            if (AgentConfig.trim(s).length() > 0) {
                                AgentLog.warn("callFixes 规则无法解析（忽略）：" + AgentConfig.trim(s));
                            }
                            continue;
                        }
                        if (!fx.usable()) {
                            AgentLog.warn("callFixes 规则过于宽泛且无法预筛（忽略）：" + fx.describe());
                            continue;
                        }
                        cfg.callFixes.add(fx);
                    }
                }
                // 【修626-CS43】记下"第二套规则块"的起点：interfereRules=false 时要把这一段整体丢弃
                //   （历史缺口：总闸只覆盖第一套块，第二套块照旧追加 ⇒ 总闸等于半个开关）
                interfereTailStart = cfg.callFixes.size();
                // 【第32轮修89】设备配置里若自带 callFixes，会在上面被"重新加载"（clear 后重填）——
                // 这里再兜一次，保证「命令解锁」规则无论配置文件怎么写都会生效。
                if (cfg.blockCommandCancel) {
                    try {
                        CallFix cfx = CallFix.parse("*#net/minecraftforge/event/CommandEvent|setCanceled|*=NEUTER");
                        if (cfx != null && cfx.usable() && !cfg.callFixes.contains(cfx)) {
                            cfg.callFixes.add(cfx);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // 不再内置第三方类名/方法名封印规则。
                // 任何类级或方法级目标都必须来自用户明确配置，并由上游精确 descriptor/来源门校验；
                // 这样配置解析不会把某个第三方实现变成隐式攻击目标。
                // 【第32轮修149】attach / loadAgent 链：同「白闪抑制」一样兜底 —— 无论设备配置里 callFixes 怎么写，这几条都在。
                if (cfg.attachGuard) {
                    try {
                        for (String r : AgentConfig.DEFAULT_ATTACH_BLOCKS) {
                            CallFix ax = CallFix.parse(r);
                            if (ax != null && ax.usable() && !cfg.callFixes.contains(ax)) {
                                cfg.callFixes.add(ax);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // 【修1003】写准入：配置文件怎么写都在（否则用户清一次 callFixes 就永久失效）。
                if (cfg.accessAcl) {
                    try {
                        for (String r : AgentConfig.DEFAULT_ACCESS_ACL) {
                            CallFix ac = CallFix.parse(r);
                            if (ac != null && ac.usable() && !cfg.callFixes.contains(ac)) {
                                cfg.callFixes.add(ac);
                            }
                        }
                    } catch (Throwable ignored) {
                        /* 允许：同上。 */
                    }
                }
                // 【修627 · A3 补口】Unsafe 枚举式获取：同「白闪抑制」一样兜底（配置文件怎么写都在）。
                if (cfg.unsafeEnumGuard) {
                    try {
                        for (String r : AgentConfig.DEFAULT_UNSAFE_ENUM_BLOCKS) {
                            CallFix ue = CallFix.parse(r);
                            if (ue != null && ue.usable() && !cfg.callFixes.contains(ue)) {
                                cfg.callFixes.add(ue);
                            }
                        }
                    } catch (Throwable ignored) {
                        /* 允许：同上，静态规则表 parse 失败属构建期问题，影子同步审计已覆盖。 */
                    }
                }
                // 【第32轮修151】实体表保护判定：同「白闪抑制」一样兜底。
                if (cfg.entityGuardBypass) {
                    try {
                        for (String r : AgentConfig.DEFAULT_ENTITYGUARD_BLOCKS) {
                            CallFix eg = CallFix.parse(r);
                            if (eg != null && eg.usable() && !cfg.callFixes.contains(eg)) {
                                cfg.callFixes.add(eg);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
        if (cfg.restorerSeal) {
            try {
                int added = 0;
                for (String r : AgentConfig.DEFAULT_NATIVE_BLOCKS) {
                    CallFix wx = CallFix.parse(r);
                    if (wx == null || !wx.usable()) {
                        continue;
                    }
                    boolean dup = false;
                    for (int i2 = 0; i2 < cfg.callFixes.size(); i2++) {
                        CallFix ex = cfg.callFixes.get(i2);
                        if (ex.ownerPattern.equals(wx.ownerPattern) && ex.methodPattern.equals(wx.methodPattern)
                                && ex.descPattern.equals(wx.descPattern)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        cfg.callFixes.add(wx);
                        added++;
                    }
                }
                if (added > 0) {
                    AgentLog.info("[默认规则] 已追加内置调用点规则 " + added + " 条");
                }
            } catch (Throwable ignored) {
            }
        }
        // 通用防伪造死亡/防踢规则（结构性，默认不点名任何第三方类）
        try {
            int added191 = 0;
            // 【车45BZ ·修563】总闸：interfereRules=false ⇒这处（原来无条件追加）也不入列
            for (String r : (cfg.interfereRules ? java.util.Arrays.asList(AgentConfig.DEFAULT_FAKEDEATH_BLOCKS) : java.util.Collections.<String>emptyList())) {
                CallFix fx = CallFix.parse(r);
                if (fx == null || !fx.usable()) {
                    continue;
                }
                boolean dup191 = false;
                for (int i191 = 0; i191 < cfg.callFixes.size(); i191++) {
                    CallFix ex191 = cfg.callFixes.get(i191);
                    if (ex191.ownerPattern.equals(fx.ownerPattern) && ex191.methodPattern.equals(fx.methodPattern)
                            && ex191.descPattern.equals(fx.descPattern)) {
                        dup191 = true;
                        break;
                    }
                }
                if (!dup191) {
                    cfg.callFixes.add(fx);
                    added191++;
                }
            }
            if (added191 > 0) {
                AgentLog.info("[伪死防护] 已追加调用点规则：killPlayer/forceHurt/safeEntity/换类工具/内嵌agent面/自定义通道静音 → 哑火（" + added191 + " 条）");
            }
        } catch (Throwable ignored) {
        }
        // 【第32轮修165】“能拦则拦”：MH循环构造 / 类定义 / 隐藏类直呼 → 拦（原来只记日志）
        if (cfg.reflectGuard) {
            try {
                int added165 = 0;
                for (String r : AgentConfig.DEFAULT_HARD_INVOKE_BLOCKS) {
                    CallFix hx = CallFix.parse(r);
                    if (hx == null || !hx.usable()) {
                        continue;
                    }
                    boolean dup165 = false;
                    for (int i165 = 0; i165 < cfg.callFixes.size(); i165++) {
                        CallFix ex = cfg.callFixes.get(i165);
                        if (ex.ownerPattern.equals(hx.ownerPattern) && ex.methodPattern.equals(hx.methodPattern)
                                && ex.descPattern.equals(hx.descPattern)) {
                            dup165 = true;
                            break;
                        }
                    }
                    if (!dup165) {
                        cfg.callFixes.add(hx);
                        added165++;
                    }
                }
                if (added165 > 0) {
                    AgentLog.info("[能拦则拦] 已追加调用点规则：MH循环 / 类定义 / 隐藏类直呼 → 拦（" + added165 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修166】文件护卫：第三方 NIO 删除/移动我方文件 → 拦（改指 HookBridge 包装；按路径选择性判）
        if (cfg.fileGuard) {
            try {
                int added166 = 0;
                for (String r : AgentConfig.DEFAULT_FILE_GUARD_BLOCKS) {
                    CallFix fx166 = CallFix.parse(r);
                    if (fx166 == null || !fx166.usable()) {
                        continue;
                    }
                    boolean dup166 = false;
                    for (int i166 = 0; i166 < cfg.callFixes.size(); i166++) {
                        CallFix ex = cfg.callFixes.get(i166);
                        if (ex.ownerPattern.equals(fx166.ownerPattern) && ex.methodPattern.equals(fx166.methodPattern)
                                && ex.descPattern.equals(fx166.descPattern)) {
                            dup166 = true;
                            break;
                        }
                    }
                    if (!dup166) {
                        cfg.callFixes.add(fx166);
                        added166++;
                    }
                }
                if (added166 > 0) {
                    AgentLog.info("[文件护卫] 已追加调用点规则：Files.delete/deleteIfExists/move → 拦（" + added166 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修166】兜底：第三方 removeShutdownHook → 哑火（不许拆我们的关服钩）
        if (cfg.exitGuard) {
            try {
                CallFix rsh = CallFix.parse("@third#java/lang/Runtime|removeShutdownHook|(Ljava/lang/Thread;)Z=NEUTER");
                if (rsh != null && rsh.usable()) {
                    boolean dupR = false;
                    for (int iR = 0; iR < cfg.callFixes.size(); iR++) {
                        CallFix ex = cfg.callFixes.get(iR);
                        if (ex.ownerPattern.equals(rsh.ownerPattern) && ex.methodPattern.equals(rsh.methodPattern)
                                && ex.descPattern.equals(rsh.descPattern)) {
                            dupR = true;
                            break;
                        }
                    }
                    if (!dupR) {
                        cfg.callFixes.add(rsh);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修167】线程池守卫：第三方 Executors.new* / ForkJoinPool.execute|submit|invoke → 哑火（防绕过 threadBlock 的池化线程）
        if (cfg.poolGuard) {
            try {
                int added167 = 0;
                for (String r : AgentConfig.DEFAULT_POOL_GUARD_BLOCKS) {
                    CallFix fx167 = CallFix.parse(r);
                    if (fx167 == null || !fx167.usable()) {
                        continue;
                    }
                    boolean dup167 = false;
                    for (int i167 = 0; i167 < cfg.callFixes.size(); i167++) {
                        CallFix ex = cfg.callFixes.get(i167);
                        if (ex.ownerPattern.equals(fx167.ownerPattern) && ex.methodPattern.equals(fx167.methodPattern)
                                && ex.descPattern.equals(fx167.descPattern)) {
                            dup167 = true;
                            break;
                        }
                    }
                    if (!dup167) {
                        cfg.callFixes.add(fx167);
                        added167++;
                    }
                }
                if (added167 > 0) {
                    AgentLog.info("[线程池守卫] 已追加调用点规则：Executors.new* / ForkJoinPool 提交 → 拦（" + added167 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
// 【第32轮修168】仪器面封锁（解析后兜底）：按开关重灌
        if (cfg.instrGuard) {
            try {
                int added168 = 0;
                for (String r : AgentConfig.DEFAULT_INSTR_BLOCKS) {
                    CallFix fx168 = CallFix.parse(r);
                    if (fx168 == null || !fx168.usable()) {
                        continue;
                    }
                    boolean dup168 = false;
                    for (int i168 = 0; i168 < cfg.callFixes.size(); i168++) {
                        CallFix ex = cfg.callFixes.get(i168);
                        if (ex.ownerPattern.equals(fx168.ownerPattern) && ex.methodPattern.equals(fx168.methodPattern)
                                && ex.descPattern.equals(fx168.descPattern)) {
                            dup168 = true;
                            break;
                        }
                    }
                    if (!dup168) {
                        cfg.callFixes.add(fx168);
                        added168++;
                    }
                }
                if (added168 > 0) {
                    AgentLog.info("[仪器面封锁] 已追加调用点规则：Instrumentation 变压器/重定义/模块开放 → 拦（" + added168 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修169】远程装载面：第三方 URLClassLoader newInstance / addURL → 哑火（防“下载即加载”）
        if (cfg.guardClassLoader) {
            try {
                int added169 = 0;
                for (String r : AgentConfig.DEFAULT_REMOTE_BLOCKS) {
                    CallFix fx169 = CallFix.parse(r);
                    if (fx169 == null || !fx169.usable()) {
                        continue;
                    }
                    boolean dup169 = false;
                    for (int i169 = 0; i169 < cfg.callFixes.size(); i169++) {
                        CallFix ex = cfg.callFixes.get(i169);
                        if (ex.ownerPattern.equals(fx169.ownerPattern) && ex.methodPattern.equals(fx169.methodPattern)
                                && ex.descPattern.equals(fx169.descPattern)) {
                            dup169 = true;
                            break;
                        }
                    }
                    if (!dup169) {
                        cfg.callFixes.add(fx169);
                        added169++;
                    }
                }
                if (added169 > 0) {
                    AgentLog.info("[远程装载] 已追加调用点规则：URLClassLoader newInstance/addURL → 拦（" + added169 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修170】类定义封锁：第三方 defineClass 全形态 → 改指 HookBridge 包装（一律拦）
        if (cfg.defineGuard) {
            try {
                int added170 = 0;
                for (String r : AgentConfig.DEFAULT_DEFINE_BLOCKS) {
                    CallFix fx170 = CallFix.parse(r);
                    if (fx170 == null || !fx170.usable()) {
                        continue;
                    }
                    boolean dup170 = false;
                    for (int i170 = 0; i170 < cfg.callFixes.size(); i170++) {
                        CallFix ex = cfg.callFixes.get(i170);
                        if (ex.ownerPattern.equals(fx170.ownerPattern) && ex.methodPattern.equals(fx170.methodPattern)
                                && ex.descPattern.equals(fx170.descPattern)) {
                            dup170 = true;
                            break;
                        }
                    }
                    if (!dup170) {
                        cfg.callFixes.add(fx170);
                        added170++;
                    }
                }
                if (added170 > 0) {
                    AgentLog.info("[类定义封锁] 已追加调用点规则：defineClass → 拦（" + added170 + " 条）");
                }
            } catch (Throwable ignored) {
            }
        }
        // 【第32轮修168】线程冻结面（解析后兜底）
        if (cfg.threadBlock) {
            try {
                for (String r : AgentConfig.DEFAULT_THREAD_FREEZE_BLOCKS) {
                    CallFix tf = CallFix.parse(r);
                    if (tf != null && tf.usable() && !cfg.callFixes.contains(tf)) {
                        cfg.callFixes.add(tf);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
                String dc = AgentConfig.trim(p.getProperty("dumpClasses", ""));
                if (dc.length() > 0) {
                    for (String s : dc.split(",")) {
                        if (s.trim().length() > 0) {
                            cfg.dumpClasses.add(s.trim());
                        }
                    }
                }
                String dd = AgentConfig.trim(p.getProperty("dumpDir", ""));
                if (dd.length() > 0) {
                    cfg.dumpDir = dd;
                }
            } else {
                AgentConfigTemplate.writeDefault(f);
            }
        } catch (Throwable t) {
            AgentLog.warn("配置读取失败（用默认值）: " + t);
        }
                AgentConfigTemplate.writeKeyManifest(path);   // 【修626-BJ · 5】写出配置键清单（供 mod 侧校验写入的键名）
        // 【修626-CS43】interfereRules=false ⇒ **第二套「拦/哑火」规则块一并跳过**（补上历史缺口）
        if (!cfg.interfereRules && interfereTailStart >= 0 && cfg.callFixes.size() > interfereTailStart) {
            int dropped43 = cfg.callFixes.size() - interfereTailStart;
            cfg.callFixes.subList(interfereTailStart, cfg.callFixes.size()).clear();
            AgentLog.warn("【车45BY 修562】interfereRules=false ⇒ 第二套「拦/哑火」规则块一并跳过（丢弃 "
                    + dropped43 + " 条）");
        }
        // 【修626-CS36】A/B 总开关：装配完成后统一清空（含内置 AgentConfig.DEFAULT_CALL_FIXES）⇒ 真·零调用点修复
        if (cfg.callFixOff) {
            int n36 = cfg.callFixes.size();
            cfg.callFixes.clear();
            AgentLog.warn("[A/B] callFixOff=true ⇒ 调用点修复整层关闭（丢弃 " + n36 + " 条规则，含内置默认）");
        }
        // 【审查 P1-1】告诉 AntiPurge "这是 agent 自己读的"：否则它会把用户刚保存的配置
        //   当成外部篡改、写回旧副本（10-04 事故原样复现）。
        try {
            AntiPurge.noteSelfWrite();
        } catch (Throwable ignored) {
            AgentLog.count("silent:AgentConfig");
        }
        // 【修650 · 2026-10-29】★在**载入期**给 sealClasses 拍一张"用户意图"快照★
        //   事故（10-29 15:42 局）：cfg.sealClasses 是**混的** —— 配置文件 1 条 +
        //   自动判据运行时加的 192 条。实体护栏问"是不是用户点名"读的就是它，
        //   于是自动判据加了什么，下次护栏就当"用户意图"放行 ⇒
        //   143 条 `isEntity=true namedByUser=true ⇒ 放行`，`拒绝整类封印` 0 条 ⇒ 生物继续看不见。
        //   必须**在这里**拍：再晚（等自动判据跑起来）就分不清谁是谁了。
        try {
            SealProvenance.snapshotConfigured(cfg.sealClasses);
            Proposals.configured(cfg); // 【修652】批准差集只撤增量，保留配置独立来源。
            AgentLog.info("[修650 封印来源] " + SealProvenance.summary()
                    + "（只有配置文件写死的条目算「用户点名」；自动加的不算）");
        } catch (Throwable ignored) {
            AgentLog.count("silent:AgentConfig");
        }
        // 【修1050】配置完整性：读取/规范化完成后重签名。
        //   此后任何对安全键的改动都会在下次启动被 ConfigSig 检出并回滚（除 guardToken 授权通道外）。
        try {
            ConfigSig.sign(path);
            AntiPurge.noteSelfWrite();
        } catch (Throwable ignored) {
            AgentLog.count("silent:configSig");
        }
        // 不在载入期追加任何第三方类/方法目标。隐式点名会把配置以外的实现变成攻击对象，
        // 与通用规则冲突；精确目标只能由用户配置并经过正常的来源、descriptor 和回退校验。
return cfg;
    }

    

    

    private static boolean readBool(Properties p, String key, boolean def) {
        try {
            String v = p.getProperty(key);
            if (v == null) {
                return def;
            }
            // 【车45BM ·修556】严格解析：只认 true/false。
            //  原来用 Boolean.parseBoolean ⇒ 任何垃圾值（1 / yes / on / 空）都被当 **false** ＝静默降级
            //（配合 manualEditTrust=true 就等于“写错一个字母就把守卫关了”）。现在：非法值保留默认并留证。
            // 【车45BW ·修561】★先剥行尾内联注释★：`.properties` 规范里**行中 `#` 不是注释**（只有行首才是），
            //  所以 `renderSilence=false  # 【车45BR…】` 会被修556 判为非法 ⇒ 回退**默认 true**
            //  ⇒ 45BE/45BH/45BR 三轮“关掉”的开关在实机里全部失效（实机铁证：台账写着
            //  `tableSilence=true renderSilence=true patcherSilence=true`，而文件里写的是 false）。
            String t = stripComment(v);
            if ("true".equalsIgnoreCase(t)) {
                return true;
            }
            if ("false".equalsIgnoreCase(t)) {
                return false;
            }
            if (!t.isEmpty()) {
                AgentLog.warn("[配置审计] 键 " + key + " 的值不是 true/false（=\"" + t
                        + "\"）⇒ 已忽略，沿用默认 " + def + "（防止错值被当成降级）");
            }
            return def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static int readInt(Properties p, String key, int def) {
        try {
            String v = p.getProperty(key);
            return v == null ? def : Integer.parseInt(stripComment(v));
        } catch (Throwable t) {
            return def;
        }
    }

    private static long readLong(Properties p, String key, long def) {
        try {
            String v = p.getProperty(key);
            return v == null ? def : Long.parseLong(stripComment(v));
        } catch (Throwable t) {
            return def;
        }
    }

    private static String stripComment(String v) {
        if (v == null) {
            return "";
        }
        int h = v.indexOf('#');
        if (h >= 0) {
            v = v.substring(0, h);
        }
        return v.trim();
    }

        static void sanitizeConfigFile(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.isFile()) {
                return;
            }
            java.util.List<String> out = new java.util.ArrayList<String>();
            boolean changed = false;
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String orig = line;
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String k = line.substring(0, eq).trim();
                    String rest = line.substring(eq + 1);
                    // 【2026-10-21 · 评审 P1-3】只把“空白后的 #”当行内注释：
                    //   Java Properties 不认行内注释（整段都会进 value），列表键（heldNsExtra 等）
                    //   因此把中文注释粘成了最后一个 token。这里对**所有键**剥离，不再只限 scalar。
                    int h = -1;
                    for (int ci = 0; ci < rest.length(); ci++) {
                        if (rest.charAt(ci) == '#' && (ci == 0 || Character.isWhitespace(rest.charAt(ci - 1)))) {
                            h = ci;
                            break;
                        }
                    }
                    if (h >= 0 && k.matches("[A-Za-z][A-Za-z0-9_.-]*")) {
                        String val = rest.substring(0, h).trim();
                        String cm = rest.substring(h + 1).trim();
                        boolean scalar = val.isEmpty() || val.matches("(?i)true|false")
                                || val.matches("-?[0-9]+(\\.[0-9]+)?");
                        if (!scalar && !val.isEmpty()) {
                            // 列表/字符串值：把注释移到下一行，值本身原样保留（不拆粘连的 k=v）。
                            out.add(k + "=" + val);
                            if (cm.length() > 0) {
                                out.add("# " + cm);
                            }
                            changed = true;
                            continue;
                        }
                        if (scalar) {
                            // 粘连修复：注释里若又冒出 `另一个键=…`，切出来继续当值行
                            java.util.regex.Matcher m = java.util.regex.Pattern
                                    .compile("^(.*?)([A-Za-z][A-Za-z0-9_]{2,})=(.*)$").matcher(cm);
                            String head = "";
                            String k2 = null;
                            String tail = "";
                            if (m.matches()) {
                                head = m.group(1).trim();
                                k2 = m.group(2);
                                tail = m.group(3);
                            }
                            if (head.length() > 0) {
                                out.add("# " + head);
                            }
                            if (cm.length() > 0 && head.length() == 0) {
                                out.add("# " + cm);
                            }
                            out.add(k + "=" + val);
                            // 【审查 P2-14】只有"注释前面没有正文、且尾部没有第二个注释"才当作粘连修复；
                            //   否则 `enabled=true # 说明里提到 manualEditTrust=true` 会被提升成真键。
                            if (k2 != null && head.length() == 0) {
                                int h2 = tail.indexOf('#');
                                String v2 = h2 >= 0 ? tail.substring(0, h2).trim() : tail.trim();
                                String c2 = h2 >= 0 ? tail.substring(h2 + 1).trim() : "";
                                if (c2.length() > 0) {
                                    out.add("# " + c2);
                                }
                                out.add(k2 + "=" + v2);
                            }
                            changed = true;
                            continue;
                        }
                    }
                }
                out.add(orig);
            }
            r.close();
            if (changed) {
                java.io.File tmp = new java.io.File(path + ".tmp");
                java.io.PrintWriter w = new java.io.PrintWriter(
                        new java.io.OutputStreamWriter(new java.io.FileOutputStream(tmp), "UTF-8"));
                for (String s : out) {
                    w.println(s);
                }
                w.flush();
                w.close();
                java.nio.file.Files.move(tmp.toPath(), f.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                AgentLog.warn("[配置自救·修561] 已把「值后跟注释」的行规范成独立注释行（" + out.size()
                        + " 行）⇒ 之前被严格解析误判为非法、被回退成默认 true 的开关，现已按文件真值生效");
            }
        } catch (Throwable t) {
            AgentLog.warn("[配置自救·修561] 跳过（" + t + "）");
        }
    }

    

    
}
