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
            List<Class<?>> hits = pick(inst.getAllLoadedClasses(), root, budget, TBAgent.frameworkPrefixes());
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
     * 【20261224】只对已知宿主类补课：只检查/retransform 这 1 个类，不再
     * {@code getAllLoadedClasses()} 全表 + 逐个读 net.minecraft 资源（实测 22:41 局
     * terminalbane-renderseal-retrofit 分配 190MB/s，把堆推到 84%）。
     */
    static int injectHost(Instrumentation inst, String hostDot, String root) {
        try {
            if (inst == null || hostDot == null || hostDot.isEmpty() || root == null || root.isEmpty()) {
                return 0;
            }
            Class<?> host = null;
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (c == null || c.isArray() || c.isPrimitive() || IsolationCopies.isCopy(c)) {
                    continue;
                }
                if (hostDot.equals(c.getName())) {
                    host = c;
                    break;
                }
            }
            if (host == null) {
                return 0;
            }
            byte[] rootSlash = root.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] rootDot = root.replace('/', '.').getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (!classReferencesAny(host, rootSlash, rootDot)) {
                return 0;
            }
            List<Class<?>> one = new ArrayList<Class<?>>(1);
            one.add(host);
            return batch(inst, one);
        } catch (Throwable t) {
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

    /** On-demand retransformation retains retry semantics (for config and explicit-rule changes). */
    static int batch(Instrumentation inst, List<Class<?>> batch) {
        return batchRaw(inst, RetrofitQueue.retransformable(batch));
    }

    /** Raw implementation after the common loader-eligibility filter. */
    private static int batchRaw(Instrumentation inst, List<Class<?>> batch) {
        if (batch == null || batch.isEmpty()) return 0;
        // 【20261225】冷却期内曾 VerifyError 的隐藏类直接剔除（不再触发 1.4–2.2s 整类重写与连带宿主重转）。
        try {
            java.util.List<Class<?>> filtered = null;
            for (int i = 0; i < batch.size(); i++) {
                if (TBAgent.hiddenRetransformBlocked(batch.get(i))) {
                    if (filtered == null) {
                        filtered = new java.util.ArrayList<Class<?>>(batch.size());
                        for (int j = 0; j < i; j++) {
                            filtered.add(batch.get(j));
                        }
                    }
                } else if (filtered != null) {
                    filtered.add(batch.get(i));
                }
            }
            if (filtered != null) {
                batch = filtered;
                if (batch.isEmpty()) {
                    return 0;
                }
            }
        } catch (Throwable ignored) {
        }
        // 【2026-12-16】大批次拆开跑：43 个原版类一次 retransformClasses = 一次超长 JVM 安全点停顿，
        //   12-16 局实机 21s / 15s “Can't keep up”与阶梯自愈 L2 的 43 类整批完全同刻。
        //   这里改为逐个调用 + 批间 100ms 让路（全部仍同步完成，返回成功数）。
        if (batch.size() > 3) {
            int okMany = 0;
            for (int i = 0; i < batch.size(); i++) {
                Class<?> c = batch.get(i);
                try {
                    BaneTransformer.enterSelfTransform();
                    try {
                        inst.retransformClasses(c);
                        okMany++;
                    } finally {
                        BaneTransformer.exitSelfTransform();
                    }
                } catch (Throwable one) {
                    noteFailure(c, one);
                }
                if (i + 1 < batch.size()) {
                    try {
                        Thread.sleep(100L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            return okMany;
        }
        try {
            BaneTransformer.enterSelfTransform();
            try {
                inst.retransformClasses(batch.toArray(new Class<?>[0]));
                return batch.size();
            } finally {
                BaneTransformer.exitSelfTransform();
            }
        } catch (Throwable first) {
            // 【修1120】不再静默吞掉：这条 catch 以前只 `count("silent:...")`，
            //   于是"整批失败"和"整批成功"在日志上完全一样，只剩调用方看到的一个 0。
            //   12-12 局查了两轮才发现根因是隐藏类（JVMTI 禁止 retransform）——
            //   只要这里打出异常类型，第一眼就能看出来。
            AgentLog.count("silent:RetrofitExec");
            AgentLog.throttled("retrofitBatchFail", "[修1120 批改写失败] 整批 "
                    + batch.size() + " 个类 retransform 抛 " + first.getClass().getName()
                    + ": " + String.valueOf(first.getMessage())
                    + "（转入逐个重试；隐藏类会逐个失败）");
        }
        int ok = 0;
        for (Class<?> c : batch) {
            try {
                BaneTransformer.enterSelfTransform();
                try { inst.retransformClasses(c); }
                finally { BaneTransformer.exitSelfTransform(); }
                ok++;
            } catch (Throwable ignored2) {
                noteFailure(c, ignored2);
            }
        }
        return ok;
    }

    /**
     * 【20261223】单类重转换失败的统一留痕（旧实现除隐藏类外一律只 count("silent:RetrofitExec") ⇒ 日志假绿）。
     * 主机实测：删方法的 retransform 抛 UnsupportedOperationException 时 transformer 回调已发生，
     * 所以"回调>0"不等于生效；这里把异常类型/消息与类名写出来（同类 10s 节流），调用方据此判失败。
     */
    static void noteFailure(Class<?> c, Throwable t) {
        try {
            AgentLog.count("silent:RetrofitExec");
            if (c == null) {
                return;
            }
            if (LoadedIndex.isHiddenClass(c) && HiddenAccess.isHiddenNow(c)) {
                AgentLog.throttled("retrofitHidden", "[修1120 隐藏类] " + c.getName()
                        + " 仍是隐藏类 ⇒ JVMTI 禁止 retransform（需先 native 解锁；不是 agent 故障，调用方不应据此判死）");
                return;
            }
            String msg = t == null ? "" : (t.getClass().getName() + ": " + String.valueOf(t.getMessage()));
            AgentLog.throttled("retroFitFail:" + c.getName(),
                    "[修1120 重转换失败] " + c.getName() + " 未被 JVM 接受 ⇒ " + msg
                            + "（回调可能已发生但字节未落库；本次不算生效）");
            // 【20261225】隐藏类失败冷却：JVM 拒绝过（VerifyError 等）的隐藏类 10 分钟内不再重试。
            try {
                TBAgent.noteHiddenRetransformFailure(c);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** Periodic retrofit only: cap work, dedupe successful Class identities, and retry failures later. */
    static int batchOnce(Instrumentation inst, List<Class<?>> batch) {
        List<Class<?>> eligible = RetrofitQueue.retransformable(batch);
        int limit = 1;
        int ok = 0;
        int attempted = 0;
        for (Class<?> c : eligible) {
            if (attempted >= limit) break;
            if (TBAgent.hiddenRetransformBlocked(c)) continue;
            if (!RetrofitTracker.begin(c)) continue;
            attempted++;
            boolean success = false;
            try {
                BaneTransformer.enterSelfTransform();
                try {
                    inst.retransformClasses(c);
                    success = true;
                    ok++;
                } finally {
                    BaneTransformer.exitSelfTransform();
                }
            } catch (Throwable ignored) {
                noteFailure(c, ignored);
            } finally {
                RetrofitTracker.finish(c, success);
            }
            if (attempted < limit) {
                try { Thread.sleep(250L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }
        return ok;
    }

    /** 【P1-6】按名字前缀重传已加载类（借鉴通用做法 的 retransformLoadedByPrefix）。 */
    static int retransformLoadedByPrefix(Instrumentation inst, String prefix) {
        if (inst == null || prefix == null || prefix.trim().isEmpty()) {
            return 0;
        }
        String p = prefix.trim().replace('.', '/');
        if (p.startsWith("java/") || p.startsWith("jdk/") || p.startsWith("sun/")
                || p.startsWith("com/sun/")) {
            return 0;
        }
        List<Class<?>> hits = new ArrayList<Class<?>>();
        try {
            for (Class<?> c : inst.getAllLoadedClasses()) {
                try {
                    if (c == null || c.isArray() || c.isPrimitive() || !inst.isModifiableClass(c)) {
                        continue;
                    }
                    if (IsolationCopies.isCopy(c)) {
                        continue;
                    }
                    if (c.getName().replace('.', '/').startsWith(p)) {
                        hits.add(c);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:RetrofitExec");
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RetrofitExec");
        }
        return runBatches(inst, hits, "前缀=" + prefix);
    }

    /** 【P1-6】按基类重传所有已加载子类（借鉴通用做法 的 retransformSubclassesOf，Boss 族一刀重传）。 */
    static int retransformSubclassesOf(Instrumentation inst, Class<?> base) {
        if (inst == null || base == null || base == Object.class) {
            return 0;
        }
        List<Class<?>> hits = new ArrayList<Class<?>>();
        try {
            for (Class<?> c : inst.getAllLoadedClasses()) {
                try {
                    if (c == null || c == base || c.isArray() || c.isPrimitive()
                            || !inst.isModifiableClass(c)) {
                        continue;
                    }
                    if (IsolationCopies.isCopy(c)) {
                        continue;
                    }
                    if (base.isAssignableFrom(c)) {
                        hits.add(c);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:RetrofitExec");
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RetrofitExec");
        }
        return runBatches(inst, hits, "基类=" + base.getName());
    }

    /** 【P1-6】分批重传：每批最多 12 个、批间 800ms（避免一次把主线程按住）。 */
    private static int runBatches(Instrumentation inst, List<Class<?>> hits, String what) {
        if (hits.isEmpty()) {
            AgentLog.info("[P1-6 批量重传] " + what + " ⇒ 无已加载命中类");
            return 0;
        }
        final int perBatch = 12;
        int ok = 0;
        int batches = 0;
        int total = hits.size();
        for (int i = 0; i < total; i += perBatch) {
            int end = Math.min(total, i + perBatch);
            batches++;
            try {
                ok += batch(inst, new ArrayList<Class<?>>(hits.subList(i, end)));
            } catch (Throwable t) {
                AgentLog.count("silent:RetrofitExec");
            }
            if (end < total) {
                try {
                    Thread.sleep(800L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        AgentLog.info("[P1-6 批量重传] " + what + " ⇒ 命中 " + total + " 类，重写成功 " + ok
                + "（分批 " + batches + " 批）");
        return ok;
    }
}
