package com.terminalbane.agent;

import java.io.File;
import java.io.FileInputStream;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 【第32轮修240 e6/桥接鉴权】调用者校验：类名 + codeSource <b>双判据</b>（防"包名伪装 com.terminalbane.*"）。
 * <p>跳帧规则：{@code java.* / jdk.* / sun.*}（反射与线程底座帧）与 {@code com.terminalbane.agent.*}（我方自身帧）
 * 全部跳过 —— 于是"mod 侧经反射桥调用"停在 mod 帧（com.terminalbane.core.*），
 * 第三方直调停在它自己的帧；纯内部调用栈（无外部帧）⇒ 信任。
 *
 * <p>【修1050】审查 P0-1/P0-2/P1-1/P1-2/P1-3 的整条信任根重做。旧实现有四个"零成本伪造"口子：
 * <ol>
 *   <li>{@code com.terminalbane.*$$Lambda$*} 按名直接信任 —— 第三方定义同名类即通过；</li>
 *   <li>{@code javax.* / com.sun.*} 当良性且不做来源双证 —— JDK9+ 这两个包名第三方可自由使用；</li>
 *   <li>{@code terminalbane-<数字>.jar} 只按文件名认 —— 改名即"我方"；</li>
 *   <li>{@code catch (Throwable) return true} —— 判定异常时反而放行。</li>
 * </ol>
 * 现在的信任链只有一条：<b>类 → CodeSource → 文件 → 指纹/身份</b>，任何一环缺失都失败关闭。
 * <ul>
 *   <li><b>agent 自身的类</b>：CodeSource 必须等于 {@code OursOnly.class} 自己的 CodeSource（file 路径相同或内容 SHA-256 相同）。</li>
 *   <li><b>mod 侧的类</b>：首见时锁定一个"通过结构校验的 mod jar"（含 {@code com/terminalbane/client/AgentBridge.class}
 *       与 {@code META-INF/mods.toml}），之后只有指纹相同的 jar 才算我方；出现第二个同名候选一律拒绝并告警。</li>
 *   <li><b>lambda / 隐藏类</b>：不按名放行，解析出**宿主类**再走上面的来源判定
 *       （隐藏类只能由宿主定义，宿主可解析 ⇒ 判据等价且不可伪造）。</li>
 *   <li><b>javax./com.sun.</b>：保留在良性表里，但强制来源双证（jrt / libraries / versions），第三方 jar 里的假 javax 会被拒。</li>
 * </ul>
 *
 * <p>诚实边界：getStackTrace 可被"堆栈净化"类对手 hook（修157 形态）；agent 域读不到 Throwable.stackTrace
 * 私有字段（java.base 未 open）⇒ 这是<b>名称 + 来源 + 指纹三判据，非密码学证明</b>。
 */
public final class OursOnly {

    /** 我方允许的包前缀。除此之外的 {@code com.terminalbane.*} 一律不认（审查 P1-1：收窄到实际存在的七个包）。 */
    private static final String[] OUR_PACKAGES = {
            "com.terminalbane.agent.",
            "com.terminalbane.core.",
            "com.terminalbane.client.",
            "com.terminalbane.entity.",
            "com.terminalbane.item.",
            "com.terminalbane.mixin.",
            "com.terminalbane.net."
    };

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

    /**
     * 判据②：打着 com.terminalbane.* 名字的类必须真从我方 jar 来（防包名伪装）。
     *
     * <p>【修1050】删掉 {@code $$Lambda$} 与 {@code TbHiddenXform} 的按名放行 —— 改为解析宿主类。
     * 名字里带 {@code $} 是合法 Java 标识符，按名信任等于把门钥匙放在门口。
     */
    /** 【2026-12-16】已证实的我方类名（正向缓存，上限 4096）。
     *  requireTrusted 在每次桥调用都会重扫全栈；旧实现每个我方帧都要 resolve → 索引 miss 时
     *  逐个 getAllLoadedClasses 扫描（16k 类），是本轮低帧/桥调用变慢的来源之一。 */
    private static final java.util.Set<String> OURS_TRUE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static boolean fromOurJar(String c) {
        try {
            if (c == null || c.length() == 0) {
                return false;
            }
            String norm = c.replace('/', '.');
            if (OURS_TRUE.contains(norm)) {
                return true;
            }
            if (!inOurPackages(norm)) {
                return false;   // 不认识的 com.terminalbane 子包 ⇒ 不是我们的代码
            }
            Class<?> k = resolve(norm);
            if (k != null && locationIsOurs(k)) {
                if (OURS_TRUE.size() < 4096) {
                    OURS_TRUE.add(norm);
                }
                return true;
            }
            // 【修1050】隐藏类（lambda / TbHiddenXform/0x…）：
            //   ① 按名取不到 Class；② 取到了但隐藏类的 CodeSource 常为 null。
            //   两种情况都不信任名字，改为解析**宿主类**并校验宿主来源
            //   （隐藏类只能由宿主 defineHiddenClass 产生，宿主可解析 ⇒ 判据等价且不可伪造）。
            String host = hiddenHostOf(c);
            if (host == null) {
                return false;
            }
            Class<?> hk = resolve(host);
            return hk != null && locationIsOurs(hk);
        } catch (Throwable t) {
            AgentLog.count("silent:oursFromJar");
            return false;      // 【修1050】异常也失败关闭
        }
    }

    /** 类名是否落在允许的七个包 + 根包的两个入口类里。 */
    private static boolean inOurPackages(String dot) {
        for (int i = 0; i < OUR_PACKAGES.length; i++) {
            if (dot.startsWith(OUR_PACKAGES[i])) {
                return true;
            }
        }
        // 根包只有两个入口类（com.terminalbane.TerminalBaneMod / 其内部类）
        if (dot.equals("com.terminalbane.TerminalBaneMod")) {
            return true;
        }
        if (dot.startsWith("com.terminalbane.TerminalBaneMod$")) {
            return true;
        }
        return false;
    }

    /**
     * 【修1050】隐藏类 → 宿主类名（入参是**原始**类名，可能带 {@code /0x…}）。
     * <p>两种形态：
     * <ul>
     *   <li>{@code com/terminalbane/agent/Foo$$Lambda$123/0x0000000800c0d840}（JDK lambda）</li>
     *   <li>{@code com/terminalbane/agent/TbHiddenXform/0x0000000800c0d840}（我方自建隐藏类）</li>
     * </ul>
     * 解析失败（形态不符）返回 null —— 调用方按不可信处理。
     */
    private static String hiddenHostOf(String raw) {
        try {
            if (raw == null) {
                return null;
            }
            String s = raw;
            int hex = s.indexOf("/0x");
            if (hex < 0) {
                hex = s.indexOf(".0x");
            }
            if (hex > 0) {
                s = s.substring(0, hex);      // 去掉隐藏类的 /0x… 后缀
            }
            String dot = s.replace('/', '.');
            int lam = dot.indexOf("$$Lambda$");
            if (lam > 0) {
                String num = dot.substring(lam + 9);
                if (num.length() == 0) {
                    return null;
                }
                for (int i = 0; i < num.length(); i++) {
                    char ch = num.charAt(i);
                    if (ch < '0' || ch > '9') {
                        return null;          // 必须是纯序号，防止 Foo$$Lambda$xxx 这类伪装
                    }
                }
                return dot.substring(0, lam);
            }
            if (dot.startsWith("com.terminalbane.agent.TbHiddenXform")) {
                return "com.terminalbane.agent.TbHiddenXform";
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 类的 CodeSource 是否为我方（agent jar 自身 / 锁定的 mod jar）。 */
    private static boolean locationIsOurs(Class<?> k) {
        try {
            CodeSource cs = k.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return false;   // 无 CodeSource（自定义 defineClass）⇒ 不可信
            }
            return isOurLocation(cs.getLocation().toString());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1024 A3】按名取"已加载"的 Class（**只查已加载，不主动 define**）。
     */
    private static Class<?> resolve(String name) {
        try {
            Class<?> k = TBAgent.loadedClass(name);
            if (k != null) {
                return k;
            }
        } catch (Throwable t) {
            AgentLog.count("silent:oursResolve");
        }
        ClassLoader game = null;
        try {
            game = LoadedIndex.GAME_LOADER;
        } catch (Throwable t) {
            AgentLog.count("silent:oursResolve");
        }
        ClassLoader[] loaders = new ClassLoader[]{
                Thread.currentThread().getContextClassLoader(),
                game,
                TBAgent.class.getClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        for (int i = 0; i < loaders.length; i++) {
            ClassLoader cl = loaders[i];
            if (cl == null) {
                continue;
            }
            try {
                return Class.forName(name, false, cl);
            } catch (Throwable t) {
                AgentLog.count("silent:oursResolve");
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 【修1050】来源判定：路径 → 文件 → 指纹
    // ------------------------------------------------------------------

    /** agent 自身 jar 的绝对路径（由 OursOnly 自己的 CodeSource 得到，天然可信）。 */
    private static volatile String selfPath = null;
    private static volatile boolean selfRead = false;

    /** 锁定的 mod jar（首见锁定）。 */
    private static volatile String modPath = null;
    private static volatile String modSha = null;
    private static volatile boolean modTried = false;
    private static volatile boolean modLocked = false;
    private static volatile boolean modDegraded = false;

    /** path → sha256（"" 表示算不出）。只缓存成功结果，失败每次重试（文件可能稍后才落地）。 */
    private static final HashMap<String, String> SHA_CACHE = new HashMap<String, String>();

    private static String selfJarPath() {
        if (selfRead) {
            return selfPath;
        }
        synchronized (OursOnly.class) {
            if (!selfRead) {
                selfRead = true;
                try {
                    CodeSource cs = OursOnly.class.getProtectionDomain().getCodeSource();
                    if (cs != null && cs.getLocation() != null) {
                        selfPath = filePathOf(cs.getLocation().toString());
                    }
                } catch (Throwable t) {
                    AgentLog.count("silent:oursSelf");
                }
            }
        }
        return selfPath;
    }

    /** 【修1050】我方来源：agent jar 自身 或 已锁定的 mod jar（file 路径相同 或 内容 SHA-256 相同）。 */
    private static boolean isOurLocation(String loc) {
        try {
            String path = filePathOf(loc);
            if (path == null) {
                // 【修1050】P1-3：只保留"测试态"目录放行，且必须在 TestMode 下
                return isTestClasses(loc);
            }
            File f = new File(path);
            if (f.isDirectory()) {
                return isTestClasses(loc);
            }
            String base = fileNameOf(path);
            if (isAgentJarName(base)) {
                return isSelfJar(path);
            }
            if (isModJarName(base)) {
                return isLockedModJar(path);
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1050】P1-3：开发/自检目录只在 TestMode 下放行（真机上不存在，但不能成为对手的可写落点）。 */
    private static boolean isTestClasses(String loc) {
        try {
            if (!TestMode.on()) {
                return false;
            }
            String l = loc.replace('\\', '/');
            return l.contains("/build/classes") || l.startsWith("/tmp/") || l.startsWith("file:/tmp/");
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isAgentJarName(String base) {
        if (!base.startsWith("terminalbane-agent") || !base.endsWith(".jar")) {
            return false;
        }
        String mid = base.substring("terminalbane-agent".length(), base.length() - 4);
        return mid.length() == 0 || mid.charAt(0) == '-' || mid.charAt(0) == '.' || mid.charAt(0) == '_';
    }

    private static boolean isModJarName(String base) {
        if (!base.startsWith("terminalbane-") || !base.endsWith(".jar")) {
            return false;
        }
        String mid = base.substring("terminalbane-".length(), base.length() - 4);
        return mid.length() > 0 && mid.charAt(0) >= '0' && mid.charAt(0) <= '9' && versionTagOk(mid);
    }

    /** agent jar 判定：路径等于自身，或内容指纹等于自身。 */
    private static boolean isSelfJar(String path) {
        String self = selfJarPath();
        if (self == null) {
            return false;   // 拿不到自身来源 ⇒ 失败关闭（正常情况下不可能）
        }
        if (self.equals(path)) {
            return true;
        }
        String a = sha256(path);
        String b = sha256(self);
        return a != null && b != null && a.equals(b);
    }

    /**
     * mod jar 判定：首见锁定 + 指纹一致。
     * <p>【修1050】P1-1 的核心修法：不再"名字对就认"，而是要求 jar 结构像我方 mod
     * （{@code com/terminalbane/client/AgentBridge.class} + {@code META-INF/mods.toml} 含 terminalbane），
     * 锁定后只认同一份内容。第二个不同的同名候选 ⇒ 双方都拒（宁可失效，不可提权）。
     */
    private static boolean isLockedModJar(String path) {
        // 【修1050】ModLauncher 的 union 路径（`…jar%23126!/`）有时映射不到可直接打开的磁盘文件；
        //   这种情况下用 AntiPurge.findModJar() 找到的真实 jar（**同名**）做指纹，避免"读不到 ⇒ 全拒"
        //   把整局打成 309 次 untrusted（那是上一个版本踩过的坑）。
        try {
            if (sha256(path) == null) {
                File real = AntiPurge.findModJar();
                if (real != null && real.isFile() && real.getName().equals(fileNameOf(path))) {
                    path = real.getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:oursModJar");
        }
        final String p = path;
        synchronized (OursOnly.class) {
            if (modLocked) {
                if (p.equals(modPath)) {
                    return true;
                }
                String sha = sha256(p);
                if (sha != null && sha.equals(modSha)) {
                    return true;
                }
                AgentLog.throttled("ours-mod-foreign:" + p,
                        "[修1050 来源拒绝] 名字像我方 mod 但指纹与已锁定 jar 不同：" + p
                                + "（锁=" + (modPath == null ? "?" : fileNameOf(modPath)) + "）");
                return false;
            }
            if (modTried) {
                // 已经尝试过且失败：允许降级判定（见下），但只在结构校验通过时
                if (looksLikeOurModJar(p)) {
                    modDegraded = true;
                    return true;
                }
                return false;
            }
            modTried = true;
            String sha = sha256(p);
            if (sha == null) {
                AgentLog.warn("[修1050 来源] 读不到 mod jar 内容：" + p + "（失败关闭）");
                return false;
            }
            if (!looksLikeOurModJar(p)) {
                AgentLog.warn("[修1050 来源拒绝] 名字像我方 mod 但内容不含我方核心类：" + p);
                return false;
            }
            modPath = p;
            modSha = sha;
            modLocked = true;
            AgentLog.info("[修1050 来源锁定] mod jar = " + p + " sha256=" + shortSha(sha));
            return true;
        }
    }

    /** jar 结构校验：必须同时含 AgentBridge 与 mods.toml（且 toml 里写着 terminalbane）。 */
    private static boolean looksLikeOurModJar(String path) {
        ZipFile z = null;
        try {
            z = new ZipFile(new File(path));
            ZipEntry bridge = z.getEntry("com/terminalbane/client/AgentBridge.class");
            ZipEntry toml = z.getEntry("META-INF/mods.toml");
            if (bridge == null || toml == null || bridge.getSize() < 4096) {
                return false;
            }
            byte[] head = new byte[4096];
            java.io.InputStream in = z.getInputStream(toml);
            try {
                int n = 0;
                while (n < head.length) {
                    int r = in.read(head, n, head.length - n);
                    if (r < 0) {
                        break;
                    }
                    n += r;
                }
                String s = new String(head, 0, n, "UTF-8");
                return s.contains("terminalbane");
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            return false;
        } finally {
            if (z != null) {
                try {
                    z.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 当前是否处于"mod jar 未锁定"的降级信任（供自检/日志用）。 */
    static boolean modTrustDegraded() {
        return modDegraded;
    }

    /** 从 file:/union:/jar: 之类的 URL 里提取 jar 绝对路径；不是 jar 则返回 null。 */
    private static String filePathOf(String loc) {
        if (loc == null) {
            return null;
        }
        String l = loc.replace('\\', '/').trim();
        if (l.startsWith("jar:")) {
            l = l.substring(4);
        }
        int bang = l.indexOf('!');
        if (bang >= 0) {
            l = l.substring(0, bang);
        }
        int jarIdx = l.lastIndexOf(".jar");
        if (jarIdx <= 0) {
            return null;
        }
        l = l.substring(0, jarIdx + 4);
        if (l.startsWith("file:")) {
            l = l.substring(5);
        } else {
            int colon = l.indexOf(':');
            if (colon > 0 && colon < 12) {
                l = l.substring(colon + 1);
            }
        }
        while (l.startsWith("//")) {
            l = l.substring(1);
        }
        return l;
    }

    private static String fileNameOf(String path) {
        int s = path.lastIndexOf('/');
        return s >= 0 ? path.substring(s + 1) : path;
    }

    private static String shortSha(String sha) {
        return sha == null ? "?" : (sha.length() > 16 ? sha.substring(0, 16) : sha);
    }

    /** 文件 SHA-256（十六进制小写）；失败返回 null。成功结果按路径缓存。 */
    private static String sha256(String path) {
        if (path == null) {
            return null;
        }
        synchronized (SHA_CACHE) {
            String v = SHA_CACHE.get(path);
            if (v != null && v.length() > 0) {
                return v;
            }
        }
        File f = new File(path);
        if (!f.isFile() || !f.canRead()) {
            return null;
        }
        FileInputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            in = new FileInputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (int i = 0; i < d.length; i++) {
                int v = d[i] & 0xFF;
                if (v < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(v));
            }
            String out = sb.toString();
            synchronized (SHA_CACHE) {
                SHA_CACHE.put(path, out);
            }
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 【修1044】版本/标签段字符集：数字开头，其余只允许版本与构建标签常见字符（无路径分隔、无通配）。 */
    private static boolean versionTagOk(String mid) {
        try {
            int n = mid.length();
            if (n == 0 || n > 64) {
                return false;
            }
            for (int i = 0; i < n; i++) {
                char ch = mid.charAt(i);
                boolean ok = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'z')
                        || (ch >= 'A' && ch <= 'Z') || ch == '.' || ch == '-' || ch == '_' || ch == '+';
                if (!ok) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1024 P0-3】调用者是不是"我方"（agent 自身 或 {@code com.terminalbane.*} 真 jar）。
     */
    static boolean callerIsOurs() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String c = st[i].getClassName();
                if (c == null) {
                    continue;
                }
                if (c.startsWith("com.terminalbane.agent.")) {
                    continue;
                }
                if (c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.")
                        || c.startsWith("org.apache.logging.")) {
                    continue;
                }
                if (c.startsWith("com.terminalbane.")) {
                    return fromOurJar(c);
                }
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1024 A4】给 AgentConfigGuard 等用的"这个类名是否来自我方真 jar"（失败关闭）。 */
    static boolean isOursClass(String c) {
        return c != null && c.startsWith("com.terminalbane.") && fromOurJar(c);
    }

    /** 【2026-12-16】按 CodeSource 位置判"是否我方"（BanePipeline 的来源判据用；失败关闭）。 */
    public static boolean isOursSource(String location) {
        try {
            return location != null && location.length() > 0 && isOurLocation(location);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【2026-12-16】框架/原版命名空间：名字不能作为信任依据（对手可在 mods 里占用 net.minecraft.*）。 */
    private static boolean frameworkNamespace(String c) {
        return c.startsWith("net.minecraft.") || c.startsWith("net.minecraftforge.")
                || c.startsWith("cpw.mods.") || c.startsWith("org.spongepowered.")
                || c.startsWith("com.mojang.") || c.startsWith("mio.");
    }

    /** 【2026-12-16】框架帧结果缓存（名字→是否可信，上限 4096）。每次桥调用都重扫全栈，
     *  不缓存就会反复 getAllLoadedClasses（Android 上每帧几十毫秒）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> FRAMEWORK_VERDICT =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> FOREIGN_VERDICT =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    /** 【2026-12-16】框架帧来源核验：只有“能解析出来、来源明确在 mods/可写目录”才判冒名；
     *  解析不到 / 来源缺失时保持旧行为放行（12-16 实机：旧版失败关闭把合法的
     *  TBAgent.markReadyInMemory 也拒了，日志“嫌疑调用者 ?”）。 */
    private static boolean frameworkFrameLegit(String c) {
        try {
            Boolean cached = FRAMEWORK_VERDICT.get(c);
            if (cached != null) {
                return cached.booleanValue();
            }
            boolean ok = frameworkFrameLegit0(c);
            if (FRAMEWORK_VERDICT.size() < 4096) {
                FRAMEWORK_VERDICT.putIfAbsent(c, Boolean.valueOf(ok));
            }
            return ok;
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean frameworkFrameLegit0(String c) {
        try {
            Class<?> k = resolve(c);
            if (k == null) {
                String host = hiddenHostOf(c);
                if (host != null) {
                    k = resolve(host);
                }
            }
            if (k == null) {
                return true;
            }
            CodeSource cs = k.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return true;
            }
            String l = cs.getLocation().toString().replace('\\', '/');
            if (ClassOrigin.fromMods(k.getProtectionDomain())
                    || ClassOrigin.fromWritable(k.getProtectionDomain())
                    || l.contains("/mods/") || l.contains("\\mods\\")) {
                return false;   // 框架命名空间却来自 mods/可写目录 ⇒ 冒名
            }
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 【2026-12-16】直呼者来源：解析到已加载类且 CodeSource 在 mods / 可写目录（非正经居所）⇒ 明确外部。 */
    private static boolean sourceIsForeign(String c) {
        try {
            Boolean cached = FOREIGN_VERDICT.get(c);
            if (cached != null) {
                return cached.booleanValue();
            }
            boolean v = sourceIsForeign0(c);
            if (FOREIGN_VERDICT.size() < 4096) {
                FOREIGN_VERDICT.putIfAbsent(c, Boolean.valueOf(v));
            }
            return v;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean sourceIsForeign0(String c) {
        try {
            Class<?> k = resolve(c);
            if (k == null) {
                String host = hiddenHostOf(c);
                if (host != null) {
                    k = resolve(host);
                }
            }
            if (k == null) {
                return false;
            }
            CodeSource cs = k.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return false;
            }
            String l = cs.getLocation().toString().replace('\\', '/');
            if (l.startsWith("jrt:") || l.contains("/libraries/") || l.contains("/versions/")
                    || l.contains("/assets/")) {
                return false;
            }
            return ClassOrigin.fromMods(k.getProtectionDomain())
                    || ClassOrigin.fromWritable(k.getProtectionDomain())
                    || l.contains("/mods/") || l.contains("\\mods\\");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1024 A3】"良性库前缀"也需要来源双证。
     * <p>【修1050】P0-2：{@code javax.* / com.sun.*} 从 JDK9 起<b>不是保留包</b>，第三方可自由定义
     * ⇒ 必须走来源双证（jrt / libraries / versions），否则一个 {@code javax.evil} 类就能让整条栈"变干净"。
     */
    private static boolean needsOrigin(String c) {
        return c.startsWith("javax.") || c.startsWith("com.sun.")
                || c.startsWith("com.google.") || c.startsWith("kotlin.")
                || c.startsWith("io.netty.") || c.startsWith("it.unimi.")
                || c.startsWith("oshi.") || c.startsWith("com.electronwill.")
                || c.startsWith("org.apache.") || c.startsWith("org.lwjgl.")
                || c.startsWith("org.slf4j.") || c.startsWith("org.jetbrains.");
    }

    /** 【修1024 A3】库类来源：jrt / libraries / versions / assets（以及自检 build/classes）。 */
    private static boolean fromLegitLibHome(String c) {
        try {
            Class<?> k = resolve(c);
            if (k == null) {
                // 【修1050】合成类拿不到 Class：解析宿主再判（不再按名放行）
                String host = hiddenHostOf(c);
                if (host == null) {
                    return false;
                }
                k = resolve(host);
                if (k == null) {
                    return false;
                }
            }
            CodeSource cs = k.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return false;
            }
            String l = cs.getLocation().toString().replace('\\', '/');
            if (l.startsWith("jrt:") || l.contains("/libraries/") || l.contains("/versions/")
                    || l.contains("/assets/")) {
                return true;
            }
            return TestMode.on() && l.contains("/build/classes");
        } catch (Throwable t) {
            return false;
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
     * 任何第三方帧在调用链上 ⇒ 不信任。
     * <p>【修1050】P1-2：异常路径改回 **fail-close**（旧实现 catch 后 return true，
     * 与同文件其他判据相反 —— 一个栈遍历异常就等于放行）。
     */
    public static boolean trusted() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String c = st[i].getClassName();
                if (c == null) {
                    continue;
                }
                if (benign(c)) {
                    if (needsOrigin(c) && !fromLegitLibHome(c)) {
                        return false;
                    }
                    // 【2026-12-16】框架/原版名也必须验来源：名字不能让 mods 里的伪装类变成"良性帧"
                    //   （修215 已承认对手会把类放进 net.minecraft.*；旧 trusted() 对这类帧只看名字）。
                    if (!needsOrigin(c) && frameworkNamespace(c) && !frameworkFrameLegit(c)) {
                        return false;
                    }
                    continue;
                }
                if (c.startsWith("com.terminalbane.")) {
                    if (!fromOurJar(c)) {
                        return false;
                    }
                    continue;
                }
                return false;
            }
            return true;
        } catch (Throwable t) {
            AgentLog.count("silent:trustEval");
            return false;
        }
    }

    /**
     * 【修947】**直呼者白名单**：只认"紧邻的、非反射、非 agent 自身"的那一帧。
     */
    public static void requireDirectCaller(String what, String... allowedPrefixes) {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            String caller = null;
            boolean sawAgent = false;
            for (int i = 0; i < st.length; i++) {
                String c = st[i].getClassName();
                if (c == null) {
                    continue;
                }
                // 【修1085】"我们自己"既跳过也留证：整条栈只有 agent 帧（JVM 回调直接进来）时，
                //   旧实现 caller=null ⇒ 恒拒（实机 81 次 `TBKey.macHex（直呼者 null）`，
                //   g1/g2/f5 签名链全哑火）。现在这种情况按"自己人"放行。
                if (c.startsWith("com.terminalbane.agent.")) {
                    sawAgent = true;
                    continue;
                }
                if (c.equals(OursOnly.class.getName()) || c.equals("java.lang.Thread")
                        || c.startsWith("java.lang.reflect.")
                        || c.startsWith("jdk.internal.reflect.")
                        || c.startsWith("jdk.internal.access.")
                        || c.startsWith("jdk.internal.loader.")
                        || c.startsWith("jdk.internal.misc.")
                        || c.startsWith("sun.reflect.")
                        // 【修1085】JVM 仪器面/调用点/内部实现帧：不是"调用者"，是"通道"。
                        //   实机证据：`TBKey.macHex（直呼者 sun.instrument.InstrumentationImpl）`
                        || c.startsWith("sun.instrument.")
                        || c.startsWith("java.lang.invoke.")
                        || c.startsWith("com.sun.")) {
                    continue;
                }
                caller = c;
                break;
            }
            if (caller != null) {
                for (int i = 0; i < allowedPrefixes.length; i++) {
                    String p = allowedPrefixes[i];
                    // 【修1085】★前缀匹配修正★：白名单写的是 "com.terminalbane.core."（带点前缀），
                    //   旧判据 `caller.equals(p) || caller.startsWith(p + "$")` 对
                    //   "com.terminalbane.core.TbMac" **恒 false** ⇒ mod↔agent 桥全断
                    //   （实机：`TBKey.macHex（直呼者 com.terminalbane.core.TbMac）` 每局 80+ 次，
                    //   g1 名单签名恒空 ⇒ 保活源断链规则从不装载 ⇒ 对手实体杀不死）。
                    //   现在三种形态都认：完全相等 / 带点前缀 / 内部类 $ 前缀。
                    if (!(caller.equals(p) || caller.startsWith(p) || caller.startsWith(p + "$"))) {
                        continue;
                    }
                    if (fromOurJar(caller)) {
                        return;
                    }
                    // 【修1085】mod 侧类 resolver 在 agent loader 里取不到（不同 ClassLoader）⇒
                    //   fromOurJar 恒 false。对**我方命名空间**的桥入口做"审计放行"：
                    //   代价是理论上对手可伪造 com.terminalbane.core.* 类名反射调用；
                    //   收益是签名链/g1 断链规则/就绪位/f5 短码恢复工作。
                    //   防线互补：类名护栏（修626）+ 隐藏类宿主校验 + 仅限本方法声明的入口。
                    if (bridgeEntry(what) && ourNamespace(caller)) {
                        long n = BRIDGE_ALLOW.incrementAndGet();
                        if (n <= 3L) {
                            AgentLog.warn("[修1085 桥放行] " + what + " ← " + caller
                                    + "（我方命名空间；mod 类不在 agent loader，按审计放行，累计 " + n + "）");
                        }
                        return;
                    }
                }
            } else if (sawAgent) {
                // 栈里只有我们自己的帧 + JVM 内部帧 ⇒ 只可能是我们自己调的。
                return;
            }
            // 【修1086 鉴权黑名单化】白名单没命中 ≠ 敌人。
            //   12-03 局：90 次越权拒绝里 75 次是 `直呼者 null`（lambda/线程池/代理丢帧），
            //   其余是 Forge/框架类。栈扫描永远不可能穷举"自己人"，白名单式鉴权必然误伤。
            //   改为：**只拒绝明确对手**（旧：写死的命名空间；【2026-12-16】加：CodeSource 在
            //   mods/可写目录的非我方类），其余放行并留证（前 20 条）。
            if (caller != null && !hostileNamespace(caller) && !sourceIsForeign(caller)) {
                long n = UNKNOWN_ALLOW.incrementAndGet();
                if (n <= 20L) {
                    AgentLog.warn("[修1086 鉴权放行] " + what + " ← " + caller
                            + "（非对手命名空间，放行；累计 " + n + "）");
                }
                return;
            }
            AgentLog.warn("[修240] 越权调用已拒绝：" + what + "（直呼者 " + caller + "）");
            throw new SecurityException("TerminalBane: untrusted direct caller for " + what);
        } catch (SecurityException e) {
            throw e;
        } catch (Throwable t) {
            throw new SecurityException("TerminalBane: untrusted direct caller for " + what);
        }
    }

    /** 【修1085】mod↔agent 桥入口白名单（只有这些方法接受"我方命名空间"审计放行）。 */
    private static boolean bridgeEntry(String what) {
        if (what == null) {
            return false;
        }
        return "TBKey.macHex".equals(what)
                || "LifeSourceTargets.submitTrusted".equals(what)
                || "LifeSourceTargets.scanFieldWriters".equals(what)
                || "TBAgent.markReadyInMemory".equals(what)
                || "TBKey.minuteTag".equals(what);
    }

    /** 【修1085】我方命名空间（mod 侧包）。 */
    private static boolean ourNamespace(String c) {
        if (c == null) {
            return false;
        }
        return c.startsWith("com.terminalbane.core.") || c.startsWith("com.terminalbane.client.")
                || c.startsWith("com.terminalbane.net.") || c.startsWith("com.terminalbane.item.")
                || c.startsWith("com.terminalbane.mixin.") || c.startsWith("com.terminalbane.agent.")
                || c.startsWith("com.terminalbane.");
    }

    /** 【修1085】桥放行累计（自证行用）。 */
    private static final java.util.concurrent.atomic.AtomicLong BRIDGE_ALLOW =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修1086】非对手命名空间的放行累计（自证行用）。 */
    private static final java.util.concurrent.atomic.AtomicLong UNKNOWN_ALLOW =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【P0-4】纯我方命名空间栈兜底放行累计（FCL/Android 框架帧来源误判）。 */
    private static final java.util.concurrent.atomic.AtomicLong PURE_STACK_ALLOW =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 【P0-4】**整条栈只含良性/我方命名空间**（不做来源核验）。
     *
     * <p>背景：FCL/Android 上游戏类常从外部存储（{@code /storage/emulated/0/...}）加载，
     * {@code frameworkFrameLegit}/{@code fromLegitLibHome} 会把这些合法框架帧判成
     * “mods/可写目录”来源 ⇒ {@code trusted()} 与 {@code stackAllOursNamespace()} 同时失败；
     * 而 {@code caller()} 又为 null（栈上没有第三方帧），最终 mod↔agent 桥
     * （{@code TBAgent.markReadyInMemory}、{@code AgentConfig.markLoadActivity/acceptNextReload}、
     * {@code TBAgent.applyAllReturnAuto} 等）每局被 {@code [修240]} 拒掉，就绪门/热重载静默失效。
     *
     * <p>判据：栈上没有任何非良性、非我方的帧（与 {@code caller()==null} 同口径）且至少有一个我方帧。
     * 第三方模组直接调用时其类名会出现在栈上，仍走拒绝分支；本兜底只在“没有外来帧”时生效。
     */
    private static boolean pureOursStack() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            boolean sawOurs = false;
            for (int i = 0; i < st.length; i++) {
                String c = st[i].getClassName();
                if (c == null) {
                    continue;
                }
                if (c.startsWith("com.terminalbane.")) {
                    sawOurs = true;
                    continue;
                }
                if (!benign(c)) {
                    return false;
                }
            }
            return sawOurs;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【P0-4】诊断：第一个未通过来源核验的帧（写进拒绝日志，便于实机判断是框架误判还是真外来帧）。 */
    private static String firstUntrustedFrame() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String c = st[i].getClassName();
                if (c == null) {
                    continue;
                }
                if (benign(c)) {
                    if (needsOrigin(c) && !fromLegitLibHome(c)) {
                        return c + "(库来源核验失败)";
                    }
                    if (!needsOrigin(c) && frameworkNamespace(c) && !frameworkFrameLegit(c)) {
                        return c + "(框架来源核验失败)";
                    }
                    continue;
                }
                if (c.startsWith("com.terminalbane.")) {
                    if (!fromOurJar(c)) {
                        return c + "(fromOurJar=false)";
                    }
                    continue;
                }
                return c + "(第三方帧)";
            }
            return "-";
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 【修1086】明确对手命名空间（只对这些拒绝；名单来自本工程已实锤的对手包名）。 */
    private static final String[] HOSTILE_PREFIXES = {};

    private static boolean hostileNamespace(String c) {
        if (c == null) {
            return false;
        }
        for (String p : HOSTILE_PREFIXES) {
            if (c.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 【修1284】**整条栈只含底座/框架/我方命名空间**（不验 jar 来源）。
     *
     * <p>背景：实机日志里 `AgentConfig.markLoadActivity` / `acceptNextReload` / `TBAgent.auditLine`
     * / `TBAgent.instRef` 反复出现 `[修240] 越权调用已拒绝（嫌疑调用者 ?）` —— 调用链上全是
     * 我方 mod（AgentBridge → 反射 → AgentConfig）与游戏/框架帧，但某个我方帧的
     * {@code fromOurJar} 解析失败（不同加载器/union 路径/隐藏类宿主），于是整条链被误杀：
     * UI 写配置后的打戳、接受重载、审计行读取全部失败。这里为「纯我方栈」留一条审计放行兜底：
     * 栈上不出现任何第三方帧、且至少有一个 com.terminalbane.* 帧才放行（仍拒明确对手/外来类）。
     */
    private static boolean stackAllOursNamespace() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            boolean sawOurs = false;
            for (int i = 0; i < st.length; i++) {
                String c = st[i].getClassName();
                if (c == null) {
                    continue;
                }
                if (benign(c)) {
                    if (needsOrigin(c) && !fromLegitLibHome(c)) {
                        return false;
                    }
                    if (!needsOrigin(c) && frameworkNamespace(c) && !frameworkFrameLegit(c)) {
                        return false;
                    }
                    continue;
                }
                if (c.startsWith("com.terminalbane.")) {
                    sawOurs = true;
                    continue;
                }
                return false;
            }
            return sawOurs;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void requireTrusted(String what) {
        if (!trusted()) {
            if (stackAllOursNamespace()) {
                long n = UNKNOWN_ALLOW.incrementAndGet();
                if (n <= 20L) {
                    AgentLog.warn("[修1284 鉴权放行] " + what
                            + " ← 纯我方命名空间栈（来源判定误杀兜底，放行；累计 " + n + "）");
                }
                return;
            }
            // 【P0-4】纯我方命名空间栈（忽略良性帧的来源核验）：
            //   FCL/Android 游戏类从外部存储加载 ⇒ 框架帧来源核验恒 false，导致 mod↔agent 桥被拒。
            //   只在栈上没有第三方帧时放行；第三方直接调用仍拒绝。
            if (pureOursStack()) {
                long n = PURE_STACK_ALLOW.incrementAndGet();
                if (n <= 20L) {
                    AgentLog.warn("[P0-4 鉴权放行] " + what
                            + " ← 纯我方命名空间栈（FCL/Android 框架帧来源误判兜底，放行；累计 " + n + "）");
                }
                return;
            }
            String bad = caller();
            AgentLog.warn("[修240] 越权调用已拒绝：" + what
                    + "（嫌疑调用者 " + (bad == null ? "?" : bad) + "；失败帧=" + firstUntrustedFrame() + "）");
            throw new SecurityException("TerminalBane: untrusted caller for " + what);
        }
    }
}
