package com.terminalbane.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【某状态模组 可学点 3/5 + A 口径】**显式复活策略**。
 *
 * <p>口径（2026-11-19 用户确认）：只放开 <b>某状态模组 类目标 / 诱饵 / 观测体</b>；
 * **假玩家 / 归零兽仍按"杀不掉，不是复活"**，不走这里。
 *
 * <p>某状态模组 的 {@code AbstractTruthEntity.load()} 读到死档会无条件满血复活；那是"无上限、
 * 无日志、无冷却"的复活。本类只学"复活"这件事，不学它的无边界：
 * <ul>
 *   <li>白名单来自 {@code StateDir.file("terminalbane-revive.txt")}，一行一个类前缀，{@code #} 注释；</li>
 *   <li>同一 UUID 最多 {@link #MAX_REVIVES} 次，两次之间至少 {@link #COOLDOWN_MS}；</li>
 *   <li>假玩家/归零兽/傀儡在 {@link #NEVER} 里硬拒绝；</li>
 *   <li>每次允许/拒绝都计数，{@link #summaryLine()} 进自证。</li>
 * </ul>
 *
 * <p>默认文件不存在 ⇒ 白名单为空 ⇒ 行为与之前完全一致（存档哨兵照旧拦）。
 */
public final class RevivePolicy {

    public static final String FILE_NAME = "terminalbane-revive.txt";
    public static final int MAX_REVIVES = 3;
    public static final long COOLDOWN_MS = 30_000L;
    /** 2026-11-06 口径：这些类型永不复活，即使写进白名单也拒绝。 */
    private static final String[] NEVER = {
            "com.terminalbane.entity.OwnedFakePlayer",
            "com.terminalbane.entity.FakePlayer",
            "com.terminalbane.entity.AnnihilationBeast",
            "com.terminalbane.entity.SwordWarden"
    };

    private static final com.terminalbane.core.CanonicalMap<State> STATES = new com.terminalbane.core.CanonicalMap<State>();
    private static volatile List<String> allowed = Collections.emptyList();
    private static volatile boolean loaded = false;

    public static final AtomicLong ALLOWED = new AtomicLong();
    public static final AtomicLong DENIED_NOT_LISTED = new AtomicLong();
    public static final AtomicLong DENIED_LIMIT = new AtomicLong();
    public static final AtomicLong DENIED_COOLDOWN = new AtomicLong();
    public static final AtomicLong DENIED_NEVER = new AtomicLong();

    private RevivePolicy() {
    }

    private static final class State {
        int count;
        long last;
    }

    /** 存档哨兵在决定丢弃前的判据：true ⇒ 放它进来（显式复活）。 */
    public static boolean allow(String className, UUID id) {
        try {
            if (className == null || id == null) {
                return false;
            }
            if (isNever(className)) {
                DENIED_NEVER.incrementAndGet();
                return false;
            }
            ensureLoaded();
            List<String> list = allowed;
            if (list.isEmpty() || !matches(list, className)) {
                DENIED_NOT_LISTED.incrementAndGet();
                return false;
            }
            long now = System.currentTimeMillis();
            if (STATES.size() > 1024) {
                STATES.clear();
            }
            State st = STATES.get(id);
            if (st == null) {
                st = new State();
                STATES.put(id, st);
            }
            if (st.count >= MAX_REVIVES) {
                DENIED_LIMIT.incrementAndGet();
                return false;
            }
            if (st.count > 0 && now - st.last < COOLDOWN_MS) {
                DENIED_COOLDOWN.incrementAndGet();
                return false;
            }
            st.count++;
            st.last = now;
            ALLOWED.incrementAndGet();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isNever(String cls) {
        for (String n : NEVER) {
            if (cls.startsWith(n)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(List<String> list, String cls) {
        for (String p : list) {
            if (p != null && p.length() >= 5 && cls.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** 惰性读一次白名单文件；文件不存在 = 空名单。 */
    public static void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (RevivePolicy.class) {
            if (loaded) {
                return;
            }
            loaded = true;
            List<String> list = new ArrayList<String>();
            try {
                File f = StateDir.file(FILE_NAME);
                if (!f.isFile()) {
                    f = StateDir.legacy(FILE_NAME); // 公开目录回退：用户可直接放 /storage/emulated/0/FCL/terminalbane-revive.txt
                }
                if (f != null && f.isFile()) {
                    for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                        String s = line == null ? "" : line.trim();
                        if (s.isEmpty() || s.startsWith("#")) {
                            continue;
                        }
                        if (s.length() >= 5 && !list.contains(s)) {
                            list.add(s);
                        }
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：白名单文件不可读 ⇒ 按空名单（默认不解锁复活） */
            }
            allowed = Collections.unmodifiableList(list);
        }
    }

    public static String summaryLine() {
        return "显式复活=允" + ALLOWED.get() + "/拒单" + DENIED_NOT_LISTED.get()
                + "/拒次" + DENIED_LIMIT.get() + "/拒冷" + DENIED_COOLDOWN.get()
                + "/拒硬" + DENIED_NEVER.get() + "/名单" + allowed.size();
    }

    public static int allowedCount() {
        return allowed.size();
    }

    /** 低价前置判断：没有白名单时调用方不必走 allow()，避免每个 NBT 载入都计数。 */
    public static boolean hasAny() {
        ensureLoaded();
        return !allowed.isEmpty();
    }

    /** 测试用：绕过文件，设置白名单并清状态。 */
    public static void setAllowedForTest(String... prefixes) {
        List<String> list = new ArrayList<String>();
        if (prefixes != null) {
            for (String p : prefixes) {
                if (p != null && p.length() >= 5) {
                    list.add(p);
                }
            }
        }
        allowed = Collections.unmodifiableList(list);
        loaded = true;
        STATES.clear();
        ALLOWED.set(0L);
        DENIED_NOT_LISTED.set(0L);
        DENIED_LIMIT.set(0L);
        DENIED_COOLDOWN.set(0L);
        DENIED_NEVER.set(0L);
    }

    public static void resetForTest() {
        setAllowedForTest();
    }
}
