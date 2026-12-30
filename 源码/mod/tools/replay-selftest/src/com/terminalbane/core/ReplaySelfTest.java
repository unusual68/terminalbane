package com.terminalbane.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 【20261227 · C-E】RemovalReplayTable 纯调度表离线自测（不启动游戏、不加载运行时类）。
 *
 * <p>覆盖：tick→节拍映射、去重/合并 id、128 分片（0/1/127/128/129/300 id）、
 * maxTargets 淘汰（含完成/过期优先清理）、每 tick 包预算与到期顺序（含超大目标防饿死）、
 * 完成清理、服务端 tick 回退清空、状态复核回调模拟（含回调抛异常 fail-safe）、
 * clear/reset/非法入参与 line() 统计。</p>
 */
public final class ReplaySelfTest {

    private static int pass;
    private static int fail;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("PASS " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static UUID id(int n) {
        return new UUID(0x7265706c6179L, n);
    }

    private static int[] seq(int from, int count) {
        int[] a = new int[count];
        for (int i = 0; i < count; i++) {
            a[i] = from + i;
        }
        return a;
    }

    private static List<UUID> uuids(List<RemovalReplayTable.Target> list) {
        List<UUID> out = new ArrayList<UUID>();
        for (RemovalReplayTable.Target t : list) {
            out.add(t.uuid());
        }
        return out;
    }

    private static boolean has(List<RemovalReplayTable.Target> list, UUID u) {
        return uuids(list).contains(u);
    }

    public static void main(String[] args) {
        testDelays();
        testDedupeMerge();
        testChunk();
        testEviction();
        testBudget();
        testCompletion();
        testRollback();
        testStateCallback();
        testInvalidAndReset();
        System.out.println("PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    /** tick → 节拍映射：登记 tick 之后 +1/+2/+3/+5/+8/+13/+21/+34/+55 各到期一次。 */
    private static void testDelays() {
        System.out.println("-- tick/delay mapping --");
        RemovalReplayTable.reset();
        check("delays:constants", Arrays.equals(RemovalReplayTable.DELAYS,
                new long[]{1L, 2L, 3L, 5L, 8L, 13L, 21L, 34L, 55L}));
        check("chunk:const128", RemovalReplayTable.CHUNK_SIZE == 128);
        UUID a = id(1);
        RemovalReplayTable.Target t = RemovalReplayTable.schedule(a, new int[]{42}, 100L, 8);
        check("sched:created", t != null && RemovalReplayTable.size() == 1);
        check("sched:registeredTick", t != null && t.registeredTick() == 100L);
        check("sched:initialDue", t != null && t.nextDueTick() == 101L && t.delayIndex() == 0);
        check("due:atRegTickEmpty", RemovalReplayTable.due(100L, 8).isEmpty());
        long[] delays = RemovalReplayTable.DELAYS;
        int wave = 0;
        boolean mapOk = true;
        boolean markOk = true;
        for (long tick = 101L; tick <= 155L; tick++) {
            boolean expect = wave < delays.length && tick == 100L + delays[wave];
            List<RemovalReplayTable.Target> batch = RemovalReplayTable.due(tick, 8);
            boolean got = batch.size() == 1 && batch.get(0).uuid().equals(a);
            if (got != expect) {
                mapOk = false;
                System.out.println("  mismatch tick=" + tick + " expect=" + expect + " got=" + got);
            }
            if (expect) {
                boolean more = RemovalReplayTable.markDelayDone(a);
                if (more != (wave < delays.length - 1)) {
                    markOk = false;
                    System.out.println("  mark mismatch wave=" + wave + " more=" + more);
                }
                wave++;
            }
        }
        check("mapping:fibonacciTicks", mapOk && wave == 9);
        check("mapping:markDelayDone", markOk);
        check("mapping:completed", t != null && t.done() && !t.active()
                && RemovalReplayTable.size() == 0 && RemovalReplayTable.stored() == 1);
        check("mapping:stats", RemovalReplayTable.wavesTotal() == 9 && RemovalReplayTable.finishedTotal() == 1
                && RemovalReplayTable.scheduledTotal() == 1);
        check("mapping:pruneRemovesDone", RemovalReplayTable.prune() == 1 && RemovalReplayTable.stored() == 0);
        check("mapping:postDueEmpty", RemovalReplayTable.due(156L, 8).isEmpty());
        check("mapping:markAfterDoneFalse", !RemovalReplayTable.markDelayDone(a));
    }

    /** 同 UUID 合并 id、保留进度；完成/过期后重新登记从新节拍开始。 */
    private static void testDedupeMerge() {
        System.out.println("-- dedupe/merge --");
        RemovalReplayTable.reset();
        UUID a = id(2);
        RemovalReplayTable.Target t1 = RemovalReplayTable.schedule(a, new int[]{5, 5, 7, 7, 5}, 200L, 8);
        check("dedupe:ids", t1 != null && Arrays.equals(t1.ids(), new int[]{5, 7}));
        int[] peek = t1 == null ? new int[0] : t1.ids();
        if (peek.length > 0) {
            peek[0] = 999;
        }
        check("dedupe:idsCopy", t1 != null && Arrays.equals(t1.ids(), new int[]{5, 7}));
        List<RemovalReplayTable.Target> first = RemovalReplayTable.due(201L, 8);
        check("merge:firstDue", first.size() == 1 && first.get(0) == t1);
        check("merge:mark1", RemovalReplayTable.markDelayDone(a));
        RemovalReplayTable.Target t2 = RemovalReplayTable.schedule(a, new int[]{7, 9, 11, 5}, 201L, 8);
        check("merge:sameRecord", t2 == t1 && RemovalReplayTable.size() == 1);
        check("merge:idsUnion", t2 != null && Arrays.equals(t2.ids(), new int[]{5, 7, 9, 11}));
        check("merge:keepProgress", t2 != null && t2.registeredTick() == 200L && t2.delayIndex() == 1);
        check("merge:nextDueKept", t2 != null && t2.nextDueTick() == 202L);
        check("merge:stats", RemovalReplayTable.scheduledTotal() == 1 && RemovalReplayTable.mergedTotal() == 1);
        check("merge:targetFinished", RemovalReplayTable.targetFinished(a));
        RemovalReplayTable.Target t3 = RemovalReplayTable.schedule(a, new int[]{21}, 203L, 8);
        check("resched:fresh", t3 != null && t3 != t1 && t3.delayIndex() == 0
                && t3.registeredTick() == 203L && Arrays.equals(t3.ids(), new int[]{21}));
        check("resched:single", RemovalReplayTable.size() == 1 && RemovalReplayTable.stored() == 1
                && RemovalReplayTable.evictedTotal() == 0);
    }

    /** 128 分片：0/1/127/128/129/300 id。 */
    private static void testChunk() {
        System.out.println("-- chunk128 --");
        check("chunk:null", RemovalReplayTable.chunk(null, 128).length == 0);
        check("chunk:zero", RemovalReplayTable.chunk(new int[0], 128).length == 0);
        int[][] a1 = RemovalReplayTable.chunk(seq(0, 1), 128);
        check("chunk:1id", a1.length == 1 && Arrays.equals(a1[0], new int[]{0}));
        int[][] a127 = RemovalReplayTable.chunk(seq(0, 127), 128);
        check("chunk:127ids", a127.length == 1 && a127[0].length == 127);
        int[][] a128 = RemovalReplayTable.chunk(seq(0, 128), 128);
        check("chunk:128ids", a128.length == 1 && a128[0].length == 128);
        int[][] a129 = RemovalReplayTable.chunk(seq(0, 129), 128);
        check("chunk:129ids", a129.length == 2 && a129[0].length == 128
                && a129[1].length == 1 && a129[1][0] == 128);
        int[][] a300 = RemovalReplayTable.chunk(seq(0, 300), 128);
        check("chunk:300ids", a300.length == 3 && a300[0].length == 128
                && a300[1].length == 128 && a300[2].length == 44);
        boolean order = true;
        int flat = 0;
        for (int[] c : a300) {
            for (int v : c) {
                if (v != flat++) {
                    order = false;
                }
            }
        }
        check("chunk:300order", order && flat == 300);
        check("chunk:negFallback", RemovalReplayTable.chunk(seq(0, 129), 0).length == 2);
        check("chunk:size64", RemovalReplayTable.chunk(seq(0, 300), 64).length == 5);
        RemovalReplayTable.reset();
        RemovalReplayTable.Target t = RemovalReplayTable.schedule(id(3), seq(10, 300), 300L, 8);
        check("chunk:packetCount300", t != null && t.packetCount() == 3
                && RemovalReplayTable.chunk(t.ids()).length == 3);
    }

    /** maxTargets 淘汰：先清完成/过期项，仍满淘汰登记最早；同 UUID 合并/替换不淘汰。 */
    private static void testEviction() {
        System.out.println("-- maxTargets --");
        RemovalReplayTable.reset();
        UUID a = id(10);
        UUID b = id(11);
        UUID c = id(12);
        RemovalReplayTable.schedule(a, new int[]{1}, 10L, 2);
        RemovalReplayTable.schedule(b, new int[]{2}, 10L, 2);
        RemovalReplayTable.schedule(c, new int[]{3}, 11L, 2);
        check("evict:size", RemovalReplayTable.size() == 2 && RemovalReplayTable.stored() == 2);
        check("evict:oldest", RemovalReplayTable.evictedTotal() == 1);
        List<RemovalReplayTable.Target> due = RemovalReplayTable.due(12L, 8);
        check("evict:dueKeepsNew", has(due, b) && has(due, c) && !has(due, a));

        RemovalReplayTable.reset();
        UUID x = id(13);
        UUID y = id(14);
        UUID z = id(15);
        RemovalReplayTable.schedule(x, new int[]{1}, 20L, 2);
        RemovalReplayTable.schedule(y, new int[]{2}, 20L, 2);
        RemovalReplayTable.targetFinished(y);
        RemovalReplayTable.schedule(z, new int[]{3}, 21L, 2);
        check("evict:pruneFinishedFirst", RemovalReplayTable.size() == 2
                && RemovalReplayTable.evictedTotal() == 0 && RemovalReplayTable.stored() == 2);

        RemovalReplayTable.reset();
        UUID p = id(16);
        UUID q = id(17);
        RemovalReplayTable.schedule(p, new int[]{1}, 30L, 1);
        RemovalReplayTable.markExpired(p);
        RemovalReplayTable.schedule(q, new int[]{2}, 31L, 1);
        check("evict:pruneExpiredFirst", RemovalReplayTable.size() == 1
                && RemovalReplayTable.evictedTotal() == 0 && RemovalReplayTable.stored() == 1);

        RemovalReplayTable.reset();
        RemovalReplayTable.schedule(p, new int[]{1}, 40L, 1);
        RemovalReplayTable.schedule(p, new int[]{1, 5}, 40L, 1);
        check("evict:mergeNoEvict", RemovalReplayTable.size() == 1
                && RemovalReplayTable.evictedTotal() == 0 && RemovalReplayTable.mergedTotal() == 1);

        RemovalReplayTable.reset();
        RemovalReplayTable.schedule(p, new int[]{1}, 50L, 0);
        RemovalReplayTable.schedule(q, new int[]{2}, 51L, 0);
        check("evict:capClamp", RemovalReplayTable.size() == 1 && RemovalReplayTable.evictedTotal() == 1);
    }

    /** 每 tick 包预算、到期顺序（逾期优先、同 tick 登记序）、超大目标防饿死。 */
    private static void testBudget() {
        System.out.println("-- budget/due order --");
        RemovalReplayTable.reset();
        UUID a = id(20);
        UUID b = id(21);
        UUID c = id(22);
        UUID d = id(23);
        RemovalReplayTable.schedule(a, new int[]{1}, 0L, 16);          // 1 包
        RemovalReplayTable.schedule(b, seq(100, 130), 0L, 16);         // 2 包
        RemovalReplayTable.schedule(c, seq(300, 300), 0L, 16);         // 3 包
        RemovalReplayTable.schedule(d, new int[]{9}, 0L, 16);          // 1 包
        List<RemovalReplayTable.Target> batch1 = RemovalReplayTable.due(1L, 3);
        check("budget:tick1Order", batch1.size() == 2 && batch1.get(0).uuid().equals(a)
                && batch1.get(1).uuid().equals(b));
        check("budget:tick1Deferred", RemovalReplayTable.deferredTotal() == 2);
        for (RemovalReplayTable.Target t : batch1) {
            RemovalReplayTable.markDelayDone(t.uuid());
        }
        // tick2：c/d 的到期 tick=1 优先于 a/b 的新节拍 tick=2；c 需 3 包恰好占满
        List<RemovalReplayTable.Target> batch2 = RemovalReplayTable.due(2L, 3);
        check("budget:overdueFirst", batch2.size() == 1 && batch2.get(0).uuid().equals(c));
        check("budget:tick2Deferred", RemovalReplayTable.deferredTotal() == 5);
        RemovalReplayTable.markDelayDone(c);

        // 大目标装不下先跳过，小目标可填剩余预算
        RemovalReplayTable.reset();
        UUID big1 = id(24);
        UUID big2 = id(25);
        UUID small = id(26);
        RemovalReplayTable.schedule(big1, seq(0, 130), 10L, 8);
        RemovalReplayTable.schedule(big2, seq(200, 130), 10L, 8);
        RemovalReplayTable.schedule(small, new int[]{7}, 10L, 8);
        List<RemovalReplayTable.Target> batch3 = RemovalReplayTable.due(11L, 3);
        check("budget:fillWithSmall", batch3.size() == 2
                && batch3.get(0).uuid().equals(big1) && batch3.get(1).uuid().equals(small));
        check("budget:bigDeferred", RemovalReplayTable.deferredTotal() == 1);

        // 单个目标一次到期超过整 tick 预算：允许独自发送，避免永远饿死
        RemovalReplayTable.reset();
        UUID huge = id(27);
        UUID tiny = id(28);
        RemovalReplayTable.schedule(huge, seq(0, 300), 20L, 8); // 3 包
        RemovalReplayTable.schedule(tiny, new int[]{5}, 20L, 8); // 1 包
        List<RemovalReplayTable.Target> batch4 = RemovalReplayTable.due(21L, 2);
        check("budget:soloOverBudget", batch4.size() == 1 && batch4.get(0).uuid().equals(huge));
        check("budget:soloDeferred", RemovalReplayTable.deferredTotal() == 1);
        RemovalReplayTable.markDelayDone(huge);
        List<RemovalReplayTable.Target> batch5 = RemovalReplayTable.due(22L, 1);
        check("budget:tinyNext", batch5.size() == 1 && batch5.get(0).uuid().equals(tiny));

        // 不限预算的 due(tick) 返回全部到期；packetsPerTick<=0 按 1 处理
        RemovalReplayTable.reset();
        UUID x = id(30);
        UUID y = id(31);
        RemovalReplayTable.schedule(x, seq(0, 300), 30L, 8);
        RemovalReplayTable.schedule(y, new int[]{1}, 30L, 8);
        List<RemovalReplayTable.Target> all = RemovalReplayTable.due(31L);
        check("budget:unlimited", all.size() == 2);
        List<RemovalReplayTable.Target> clamped = RemovalReplayTable.due(31L, 0);
        check("budget:zeroAsOne", clamped.size() == 1 && clamped.get(0).uuid().equals(x)
                && RemovalReplayTable.deferredTotal() == 1);
    }

    /** 完成清理：自然走完 9 拍 / 提前结束 / 过期 / prune。 */
    private static void testCompletion() {
        System.out.println("-- completion/prune --");
        RemovalReplayTable.reset();
        UUID a = id(40);
        UUID b = id(41);
        RemovalReplayTable.schedule(a, new int[]{1}, 0L, 8);
        RemovalReplayTable.schedule(b, new int[]{2}, 0L, 8);
        check("finish:targetFinished", RemovalReplayTable.targetFinished(a)
                && !RemovalReplayTable.targetFinished(a));
        check("finish:markExpired", RemovalReplayTable.markExpired(b)
                && !RemovalReplayTable.markExpired(b));
        check("finish:inactive", RemovalReplayTable.size() == 0 && RemovalReplayTable.stored() == 2);
        check("finish:prune", RemovalReplayTable.prune() == 2 && RemovalReplayTable.stored() == 0
                && RemovalReplayTable.prune() == 0);
        check("finish:expiredStats", RemovalReplayTable.expiredTotal() == 1);
        List<RemovalReplayTable.Target> none = RemovalReplayTable.due(1L, 8);
        check("finish:notDue", none.isEmpty());
    }

    /** 服务端 tick 回退（新世界/停服重来）清空队列。 */
    private static void testRollback() {
        System.out.println("-- tick rollback --");
        RemovalReplayTable.reset();
        UUID a = id(50);
        RemovalReplayTable.schedule(a, new int[]{1}, 500L, 8);
        check("rollback:dueBefore", RemovalReplayTable.due(501L, 8).size() == 1);
        check("rollback:observeBack", RemovalReplayTable.observeTick(400L));
        check("rollback:cleared", RemovalReplayTable.size() == 0 && RemovalReplayTable.stored() == 0
                && RemovalReplayTable.rollbackClears() == 1 && RemovalReplayTable.lastTick() == 400L);
        check("rollback:sameTickOk", !RemovalReplayTable.observeTick(400L));
        check("rollback:increasingOk", !RemovalReplayTable.observeTick(401L));

        RemovalReplayTable.reset();
        RemovalReplayTable.schedule(a, new int[]{1}, 500L, 8);
        check("rollback:dueBefore2", RemovalReplayTable.due(501L, 8).size() == 1);
        List<RemovalReplayTable.Target> back = RemovalReplayTable.due(100L, 8);
        check("rollback:dueBackClears", back.isEmpty() && RemovalReplayTable.size() == 0
                && RemovalReplayTable.stored() == 0 && RemovalReplayTable.rollbackClears() == 1);

        RemovalReplayTable.reset();
        UUID b = id(51);
        RemovalReplayTable.schedule(a, new int[]{1}, 500L, 8);
        RemovalReplayTable.schedule(b, new int[]{2}, 100L, 8);
        List<RemovalReplayTable.Target> after = RemovalReplayTable.due(101L, 8);
        check("rollback:schedBackClears", RemovalReplayTable.rollbackClears() == 1
                && RemovalReplayTable.size() == 1 && after.size() == 1 && after.get(0).uuid().equals(b));
    }

    /** 状态复核回调模拟：仅命中 ERASED/幽灵名单的目标重播；不命中/回调抛异常都丢弃且不占预算。 */
    private static void testStateCallback() {
        System.out.println("-- state callback --");
        RemovalReplayTable.reset();
        UUID tracked = id(60);
        UUID gone = id(61);
        RemovalReplayTable.schedule(tracked, new int[]{11, 12}, 700L, 8);
        RemovalReplayTable.Target goneT = RemovalReplayTable.schedule(gone, new int[]{21, 22}, 700L, 8);
        Set<UUID> still = new HashSet<UUID>();
        still.add(tracked);
        List<RemovalReplayTable.Target> batch = RemovalReplayTable.due(701L, 8, still::contains);
        check("state:onlyTracked", batch.size() == 1 && batch.get(0).uuid().equals(tracked));
        check("state:dropped", RemovalReplayTable.stateSkips() == 1 && goneT != null
                && goneT.done() && !goneT.active());
        check("state:pruneDropped", RemovalReplayTable.prune() == 1
                && RemovalReplayTable.stored() == 1 && RemovalReplayTable.size() == 1);
        int packets = 0;
        for (RemovalReplayTable.Target t : batch) {
            packets += RemovalReplayTable.chunk(t.ids(), RemovalReplayTable.CHUNK_SIZE).length;
            RemovalReplayTable.markDelayDone(t.uuid());
        }
        check("state:simulatedSend", packets == 1 && RemovalReplayTable.wavesTotal() == 1);
        still.remove(tracked);
        List<RemovalReplayTable.Target> batch2 = RemovalReplayTable.due(702L, 8, still::contains);
        check("state:dropMidWay", batch2.isEmpty() && RemovalReplayTable.stateSkips() == 2
                && RemovalReplayTable.size() == 0);

        // 被丢弃的目标不占预算：它后面的追踪目标仍能在本 tick 被选中
        RemovalReplayTable.reset();
        UUID untracked = id(62);
        UUID ok = id(63);
        RemovalReplayTable.schedule(untracked, new int[]{31}, 800L, 8);
        RemovalReplayTable.schedule(ok, new int[]{32}, 800L, 8);
        Set<UUID> onlyOk = new HashSet<UUID>();
        onlyOk.add(ok);
        List<RemovalReplayTable.Target> b3 = RemovalReplayTable.due(801L, 1, onlyOk::contains);
        check("state:freesBudget", b3.size() == 1 && b3.get(0).uuid().equals(ok)
                && RemovalReplayTable.stateSkips() == 1);

        // 回调抛异常：按不再追踪处理（fail-safe 不发），不外抛，计数 stateErrors
        RemovalReplayTable.reset();
        UUID boom = id(64);
        RemovalReplayTable.schedule(boom, new int[]{41}, 900L, 8);
        Predicate<UUID> throwing = u -> {
            throw new RuntimeException("callback boom");
        };
        List<RemovalReplayTable.Target> b4 = RemovalReplayTable.due(901L, 8, throwing);
        check("state:callbackThrows", b4.isEmpty() && RemovalReplayTable.stateSkips() == 1
                && RemovalReplayTable.stateErrors() == 1 && RemovalReplayTable.size() == 0);
    }

    /** 非法入参、clear/reset 与 line() 统计。 */
    private static void testInvalidAndReset() {
        System.out.println("-- invalid/clear/reset/line --");
        RemovalReplayTable.reset();
        check("reset:zero", RemovalReplayTable.scheduledTotal() == 0
                && RemovalReplayTable.mergedTotal() == 0 && RemovalReplayTable.evictedTotal() == 0
                && RemovalReplayTable.wavesTotal() == 0 && RemovalReplayTable.finishedTotal() == 0
                && RemovalReplayTable.expiredTotal() == 0 && RemovalReplayTable.stateSkips() == 0
                && RemovalReplayTable.stateErrors() == 0 && RemovalReplayTable.deferredTotal() == 0
                && RemovalReplayTable.rollbackClears() == 0 && RemovalReplayTable.size() == 0
                && RemovalReplayTable.stored() == 0
                && RemovalReplayTable.lastTick() == RemovalReplayTable.NO_TICK);
        UUID a = id(70);
        check("invalid:nullUuid", RemovalReplayTable.schedule(null, new int[]{1}, 0L, 8) == null);
        check("invalid:nullIds", RemovalReplayTable.schedule(a, null, 0L, 8) == null);
        check("invalid:emptyIds", RemovalReplayTable.schedule(a, new int[0], 0L, 8) == null);
        check("invalid:noChange", RemovalReplayTable.size() == 0 && RemovalReplayTable.stored() == 0
                && RemovalReplayTable.scheduledTotal() == 0);
        RemovalReplayTable.schedule(a, new int[]{1, 2, 3}, 10L, 8);
        String line = RemovalReplayTable.line();
        check("line:contains", line.contains("重播表=") && line.contains("登记1"));
        int cleared = RemovalReplayTable.clear();
        check("clear:removes", cleared == 1 && RemovalReplayTable.size() == 0
                && RemovalReplayTable.stored() == 0
                && RemovalReplayTable.lastTick() == RemovalReplayTable.NO_TICK
                && RemovalReplayTable.scheduledTotal() == 1);
        RemovalReplayTable.reset();
        check("reset:afterClear", RemovalReplayTable.scheduledTotal() == 0 && RemovalReplayTable.size() == 0);
    }
}
