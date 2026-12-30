package com.terminalbane.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 【兼容补丁 · P1-9】外部模组同步数据 accessor 的**契约兼容层**（不点名对方类、不硬编码对方字段/方法名）。
 *
 * <p><b>机制</b>：这类模组会把一个 {@code EntityDataAccessor<Float>} 存在自己的持有类静态字段里，
 * 并提供 {@code static (LivingEntity, float) void} 形式的写入方法；accessor 由注入到
 * {@code LivingEntity} 的 {@code $...define...Sync...Data...} helper 分配。若初始化没跑到，字段为 null，
 * 登录/构造实体时就会崩溃。本类只在开关 {@code syncedDataCompat} 打开时做实验性补触发：
 * <ol>
 *   <li>扫描 mods 目录 jar 的类字节，按结构找“持有静态 EntityDataAccessor 字段 + 有 static (LivingEntity,float)V 方法”的持有类；</li>
 *   <li>先强制初始化 LivingEntity，看字段是否已被写；</li>
 *   <li>仍为空则按行为命名（$ + define/sync/data）在 LivingEntity 中找 helper 并触发；</li>
 *   <li>不自行分配 accessor（避免 id 空间冲突），失败只记账。</li>
 * </ol>
 *
 * <p>默认关闭；开关、台账（ActionLedger）、逃生（关开关=完全不动手）。
 */
public final class SyncedDataCompat {

    private static volatile boolean done;

    private SyncedDataCompat() {
    }

    /** 幂等；未装目标模组 / 开关关闭 / 字段已非 null 时什么都不做。 */
    public static void ensureAccessor() {
        if (done || !BaneConfig.syncedDataCompat) {
            return;
        }
        done = true;
        try {
            Field f = findAccessorField();
            if (f == null) {
                return;   // 没装具备该契约的模组
            }
            if (f.get(null) != null) {
                return;   // 对方的初始化已跑到 ⇒ 不插手
            }
            try {
                Class.forName("net.minecraft.world.entity.LivingEntity", true,
                        net.minecraft.world.entity.LivingEntity.class.getClassLoader());
            } catch (Throwable ignored) {
                /* 允许：初始化失败就走下面的手动 helper */
                SilentWatch.count("SyncedDataCompat.init", ignored);
            }
            if (f.get(null) != null) {
                ActionLedger.record("syncedDataCompat", "已通过强制 <clinit> 触发 外部模组同步数据初始化");
                return;
            }
            if (invokeHelper()) {
                if (f.get(null) != null) {
                    ActionLedger.record("syncedDataCompat",
                            "已手动触发 外部模组同步数据初始化 helper（补建 accessor 成功）");
                    GuardEvents.reportThrottled("syncedDataCompat",
                            "【兼容】已补触发 外部模组 的同步数据初始化（防登录崩）");
                    return;
                }
            }
            ActionLedger.record("syncedDataCompatFailed",
                    "外部模组同步数据初始化 helper 未找到或未生效（不自行分配 accessor，防 id 冲突）");
            SilentWatch.count("SyncedDataCompat.helper");
        } catch (Throwable t) {
            SilentWatch.note("SyncedDataCompat", t);
        }
    }

    /** 结构契约：持有类须有 static EntityDataAccessor 字段 + static (LivingEntity,float)V 方法。 */
    private static Field findAccessorField() {
        try {
            ClassLoader game = net.minecraft.world.entity.LivingEntity.class.getClassLoader();
            Set<String> names = new LinkedHashSet<String>();
            try {
                File mods = net.minecraftforge.fml.loading.FMLPaths.MODSDIR.get().toFile();
                collectCandidateClassNames(mods, names);
            } catch (Throwable ignored) {
                /* 允许：mods 目录不可用则退回到已加载类路径 */
                SilentWatch.count("SyncedDataCompat.modsDir", ignored);
            }
            ClassLoader[] cands = new ClassLoader[]{game,
                    Thread.currentThread().getContextClassLoader(),
                    SyncedDataCompat.class.getClassLoader()};
            for (String n : names) {
                Class<?> c = null;
                for (int i = 0; i < cands.length && c == null; i++) {
                    if (cands[i] == null) {
                        continue;
                    }
                    try {
                        c = Class.forName(n, false, cands[i]);
                    } catch (Throwable ignored) {
                        /* 允许：换下一个 loader */
                    }
                }
                if (c != null) {
                    Field f = holderFieldOf(c);
                    if (f != null) {
                        return f;
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SyncedDataCompat.find", t);
        }
        return null;
    }

    /** 扫描 mods 目录 jar 条目（字节预筛 EntityDataAccessor）收集候选类名。 */
    private static void collectCandidateClassNames(File modsDir, Set<String> out) {
        if (modsDir == null || !modsDir.isDirectory()) {
            return;
        }
        File[] jars = modsDir.listFiles();
        if (jars == null) {
            return;
        }
        for (int i = 0; i < jars.length; i++) {
            File f = jars[i];
            if (f == null || !f.isFile() || !f.getName().endsWith(".jar")) {
                continue;
            }
            ZipFile zf = null;
            try {
                zf = new ZipFile(f);
                Enumeration<? extends ZipEntry> es = zf.entries();
                while (es.hasMoreElements()) {
                    ZipEntry e = es.nextElement();
                    if (e == null || e.isDirectory()) {
                        continue;
                    }
                    String en = e.getName();
                    if (!en.endsWith(".class")) {
                        continue;
                    }
                    if (en.startsWith("com/terminalbane/") || en.startsWith("java/")
                            || en.startsWith("javax/") || en.startsWith("net/minecraft/")
                            || en.startsWith("net/minecraftforge/") || en.startsWith("cpw/")
                            || en.startsWith("org/objectweb/") || en.startsWith("com/google/")) {
                        continue;
                    }
                    byte[] b = readEntry(zf, e);
                    if (b == null || !containsAscii(b, "EntityDataAccessor")) {
                        continue;
                    }
                    out.add(en.substring(0, en.length() - 6).replace('/', '.'));
                }
            } catch (Throwable ignored) {
                /* 允许：单个 jar 读失败不影响其它 jar */
                SilentWatch.count("SyncedDataCompat.jar", ignored);
            } finally {
                if (zf != null) {
                    try {
                        zf.close();
                    } catch (Throwable ignored) {
                        /* 允许：关闭失败忽略 */
                    }
                }
            }
        }
    }

    private static byte[] readEntry(ZipFile zf, ZipEntry e) {
        InputStream in = null;
        try {
            in = zf.getInputStream(e);
            ByteArrayOutputStream bo = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[4096];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 4L * 1024 * 1024) {
                    return null;
                }
                bo.write(buf, 0, n);
            }
            return bo.toByteArray();
        } catch (Throwable ignored) {
            /* 允许：单个条目读失败按非候选处理 */
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
        }
    }

    private static boolean containsAscii(byte[] data, String s) {
        int n = s.length();
        if (n == 0 || data == null || data.length < n) {
            return false;
        }
        byte[] p = new byte[n];
        for (int i = 0; i < n; i++) {
            p[i] = (byte) s.charAt(i);
        }
        int limit = data.length - n;
        outer:
        for (int i = 0; i <= limit; i++) {
            if (data[i] != p[0]) {
                continue;
            }
            for (int j = 1; j < n; j++) {
                if (data[i + j] != p[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /** 契约判定：静态 accessor 字段 + static (LivingEntity,float)void 写入方法；返回候选字段。 */
    private static Field holderFieldOf(Class<?> c) {
        try {
            boolean methodOk = false;
            Method[] ms = c.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (m == null || !Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (m.getReturnType() != void.class || m.getParameterCount() != 2) {
                    continue;
                }
                Class<?> p0 = m.getParameterTypes()[0];
                Class<?> p1 = m.getParameterTypes()[1];
                if (p0 != null && p0.isAssignableFrom(net.minecraft.world.entity.LivingEntity.class)
                        && (p1 == float.class || p1 == Float.class)) {
                    methodOk = true;
                    break;
                }
            }
            if (!methodOk) {
                return null;
            }
            Field[] fs = c.getDeclaredFields();
            Field first = null;
            Field health = null;
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                if (f == null || !Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (f.getType() != net.minecraft.network.syncher.EntityDataAccessor.class) {
                    continue;
                }
                if (first == null) {
                    first = f;
                }
                if (f.getName().toUpperCase(java.util.Locale.ROOT).contains("HEALTH")) {
                    health = f;
                }
            }
            Field pick = health != null ? health : first;
            if (pick != null) {
                pick.setAccessible(true);
            }
            return pick;
        } catch (Throwable t) {
            SilentWatch.note("SyncedDataCompat.contract", t);
            return null;
        }
    }

    /**
     * 按行为命名在 LivingEntity 中找注入的初始化 helper：
     * 静态、单参数、名字含 {@code $}，且含 define 与 (data 或 synced)。
     */
    private static boolean invokeHelper() {
        try {
            Method[] ms = net.minecraft.world.entity.LivingEntity.class.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (m == null || !Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                String n = m.getName();
                if (n == null || n.indexOf('$') < 0 || n.startsWith("<")) {
                    continue;
                }
                if (m.getParameterCount() != 1) {
                    continue;
                }
                String low = n.toLowerCase(java.util.Locale.ROOT);
                boolean defineLike = low.contains("define")
                        && (low.contains("data") || low.contains("synced"));
                if (!defineLike) {
                    continue;
                }
                m.setAccessible(true);
                m.invoke(null, new Object[]{null});
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("SyncedDataCompat.invoke", t);
        }
        return false;
    }
}
