package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 防线 APPLIED 自证（第32轮修246）——专治「静默失败」的第二层。
 * <p>
 * 三层区分（缺一层都可能骗过人眼）：
 * <ol>
 *   <li><b>没挂上</b>：mixin 注入失败 ⇒ 由 {@code defaultRequire: 1} 报错 + SelfCheck 挂载对账点名；</li>
 *   <li><b>挂了没跑</b>：注入成功但 handler 从未被调用 ⇒ 本类记账为 0 命中；</li>
 *   <li><b>真跑过</b>：handler 首次进入时 {@link #hit} 打标，日志留一行 <code>[APPLIED] …</code>。</li>
 * </ol>
 * 历史教训：修228 瞄错方法、闸门"存在但从未生效"——存在性证明不了有效性，
 * 必须有"确实执行过"的证据链。每个 mixin handler 首行打标，就是这证据链的落点。
 */
public final class AppliedMark {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** id（mixin#handler）→ 命中计数。 */
    private static final Map<String, AtomicLong> HITS = new ConcurrentHashMap<>();

    private AppliedMark() {
    }

    /** handler 首行打标：记一次命中；首次命中打一行 [APPLIED] 自证日志（每 id 只打一次）。 */
    public static void hit(String id) {
        try {
            // [626-CQ] Hot path: this runs from 96 mixin injection points, i.e. on every
            // hooked call. computeIfAbsent() takes a bin lock and allocates a lambda each
            // time, so use a plain get() fast path and only allocate on the first miss.
            AtomicLong c = HITS.get(id);
            if (c == null) {
                AtomicLong fresh = new AtomicLong();
                AtomicLong prev = HITS.putIfAbsent(id, fresh);
                c = (prev != null) ? prev : fresh;
            }
            if (c.incrementAndGet() == 1L) {
                LOG.info("[TerminalBane] [APPLIED] {}", id);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【车45EJ ·修600】取某 handler 的命中计数（自证/冻结判据用）。 */
    public static long count(String id) {
        try {
            AtomicLong c = HITS.get(id);
            return c == null ? 0L : c.get();
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 该 id 是否真跑过。 */
    public static boolean fired(String id) {
        AtomicLong c = HITS.get(id);
        return c != null && c.get() > 0L;
    }

    /** 已自证（真跑过）的注入器个数。 */
    public static int firedCount() {
        int n = 0;
        for (AtomicLong c : HITS.values()) {
            if (c.get() > 0L) {
                n++;
            }
        }
        return n;
    }
}
