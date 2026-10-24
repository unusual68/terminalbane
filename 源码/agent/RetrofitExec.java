package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;

/**
 * 【CR87e · 2026-10-24】**补课执行器**（从 TBAgent 拆出的第四块）。
 *
 * <p>搬走的是三件互相关联、但与 transformer/线程启动无关的事：
 * <ol>
 *   <li>{@link #pick}：按"名字前缀 + 资源字节里出现注入源"挑出要补课的类（纯函数，可单测）；</li>
 *   <li>{@link #batch}：retransform 一批（先整批、失败再逐个），入口统一过
 *       {@link RetrofitQueue#retransformable}（CR87c 的 AppClassLoader 过滤）；</li>
 *   <li>{@link #injectTraces}：上面两件的组合，给 OverwriteSeal / RenderChainSeal 调。</li>
 * </ol>
 *
 * <p><b>为什么拆</b>：TBAgent 3056 行，复杂度棘轮只许降不许升。这块是"补课"子系统的执行面，
 * 与启动链、看门狗、诊断面都不耦合；搬走后 TBAgent 只剩转发方法，外部调用点零改动。
 *
 * <p><b>纪律</b>：不触发首次类加载（只用 {@code getAllLoadedClasses} 与资源流）；
 * 隔离副本不参与补课；retransform 前统一过 AppClassLoader 过滤。
 */
final class RetrofitExec {

    private RetrofitExec() {
    }

    /** 补课失败只报一次（原来在 TBAgent 里，搬过来保持语义）。 */
    private static volatile boolean failLogged = false;

    /** 组合入口：挑类 + retransform 一批。 */
    static int injectTraces(String root, int budget) {
        try {
            Instrumentation inst = TBAgent.instRef();
            if (inst == null || root == null || root.isEmpty() || budget <= 0) {
                return 0;
            }
            // ISOLATION-COPY-OK: 副本过滤在 pick() 内部（见该方法的 IsolationCopies.isCopy 分支），
            //   这里只负责把"已加载类数组"递进去。
            List<Class<?>> hits = pick(inst.getAllLoadedClasses(), root, budget, TBAgent.FRAMEWORK_PREFIXES);
            if (hits.isEmpty()) {
                return 0;
            }
            return batch(inst, hits);
        } catch (Throwable t) {
            if (!failLogged) {
                failLogged = true;
                AgentLog.info("[@Overwrite封堵·主动补课] 失败（已折叠，只报一次）："
                        + t.getClass().getName() + "：" + t.getMessage());
            }
            return 0;
        }
    }

    /**
     * 【第32轮修221b】**挑出需要补课的类**（纯函数，便于单测）：
     * 名字命中任一 prefix **且** 它的资源字节里出现了该注入源（斜杠或点号形式）⇒ 选中。
     */
    static List<Class<?>> pick(Class<?>[] all, String root, int budget, String[] prefixes) {
        List<Class<?>> hits = new ArrayList<Class<?>>();
        try {
            if (all == null || root == null || root.isEmpty() || budget <= 0) {
                return hits;
            }
            byte[] rootSlash = root.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] rootDot = root.replace('/', '.').getBytes(java.nio.charset.StandardCharsets.UTF_8);
            for (int i = 0; i < all.length && hits.size() < budget; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本不参与补课（retransform 副本无意义）
                    continue;
                }
                String n = c.getName();
                if (n == null) {
                    continue;
                }
                boolean prefixOk = false;
                if (prefixes != null) {
                    for (int k = 0; k < prefixes.length; k++) {
                        if (prefixes[k] != null && n.startsWith(prefixes[k])) {
                            prefixOk = true;
                            break;
                        }
                    }
                }
                if (!prefixOk) {
                    continue;
                }
                if (!classReferencesAny(c, rootSlash, rootDot)) {
                    continue;
                }
                hits.add(c);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RetrofitExec");
        }
        return hits;
    }

    /** 该类的**资源字节**里是否出现任一子串（=它引用了这个注入源）。 */
    private static boolean classReferencesAny(Class<?> c, byte[] a, byte[] b) {
        java.io.InputStream in = null;
        try {
            String res = c.getName().replace('.', '/') + ".class";
            ClassLoader cl = c.getClassLoader();
            in = cl == null ? ClassLoader.getSystemResourceAsStream(res) : cl.getResourceAsStream(res);
            if (in == null) {
                return false;
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] tmp = new byte[8192];
            int r;
            int total = 0;
            while ((r = in.read(tmp)) > 0) {
                bos.write(tmp, 0, r);
                total += r;
                if (total > 4 * 1024 * 1024) {
                    break;
                }
            }
            byte[] buf = bos.toByteArray();
            return containsAscii217(buf, a) || containsAscii217(buf, b);
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:RetrofitExec");
            }
        }
    }

    /** 朴素字节包含。 */
    private static boolean containsAscii217(byte[] hay, byte[] needle) {
        if (hay == null || needle == null || needle.length == 0 || hay.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /** 一批 retransform：先整批试；失败就逐个试（某类不容许重定义时别拖累其它类）。 */
    static int batch(Instrumentation inst, List<Class<?>> batch) {
        batch = RetrofitQueue.retransformable(batch); // 【CR87c】AppClassLoader 下第三方 mod 类不 retransform
        if (batch.isEmpty()) {
            return 0;
        }
        try {
            BaneTransformer.enterSelfTransform(); // 【第32轮修110】标记：自己发起的 retransform 跳过“还原基线”
            try {
                inst.retransformClasses(batch.toArray(new Class<?>[0]));
                return batch.size();
            } finally {
                BaneTransformer.exitSelfTransform();
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RetrofitExec");
        }
        int ok = 0;
        for (Class<?> c : batch) {
            try {
                BaneTransformer.enterSelfTransform();
                try {
                    inst.retransformClasses(c);
                } finally {
                    BaneTransformer.exitSelfTransform();
                }
                ok++;
            } catch (Throwable ignored2) {
                AgentLog.count("silent:RetrofitExec");
            }
        }
        return ok;
    }
}
