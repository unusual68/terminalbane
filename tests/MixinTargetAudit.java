package com.terminalbane.agent;

import org.objectweb.asm.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/**
 * 【修626-BX】离线审计：**逐个验证我方 55 个 mixin 的注入点是否真的存在**。
 *
 * <p>治的事故：`ClientDirectGateMixin` 的 `@Inject(method="m_141965_(...)V")` 里 SRG 名写错
 * ⇒ Mixin 在运行时只打一条 warn（`Mixin apply failed … could not find any targets`）⇒ **功能静默失效** ✗，
 * 靠人翻日志才发现。这个工具在**离线**就把它们全查一遍：
 * <ul>
 *   <li>@Mixin 目标类在 SRG jar 里时（原版类）⇒ 精确校验"名字+描述符"是否存在；</li>
 *   <li>目标是我方/对手 mod 的类（离线拿不到字节）⇒ 记为 SKIP，并交给运行时日志（冒烟 S9）兜。</li>
 * </ul>
 */
public class MixinTargetAudit {

    /**
     * 【CR85p · 2026-10-23】已知的 **Forge 新增方法**白名单。
     *
     * <p>历史事故（当日实机）：{@code ItemInHandProbeMixin} 把 SRG 名写成 {@code m_109367_}（真名
     * {@code m_109371_}）⇒ 本审计发现「原版 jar 里没有」，却**无条件**降级成「可能是 Forge 新增方法」
     * ⇒ selfcheck 全绿，实机 {@code Mixin apply failed … could not find any targets}，探针静默失效。
     *
     * <p>规则从此改严：**只有白名单里的（类#方法）才允许降级**；其余一律记失败（exit 2），
     * 逼作者去核对 SRG 名，而不是靠运行期日志兜。新增条目必须写明来源（Forge patch 出的方法）。
     */
    private static final java.util.Set<String> FORGE_ADDED = new java.util.HashSet<String>(
            java.util.Arrays.asList(
                    // Forge 1.20.1 patch：PersistentEntitySectionManager 新增的“不发事件加实体”入口
                    "net.minecraft.world.level.entity.PersistentEntitySectionManager#addNewEntityWithoutEvent"
            ));

    public static void main(String[] args) throws Exception {
        // 参数（全 ASCII 路径，避开 Java 中文路径 bug）：
        // 0=mixins.json 1=mixin 源目录 2=client 源目录 3=SRG jar
        String srgJar = args.length > 3 ? args[3] : null;
        String forgeJar = args.length > 4 ? args[4] : null;
        Path mixinsJson = Paths.get(args[0]);
        String[] srcDirs = new String[]{args.length > 1 ? args[1] : "", args.length > 2 ? args[2] : ""};
        String json = new String(Files.readAllBytes(mixinsJson), StandardCharsets.UTF_8);
        List<String> mixins = new ArrayList<String>();
        Matcher m = Pattern.compile("\"([A-Za-z0-9_]+Mixin[A-Za-z0-9_]*)\"").matcher(json);
        while (m.find()) {
            if (!mixins.contains(m.group(1))) {
                mixins.add(m.group(1));
            }
        }
        int checked = 0, bad = 0, skipped = 0, injected = 0, pending = 0;
        int fieldsChecked = 0, fieldsBad = 0, fieldsSkipped = 0;
        for (String mx : mixins) {
            Path src = null;
            for (String d : srcDirs) {
                if (d == null || d.length() == 0) continue;
                Path p = Paths.get(d, mx + ".java");
                if (Files.isRegularFile(p)) {
                    src = p;
                    break;
                }
            }
            if (src == null) {
                System.out.println("  ? " + mx + "：找不到源码（清单里有、源码没有 ✗）");
                bad++;
                continue;
            }
            String s = new String(Files.readAllBytes(src), StandardCharsets.UTF_8);
            String target = resolve(extractTarget(s), s);
            if (target == null) {
                System.out.println("  ? " + mx + "：没解析出 @Mixin 目标");
                skipped++;
                continue;
            }
            List<String> specs = new ArrayList<String>();
            Matcher im = Pattern.compile("@(?:Inject|Redirect|ModifyVariable|ModifyArg|ModifyArgs|Overwrite)\\s*\\(\\s*method\\s*=\\s*\"([^\"]+)\"")
                    .matcher(s);
            while (im.find()) {
                specs.add(im.group(1));
            }
            // 【2026-10-20】@Shadow 字段审计：字段名写错/目标类没有 ⇒ Mixin 运行期静默失败。
            //   只查原版目标；mod/对手目标离线拿不到字节 ⇒ 计入 fieldsSkipped，由运行期 S9 兜。
            List<String> shadowFields = shadowFields(s);
            if (!shadowFields.isEmpty()) {
                if (!target.startsWith("net.minecraft.") || srgJar == null) {
                    fieldsSkipped += shadowFields.size();
                } else {
                    Set<String> fields = loadFieldKeys(srgJar, target.replace('.', '/'));
                    if (fields == null && forgeJar != null) {
                        fields = loadFieldKeys(forgeJar, target.replace('.', '/'));
                    }
                    if (fields == null) {
                        fieldsSkipped += shadowFields.size();
                        System.out.println("  - " + mx + " → " + target + "：目标类没有字段表，@Shadow 跳过");
                    } else {
                        for (String fld : shadowFields) {
                            fieldsChecked++;
                            if (!fields.contains(fld)) {
                                fieldsBad++;
                                System.out.println("  ✗ " + mx + " → " + target + "：@Shadow 字段「" + fld
                                        + "」在目标类里不存在（运行期会 Mixin apply failed / 静默失效）");
                            }
                        }
                    }
                }
            }
            if (specs.isEmpty()) {
                continue;   // 纯 @Accessor 之类，跳过
            }
            if (!target.startsWith("net.minecraft.") || srgJar == null) {
                skipped++;
                continue;
            }
            Set<String> methods = loadMethodKeys(srgJar, target.replace('.', '/'));
            // 【修626-BX】原版 jar 没有 ⇒ 再查 **Forge userdev jar**（Forge 新增的方法在里面）
            if (methods == null || !allExist(methods, specs)) {
                String fj = forgeJar;
                if (fj != null) {
                    Set<String> fm = loadMethodKeys(fj, target.replace('.', '/'));
                    if (fm != null) {
                        if (methods == null) {
                            methods = fm;
                        } else {
                            methods.addAll(fm);
                        }
                    }
                }
            }
            if (methods == null) {
                System.out.println("  - " + mx + " → " + target + "（SRG jar 里没有这个类，SKIP）");
                skipped++;
                continue;
            }
            checked++;
            for (String spec : specs) {
                injected++;
                if (!exists(methods, spec)) {
                    // 【CR85p】原版 SRG jar 里没有 ⇒ 只有**白名单里的 Forge 新增方法**才能降级为待确认；
                    //   其余一律算失败（历史事故：m_109367_ 写错被降级 ⇒ 假绿灯，实机探针静默失效）。
                    String key = target + "#" + spec.replaceAll("\\(.*$", "");
                    if (FORGE_ADDED.contains(key)) {
                        System.out.println("  - " + mx + " → " + target + " ：「" + spec
                                + "」不在 SRG jar、在 Forge 新增白名单里（待运行时确认，S9 兜）");
                        pending++;
                    } else {
                        System.out.println("  ✗ " + mx + " → " + target + " ：原版 SRG/Forge 都没有「" + spec
                                + "」⇒ SRG 名写错（运行期 Mixin apply failed / 功能静默失效）");
                        bad++;
                    }
                }
            }
        }
        System.out.println();
        System.out.println("== mixin 注入点审计：查 " + checked + " 个 mixin / " + injected + " 个注入点 ⇒ 失败 "
                + bad + "，待运行时确认 " + pending + "（仅白名单内的 Forge 新增方法），跳过 " + skipped + " ==");
        System.out.println("== @Shadow 字段审计：查 " + fieldsChecked + " 个字段 ⇒ 失败 " + fieldsBad
                + "，跳过 " + fieldsSkipped + "（非原版目标/无字段表，运行期 S9 兜）==");
        if (bad > 0 || fieldsBad > 0) {
            System.exit(2);
        }
    }

    static String extractTarget(String s) {
        Matcher m = Pattern.compile("@Mixin\\((.*?)\\)", Pattern.DOTALL).matcher(s);
        if (!m.find()) {
            return null;
        }
        String inside = m.group(1);
        // 支持 value = X.class 与数组形式 value = {X.class, Y.class}（取第一个）
        Matcher v = Pattern.compile("value\\s*=\\s*\\{?\\s*([A-Za-z0-9_.$]+)\\.class").matcher(inside);
        if (v.find()) {
            return v.group(1);
        }
        Matcher t = Pattern.compile("targets\\s*=\\s*\"([^\"]+)\"").matcher(inside);
        if (t.find()) {
            return t.group(1).replace('/', '.');
        }
        // 简写形式：@Mixin(LivingEntity.class)
        Matcher sh = Pattern.compile("^\\s*([A-Za-z0-9_.$]+)\\.class").matcher(inside.trim());
        if (sh.find()) {
            return sh.group(1);
        }
        return null;
    }

    /** 把简名解析成 FQN（靠文件里的 import）。 */
    static String resolve(String name, String src) {
        if (name == null || name.contains(".")) {
            return name;
        }
        String base = name.contains("$") ? name.substring(0, name.indexOf('$')) : name;
        Matcher m = Pattern.compile("import\\s+([A-Za-z0-9_.]+\\." + Pattern.quote(base) + ")\\s*;").matcher(src);
        if (m.find()) {
            return m.group(1) + (name.contains("$") ? name.substring(name.indexOf('$')) : "");
        }
        return name;
    }

    /** 【2026-10-20】从 mixin 源码里抽 @Shadow 字段名（只看紧跟在 @Shadow/@Final 后的字段声明）。 */
    static List<String> shadowFields(String src) {
        List<String> out = new ArrayList<String>();
        String[] lines = src.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].contains("@Shadow")) {
                continue;
            }
            for (int j = i + 1; j < lines.length && j <= i + 6; j++) {
                String t = lines[j].trim();
                if (t.length() == 0 || t.startsWith("@") || t.startsWith("//") || t.startsWith("/*")) {
                    continue;
                }
                if (!t.endsWith(";")) {
                    break;
                }
                if (t.contains("(")) {
                    break; // 方法 shadow，不是字段
                }
                String decl = t.substring(0, t.length() - 1).trim();
                String[] toks = decl.split("\\s+");
                if (toks.length >= 2) {
                    String name = toks[toks.length - 1];
                    if (name.matches("[A-Za-z_$][A-Za-z0-9_$]*")) {
                        out.add(name);
                    }
                }
                break;
            }
        }
        return out;
    }

    /** 从 SRG/Forge jar 里读目标类的字段名集合（只名字）。 */
    static Set<String> loadFieldKeys(String jar, String slashName) {
        try {
            ZipFile zf = new ZipFile(jar);
            try {
                ZipEntry e = zf.getEntry(slashName + ".class");
                if (e == null) {
                    return null;
                }
                byte[] b = readAll(zf.getInputStream(e));
                final Set<String> out = new HashSet<String>();
                new ClassReader(b).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
                        out.add(name);
                        return null;
                    }
                }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                return out;
            } finally {
                zf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从 SRG jar 里读目标类的方法集合（name+desc，或仅 name）。 */
    static Set<String> loadMethodKeys(String jar, String slashName) {
        try {
            ZipFile zf = new ZipFile(jar);
            try {
                ZipEntry e = zf.getEntry(slashName + ".class");
                if (e == null) {
                    return null;
                }
                byte[] b = readAll(zf.getInputStream(e));
                final Set<String> out = new HashSet<String>();
                new ClassReader(b).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public MethodVisitor visitMethod(int acc, String name, String desc, String sig, String[] ex) {
                        out.add(name);
                        out.add(name + desc);
                        return null;
                    }
                }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                return out;
            } finally {
                zf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean allExist(Set<String> methods, java.util.List<String> specs) {
        for (String s : specs) {
            if (!exists(methods, s)) {
                return false;
            }
        }
        return true;
    }

    static boolean exists(Set<String> methods, String spec) {
        String s = spec.trim();
        if (s.contains("(")) {
            return methods.contains(s);
        }
        return methods.contains(s);
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }
}
