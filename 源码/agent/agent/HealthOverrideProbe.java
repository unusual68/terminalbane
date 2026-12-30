package com.terminalbane.agent;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 【修854】**覆写探测**：找出"自己声明了血量/判死方法"的 LivingEntity 子类。
 *
 * <p>为什么需要：我方改血有一半手段挂在 {@code LivingEntity} 的基类方法上
 * （{@code getHealth} / {@code isDeadOrDying} / {@code getMaxHealth}）。
 * 如果某个模组的实体**自己覆写**了这些方法且不调 super，基类插桩对它**完全不执行**——
 * 这是目前唯一能部分绕过我方改血的实现级手法（另一部分是"血放在 JVM 外"）。
 *
 * <p>本类**只探测、只上报**，不改字节码（在第三方方法上插桩要重算栈帧，
 * 修841 已经踩过一次 VerifyError 的坑，不值当）。探测到之后，改走
 * "字段扫描 + 属性层 + 同步层 + 受伤即归零"这些不依赖基类插桩的路径。
 *
 * <p>落点：日志 + {@code terminalbane-health-override.txt} 台账。
 */
public final class HealthOverrideProbe {

    private static final AtomicBoolean DONE = new AtomicBoolean();
    /** 【修1024 A5/P2-3】台账移私有状态目录（StateDir；外部 App 写不到，也不在公共存储留类名清单）。 */
    private static final String OUT_NAME = "terminalbane-health-override.txt";
    /** 【修1024 A5】单类字节上限：超大类不读（避免一次扫 3 万类时被个别巨类拖住）。 */
    private static final int CLASS_CAP = 4 * 1024 * 1024;

    private HealthOverrideProbe() {
    }

    public static void scanOnce() {
        if (!DONE.compareAndSet(false, true)) {
            return;
        }
        try {
            java.lang.instrument.Instrumentation inst = AgentPerf.inst();
            if (inst == null) {
                return;
            }
            Class<?>[] all = inst.getAllLoadedClasses();
            Class<?> living = null;
            for (Class<?> c : all) {
                if ("net.minecraft.world.entity.LivingEntity".equals(c.getName())) {
                    living = c;
                    break;
                }
            }
            if (living == null) {
                AgentLog.info("[修854 覆写探测] 还没加载 LivingEntity，本轮跳过");
                return;
            }
            // 【修1024 A5】★不再对所有已加载类做 getDeclaredMethod★（审查 P1-6）：
            //   getDeclaredMethod 会解析**方法签名里的所有类型** ⇒ 把 FakePlayer$FakePlayerNetHandler 之类
            //   拉进类加载，Forge EventSubclassTransformer 用 AppClassLoader 找不到父类 ⇒ 每局
            //   "Could not find parent … / An error occurred building event handler"。
            //   现在改为：只对 LivingEntity 子类（assignable 检查不解析签名）读**类资源字节**、用 ASM 查方法名，
            //   全程零反射/零类加载副作用；并跳过 forge 包。
            List<String> hits = new ArrayList<String>();
            long t0 = TrustedClock.monoMillis();
            int candidates = 0;
            int readFail = 0;
            for (Class<?> c : all) {
                if (c == null || c == living || !living.isAssignableFrom(c)) {
                    continue;
                }
                // 【修1024 A5】隔离校验副本（PreSealVerify defineClass 的同名副本）不是真类：
                //   读它的资源/记它的名字会污染台账并误导归因（tools/isolation-copy-audit 判据）。
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                String cn947 = c.getName();
                if (cn947.contains("FakePlayer") || cn947.contains("FakePlayerNetHandler")) {
                    continue;
                }
                if (cn947.startsWith("net.minecraftforge.") || cn947.startsWith("cpw.mods.")) {
                    continue;   // 框架自身不在候选（且事件类一碰就触发 Forge 重建 handler）
                }
                candidates++;
                try {
                    byte[] bytes = classBytes(c);
                    if (bytes == null) {
                        readFail++;
                        continue;
                    }
                    List<String> which = new ArrayList<String>();
                    if (declaresInBytes(bytes, "m_21223_")) {
                        which.add("getHealth");
                    }
                    if (declaresInBytes(bytes, "m_21224_")) {
                        which.add("isDeadOrDying");
                    }
                    if (declaresInBytes(bytes, "m_21233_")) {
                        which.add("getMaxHealth");
                    }
                    if (!which.isEmpty()) {
                        String line = c.getName() + " ⇒ " + which;
                        hits.add(line);
                        AgentLog.warn("[修854 覆写探测] " + line
                                + "（自己声明 ⇒ 我方基类插桩对它无效，改走字段/属性/同步/受伤归零）");
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:healthProbe");
                }
            }
            long ms = TrustedClock.monoMillis() - t0;
            AgentLog.info("[修854 覆写探测] 扫 " + all.length + " 个已加载类（候选子类 " + candidates
                    + "／字节读取失败 " + readFail + "）｜覆写血量/判死的 LivingEntity 子类 = "
                    + hits.size() + " 个｜耗时 " + ms + "ms（ASM 字节判据，零反射解析）");
            writeLedger(hits);
        } catch (Throwable t) {
            AgentLog.warn("[修854 覆写探测] 失败：" + t);
        }
    }

    /**
     * 【修1024 A5】按**类文件字节**判断"这个类自己声明了某方法名"（ASM 扫方法表，SKIP_CODE）。
     * 与 {@code Class.getDeclaredMethod} 的关键差别：不解析签名类型、不触发类加载/Forge 事件重建。
     */
    private static boolean declaresInBytes(byte[] bytes, final String method) {
        try {
            final boolean[] hit = new boolean[]{false};
            new org.objectweb.asm.ClassReader(bytes).accept(
                    new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        @Override
                        public org.objectweb.asm.MethodVisitor visitMethod(int access, String name,
                                                                          String desc, String sig, String[] ex) {
                            if (method.equals(name)) {
                                hit[0] = true;
                            }
                            return null;
                        }
                    }, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG
                            | org.objectweb.asm.ClassReader.SKIP_FRAMES);
            return hit[0];
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读类的资源字节（不初始化类、不解析签名；读不到返回 null）。 */
    private static byte[] classBytes(Class<?> c) {
        java.io.InputStream in = null;
        try {
            String res = c.getName().replace('.', '/') + ".class";
            ClassLoader cl = c.getClassLoader();
            in = (cl == null) ? ClassLoader.getSystemResourceAsStream(res) : cl.getResourceAsStream(res);
            if (in == null) {
                return null;
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > CLASS_CAP) {
                    return null;
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable t) {
                AgentLog.count("silent:healthProbe");
            }
        }
    }

    private static void writeLedger(List<String> hits) {
        try {
            // 【修1024 A5/P2-3】私有状态目录（StateDir），公共目录不再落类名清单
            java.io.File f = StateDir.file(OUT_NAME);
            java.io.File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            StringBuilder sb = new StringBuilder();
            sb.append("# 【修854】覆写血量/判死方法的 LivingEntity 子类（" )
                    .append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT)
                            .format(new java.util.Date()))
                    .append("）\n");
            sb.append("# 这些类上的 getHealth/isDeadOrDying/getMaxHealth 我方基类插桩不生效\n");
            if (hits.isEmpty()) {
                sb.append("（无）\n");
            } else {
                for (String h : hits) {
                    sb.append(h).append('\n');
                }
            }
            java.nio.file.Files.write(f.toPath(), sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable t) {
            AgentLog.count("silent:HealthOverrideProbe.ledger");
        }
    }
}
