package com.terminalbane.core;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * KillSiteSealTable 纯表离线自测：不启动游戏、不依赖 MC 类。
 * 覆盖：邻接豁免、type vs class、ok 原版门、TTL 合并/保留首位置、过期、
 * ignore 老实体、新副本拒绝、扫码到期/标记、审计/上限/淘汰/clear/reset、非法输入。
 */
public final class KillSiteSealSelfTest {

    private static final String DIM = "minecraft:overworld";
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
        return new UUID(0x7B00000000000000L, n);
    }

    private static KillSiteSealTable.Arm arm(UUID target, String dim, double x, double y, double z,
                                             String cls, String typeKey, boolean ok, double radius,
                                             long now, long ttl, long sweepAtTick) {
        KillSiteSealTable.Arm a = new KillSiteSealTable.Arm();
        a.targetUuid = target;
        a.targetId = "id-" + target;
        a.dim = dim;
        a.x = x;
        a.y = y;
        a.z = z;
        a.cls = cls;
        a.typeKey = typeKey;
        a.ok = ok;
        a.radius = radius;
        a.until = now + ttl;
        a.now = now;
        a.sweepAtTick = sweepAtTick;
        return a;
    }

    public static void main(String[] args) {
        testBasicAndAdjacency();
        testTypeVsClassAndOkGate();
        testMergeTtlPositionIgnored();
        testIgnoredCap();
        testExpiryAndPrune();
        testSweepSchedule();
        testNearbyMergeDistance();
        testCapAndEviction();
        testClearResetAndAudit();
        testInvalidArms();
        System.out.println("==== killsite-selftest: pass=" + pass + " fail=" + fail + " ====");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void testBasicAndAdjacency() {
        KillSiteSealTable.reset();
        long now = 100_000L;
        UUID t1 = id(1);
        UUID n1 = id(101);
        UUID fresh = id(102);
        KillSiteSealTable.Arm a = arm(t1, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 101L);
        a.ignored.add(n1);
        KillSiteSealTable.ArmResult r = KillSiteSealTable.armRecord(a);
        check("basic:created", r != null && r.created && !r.merged);
        check("basic:ignored-count", r != null && r.ignoredCount == 1);
        check("basic:size", KillSiteSealTable.size() == 1 && KillSiteSealTable.targetCount() == 1);
        check("basic:match-class-new", KillSiteSealTable.match(
                "com.example.MobA", "example:moba", DIM, 1.0D, 64.0D, 0.0D, fresh, now + 1L));
        check("basic:match-type-diff-class", KillSiteSealTable.match(
                "com.example.MobASub", "example:moba", DIM, 2.0D, 64.0D, 0.0D, fresh, now + 1L));
        check("basic:match-class-diff-type", KillSiteSealTable.match(
                "com.example.MobA", "example:other", DIM, -2.0D, 64.0D, 0.0D, fresh, now + 1L));
        check("basic:match-unrelated", !KillSiteSealTable.match(
                "com.example.MobB", "example:mobb", DIM, 0.0D, 64.0D, 0.0D, fresh, now + 1L));
        check("basic:radius-edge-in", KillSiteSealTable.match(
                "com.example.MobA", null, DIM, 12.0D, 64.0D, 0.0D, fresh, now + 1L));
        check("basic:radius-out", !KillSiteSealTable.match(
                "com.example.MobA", null, DIM, 12.01D, 64.0D, 0.0D, fresh, now + 1L));
        check("basic:wrong-dim", !KillSiteSealTable.match(
                "com.example.MobA", "example:moba", "minecraft:the_nether", 0.0D, 64.0D, 0.0D, fresh, now + 1L));
        check("basic:ignored-old-entity", !KillSiteSealTable.match(
                "com.example.MobA", "example:moba", DIM, 0.0D, 64.0D, 0.0D, n1, now + 1L));
        check("basic:isIgnored-true", KillSiteSealTable.isIgnored(t1, n1));
        check("basic:isIgnored-false", !KillSiteSealTable.isIgnored(t1, fresh));
        check("basic:isIgnored-unknown-target", !KillSiteSealTable.isIgnored(id(999), n1));
        Set<UUID> ig = KillSiteSealTable.ignoredFor(t1);
        check("basic:ignoredFor-content", ig.size() == 1 && ig.contains(n1));
        boolean unmodifiable = false;
        try {
            ig.add(fresh);
        } catch (UnsupportedOperationException e) {
            unmodifiable = true;
        } catch (Throwable t) {
            unmodifiable = false;
        }
        check("basic:ignoredFor-unmodifiable", unmodifiable);
        check("basic:ignoredFor-unknown-empty", KillSiteSealTable.ignoredFor(id(999)).isEmpty());
        // 新副本（非 ignored、未过期、family 命中）被拒
        check("basic:new-copy-rejected", KillSiteSealTable.match(
                "com.example.MobA", "example:moba", DIM, 0.5D, 64.0D, 0.5D, fresh, now + 10_000L));
        check("basic:audit-match-hit", KillSiteSealTable.line().contains("/命中"));
    }

    private static void testTypeVsClassAndOkGate() {
        KillSiteSealTable.reset();
        long now = 200_000L;
        UUID t = id(2);
        KillSiteSealTable.Arm vanilla = arm(t, DIM, 5.0D, 64.0D, 5.0D,
                "net.minecraft.world.entity.monster.Zombie", "minecraft:zombie", false,
                12.0D, now, 30_000L, 10L);
        KillSiteSealTable.armRecord(vanilla);
        check("ok-false:vanilla-skipped", !KillSiteSealTable.match(
                "net.minecraft.world.entity.monster.Zombie", "minecraft:zombie",
                DIM, 5.0D, 64.0D, 5.0D, id(201), now + 1L));
        check("ok-false:nonvanilla-subclass-same-type", KillSiteSealTable.match(
                "com.example.ZombieSub", "minecraft:zombie", DIM, 5.0D, 64.0D, 5.0D, id(202), now + 1L));
        check("ok-false:vanilla-other-class-same-type", !KillSiteSealTable.match(
                "net.minecraft.world.entity.monster.Husk", "minecraft:zombie",
                DIM, 5.0D, 64.0D, 5.0D, id(203), now + 1L));

        KillSiteSealTable.reset();
        UUID t2 = id(3);
        KillSiteSealTable.Arm vanillaOk = arm(t2, DIM, 5.0D, 64.0D, 5.0D,
                "net.minecraft.world.entity.monster.Zombie", "minecraft:zombie", true,
                12.0D, now, 30_000L, 11L);
        KillSiteSealTable.armRecord(vanillaOk);
        check("ok-true:vanilla-allowed", KillSiteSealTable.match(
                "net.minecraft.world.entity.monster.Zombie", "minecraft:zombie",
                DIM, 5.0D, 64.0D, 5.0D, id(204), now + 1L));
        check("ok-true:vanilla-by-type", KillSiteSealTable.match(
                "net.minecraft.world.entity.monster.Husk", "minecraft:zombie",
                DIM, 5.0D, 64.0D, 5.0D, id(205), now + 1L));

        check("vanilla:net.minecraft", KillSiteSealTable.isVanillaName("net.minecraft.world.entity.Entity"));
        check("vanilla:net.minecraftforge", KillSiteSealTable.isVanillaName("net.minecraftforge.common.Foo"));
        check("vanilla:com.mojang", KillSiteSealTable.isVanillaName("com.mojang.blaze3d.Foo"));
        check("vanilla:java", KillSiteSealTable.isVanillaName("java.util.Foo"));
        check("vanilla:javax", KillSiteSealTable.isVanillaName("javax.annotation.Foo"));
        check("vanilla:mod-false", !KillSiteSealTable.isVanillaName("com.example.MobA"));
        check("vanilla:null-false", !KillSiteSealTable.isVanillaName(null));
    }

    private static void testMergeTtlPositionIgnored() {
        KillSiteSealTable.reset();
        long now = 300_000L;
        UUID t1 = id(11);
        UUID nOld = id(111);
        UUID nNew = id(112);
        UUID t2 = id(12);
        UUID t1Copy = id(13);

        KillSiteSealTable.Arm first = arm(t1, DIM, 10.0D, 64.0D, 10.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 200L);
        first.ignored.add(nOld);
        KillSiteSealTable.ArmResult r1 = KillSiteSealTable.armRecord(first);
        check("merge:first-created", r1 != null && r1.created);

        // 同 target UUID 远距离再次 arm：合并、保留首次位置、TTL 取 max、ignored 并集
        KillSiteSealTable.Arm second = arm(t1, DIM, 500.0D, 64.0D, 500.0D,
                "com.example.MobA", "example:moba", true, 10.0D, now + 5_000L, 90_000L, 300L);
        second.ignored.add(nNew);
        KillSiteSealTable.ArmResult r2 = KillSiteSealTable.armRecord(second);
        check("merge:same-target-merged", r2 != null && r2.merged && !r2.created && r2.seq == r1.seq);
        check("merge:size-one", KillSiteSealTable.size() == 1 && KillSiteSealTable.targetCount() == 1);
        check("merge:first-position-kept", KillSiteSealTable.match(
                "com.example.MobA", "example:moba", DIM, 10.0D, 64.0D, 10.0D, t1Copy, now + 5_000L));
        check("merge:second-position-not-used", !KillSiteSealTable.match(
                "com.example.MobA", "example:moba", DIM, 500.0D, 64.0D, 500.0D, t1Copy, now + 5_000L));
        check("merge:ttl-extended", KillSiteSealTable.match(
                "com.example.MobA", "example:moba", DIM, 10.0D, 64.0D, 10.0D, t1Copy, now + 40_000L));
        check("merge:ignored-union", KillSiteSealTable.isIgnored(t1, nOld)
                && KillSiteSealTable.isIgnored(t1, nNew));
        check("merge:ignored-size-two", KillSiteSealTable.ignoredFor(t1).size() == 2);

        // 更短的 TTL 不能缩短已有记录
        KillSiteSealTable.Arm shorter = arm(t1, DIM, 10.0D, 64.0D, 10.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 10_000L, 350L);
        KillSiteSealTable.armRecord(shorter);
        check("merge:ttl-not-shortened", KillSiteSealTable.match(
                "com.example.MobA", "example:moba", DIM, 10.0D, 64.0D, 10.0D, t1Copy, now + 50_000L));

        // 同维度邻近的不同目标：合并（保留首位置），目标 UUID 都登记；目标自身不得留在 ignored
        KillSiteSealTable.Arm near = arm(t2, DIM, 11.0D, 64.0D, 10.0D,
                "com.example.MobB", "example:mobb", false, 12.0D, now + 1_000L, 30_000L, 400L);
        near.ignored.add(t1);
        near.ignored.add(nNew);
        KillSiteSealTable.ArmResult r3 = KillSiteSealTable.armRecord(near);
        check("merge:near-target-merged", r3 != null && r3.merged
                && KillSiteSealTable.size() == 1 && KillSiteSealTable.targetCount() == 2);
        check("merge:near-family-b-kept", KillSiteSealTable.match(
                "com.example.MobB", "example:mobb", DIM, 11.0D, 64.0D, 10.0D, id(131), now + 2_000L));
        check("merge:near-family-a-kept", KillSiteSealTable.match(
                "com.example.MobA", "example:moba", DIM, 10.0D, 64.0D, 10.0D, t1Copy, now + 2_000L));
        check("merge:target-removed-from-ignored", !KillSiteSealTable.isIgnored(t2, t1)
                && !KillSiteSealTable.isIgnored(t1, t1));
        check("merge:new-target-copy-rejected", KillSiteSealTable.match(
                "com.example.MobB", "example:mobb", DIM, 11.0D, 64.0D, 10.0D, id(132), now + 2_000L));
        check("merge:ignoredFor-by-second-target", KillSiteSealTable.ignoredFor(t2).contains(nOld));
        check("merge:audit-merges", KillSiteSealTable.line().contains("/合并3"));
    }

    private static void testIgnoredCap() {
        KillSiteSealTable.reset();
        long now = 400_000L;
        UUID t = id(21);
        KillSiteSealTable.Arm a = arm(t, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L);
        for (int i = 0; i < 80; i++) {
            a.ignored.add(id(1_000 + i));
        }
        KillSiteSealTable.ArmResult r = KillSiteSealTable.armRecord(a);
        check("cap:ignored-64", r != null && r.ignoredCount == 64
                && KillSiteSealTable.ignoredFor(t).size() == 64);
        check("cap:first-kept", KillSiteSealTable.isIgnored(t, id(1_000)));
        check("cap:last-kept", KillSiteSealTable.isIgnored(t, id(1_063)));
        check("cap:overflow-dropped", !KillSiteSealTable.isIgnored(t, id(1_064)));
        KillSiteSealTable.Arm b = arm(t, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 2L);
        for (int i = 0; i < 80; i++) {
            b.ignored.add(id(2_000 + i));
        }
        KillSiteSealTable.armRecord(b);
        check("cap:merge-still-64", KillSiteSealTable.ignoredFor(t).size() == 64
                && !KillSiteSealTable.isIgnored(t, id(2_000)));
    }

    private static void testExpiryAndPrune() {
        KillSiteSealTable.reset();
        long now = 500_000L;
        UUID t = id(31);
        KillSiteSealTable.Arm a = arm(t, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 1_000L, 5L);
        KillSiteSealTable.armRecord(a);
        check("expiry:before", KillSiteSealTable.match(
                "com.example.MobA", null, DIM, 0.0D, 64.0D, 0.0D, id(32), now + 999L));
        check("expiry:at-boundary", !KillSiteSealTable.match(
                "com.example.MobA", null, DIM, 0.0D, 64.0D, 0.0D, id(32), now + 1_000L));
        check("expiry:after", !KillSiteSealTable.match(
                "com.example.MobA", null, DIM, 0.0D, 64.0D, 0.0D, id(32), now + 1_001L));
        check("expiry:still-recorded-until-prune", KillSiteSealTable.size() == 1);
        check("expiry:prune-removes", KillSiteSealTable.prune(now + 1_000L) == 1
                && KillSiteSealTable.size() == 0);
        check("expiry:audit-pruned", KillSiteSealTable.line().contains("/过期1"));
        KillSiteSealTable.Arm expired = arm(t, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 0L, 6L);
        check("expiry:arm-rejects-expired", KillSiteSealTable.armRecord(expired) == null
                && KillSiteSealTable.size() == 0);
    }

    private static void testSweepSchedule() {
        KillSiteSealTable.reset();
        long now = 600_000L;
        UUID t = id(41);
        UUID ign = id(411);
        KillSiteSealTable.Arm a = arm(t, DIM, 1.0D, 64.0D, 2.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 101L);
        a.ignored.add(ign);
        KillSiteSealTable.ArmResult r = KillSiteSealTable.armRecord(a);
        check("sweep:not-due", KillSiteSealTable.dueSweeps(100L).isEmpty());
        List<KillSiteSealTable.Sweep> due = KillSiteSealTable.dueSweeps(101L);
        check("sweep:due-one", due.size() == 1 && due.get(0).seq == r.seq
                && due.get(0).sweepAtTick == 101L && due.get(0).targetUuids.contains(t)
                && due.get(0).classes.contains("com.example.MobA")
                && due.get(0).typeKeys.contains("example:moba")
                && due.get(0).ignored.contains(ign) && due.get(0).x == 1.0D);
        KillSiteSealTable.Sweep s = due.get(0);
        check("sweep:matches-new-copy", s.matches("com.example.MobA", "example:moba", DIM,
                1.5D, 64.0D, 2.0D, id(412), now + 1L));
        check("sweep:matches-ignored-false", !s.matches("com.example.MobA", "example:moba", DIM,
                1.5D, 64.0D, 2.0D, ign, now + 1L));
        check("sweep:matches-expired-false", !s.matches("com.example.MobA", "example:moba", DIM,
                1.5D, 64.0D, 2.0D, id(412), now + 30_000L));
        check("sweep:pending-one", KillSiteSealTable.pendingSweepCount() == 1);
        // 扫尾前重复 arm：不把待扫时刻推迟（取更早）
        KillSiteSealTable.Arm later = arm(t, DIM, 1.0D, 64.0D, 2.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 150L);
        KillSiteSealTable.armRecord(later);
        check("sweep:earlier-kept", KillSiteSealTable.dueSweeps(101L).size() == 1);
        check("sweep:mark-ok", KillSiteSealTable.markSwept(r.seq, 101L));
        check("sweep:mark-twice-false", !KillSiteSealTable.markSwept(r.seq, 101L));
        check("sweep:none-after-mark", KillSiteSealTable.dueSweeps(200L).isEmpty()
                && KillSiteSealTable.pendingSweepCount() == 0);
        // 已扫过后再次 arm：重新排一次扫尾
        KillSiteSealTable.Arm rearm = arm(t, DIM, 1.0D, 64.0D, 2.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 250L);
        KillSiteSealTable.armRecord(rearm);
        check("sweep:rescheduled", KillSiteSealTable.dueSweeps(249L).isEmpty()
                && KillSiteSealTable.dueSweeps(250L).size() == 1);
        check("sweep:audit-done", KillSiteSealTable.line().contains("/扫尾1"));
    }

    private static void testNearbyMergeDistance() {
        KillSiteSealTable.reset();
        long now = 700_000L;
        UUID ta = id(51);
        UUID tb = id(52);
        UUID tc = id(53);
        KillSiteSealTable.armRecord(arm(ta, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L));
        KillSiteSealTable.ArmResult rb = KillSiteSealTable.armRecord(arm(tb, DIM, 1.5D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L));
        check("near:within-2-merged", rb != null && rb.merged && KillSiteSealTable.size() == 1);
        KillSiteSealTable.ArmResult rc = KillSiteSealTable.armRecord(arm(tc, DIM, 5.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L));
        check("near:beyond-2-separate", rc != null && rc.created && KillSiteSealTable.size() == 2
                && KillSiteSealTable.targetCount() == 3);
        KillSiteSealTable.ArmResult rd = KillSiteSealTable.armRecord(arm(id(54), "minecraft:the_nether",
                0.0D, 64.0D, 0.0D, "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L));
        check("near:other-dim-separate", rd != null && rd.created && KillSiteSealTable.size() == 3);
    }

    private static void testCapAndEviction() {
        KillSiteSealTable.reset();
        long now = 800_000L;
        for (int i = 0; i < KillSiteSealTable.MAX_RECORDS + 6; i++) {
            KillSiteSealTable.Arm a = arm(id(2_000 + i), DIM, i * 20.0D, 64.0D, 0.0D,
                    "com.example.Far", "example:far", false, 12.0D, now, 30_000L, 500L);
            KillSiteSealTable.ArmResult r = KillSiteSealTable.armRecord(a);
            if (r == null || !r.created) {
                check("cap:arm-" + i + "-created", false);
                return;
            }
        }
        check("cap:size-max", KillSiteSealTable.MAX_RECORDS == 64
                && KillSiteSealTable.size() == 64 && KillSiteSealTable.targetCount() == 64);
        check("cap:oldest-evicted", KillSiteSealTable.ignoredFor(id(2_000)).isEmpty()
                && !KillSiteSealTable.match("com.example.Far", "example:far", DIM,
                0.0D, 64.0D, 0.0D, id(9_000), now + 1L));
        int newest = 2_000 + KillSiteSealTable.MAX_RECORDS + 5;
        check("cap:newest-kept", KillSiteSealTable.match("com.example.Far", "example:far", DIM,
                (KillSiteSealTable.MAX_RECORDS + 5) * 20.0D, 64.0D, 0.0D, id(9_001), now + 1L));
        check("cap:due-64", KillSiteSealTable.dueSweeps(500L).size() == 64);
        check("cap:audit", KillSiteSealTable.line().contains("记录64")
                && KillSiteSealTable.line().contains("/淘汰6"));
    }

    private static void testClearResetAndAudit() {
        KillSiteSealTable.reset();
        long now = 900_000L;
        UUID t1 = id(61);
        UUID t2 = id(62);
        KillSiteSealTable.armRecord(arm(t1, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L));
        KillSiteSealTable.armRecord(arm(t2, DIM, 100.0D, 64.0D, 0.0D,
                "com.example.MobB", "example:mobb", false, 12.0D, now, 30_000L, 2L));
        check("clear:two", KillSiteSealTable.size() == 2);
        check("clear:match-before-clear", KillSiteSealTable.match(
                "com.example.MobA", null, DIM, 0.0D, 64.0D, 0.0D, id(63), now + 1L));
        check("clear:line-audit", KillSiteSealTable.line().contains("记录2")
                && KillSiteSealTable.line().contains("/登记2")
                && KillSiteSealTable.line().contains("/命中1"));
        check("clear:count", KillSiteSealTable.clear() == 2);
        check("clear:empty", KillSiteSealTable.size() == 0 && KillSiteSealTable.targetCount() == 0
                && KillSiteSealTable.pendingSweepCount() == 0
                && KillSiteSealTable.ignoredFor(t1).isEmpty()
                && !KillSiteSealTable.match("com.example.MobA", null, DIM,
                0.0D, 64.0D, 0.0D, id(63), now + 1L));
        KillSiteSealTable.armRecord(arm(t1, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L));
        KillSiteSealTable.reset();
        check("reset:empty", KillSiteSealTable.size() == 0
                && KillSiteSealTable.dueSweeps(999L).isEmpty());
        check("reset:counters", KillSiteSealTable.line().contains("记录0/目标0/待扫0/登记0/合并0/命中0"));
        KillSiteSealTable.ArmResult r = KillSiteSealTable.armRecord(arm(t1, DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L));
        check("reset:usable-after", r != null && r.created && KillSiteSealTable.size() == 1);
    }

    private static void testInvalidArms() {
        KillSiteSealTable.reset();
        long now = 1_000_000L;
        KillSiteSealTable.Arm a = arm(id(71), DIM, 0.0D, 64.0D, 0.0D,
                "com.example.MobA", "example:moba", false, 12.0D, now, 30_000L, 1L);
        a.targetUuid = null;
        check("invalid:null-target", KillSiteSealTable.armRecord(a) == null);
        a = arm(id(71), DIM, 0.0D, 64.0D, 0.0D, "com.example.MobA", "example:moba",
                false, Double.NaN, now, 30_000L, 1L);
        check("invalid:nan-radius", KillSiteSealTable.armRecord(a) == null);
        a = arm(id(71), DIM, 0.0D, 64.0D, 0.0D, "com.example.MobA", "example:moba",
                false, 0.0D, now, 30_000L, 1L);
        check("invalid:zero-radius", KillSiteSealTable.armRecord(a) == null);
        a = arm(id(71), DIM, Double.POSITIVE_INFINITY, 64.0D, 0.0D, "com.example.MobA", "example:moba",
                false, 12.0D, now, 30_000L, 1L);
        check("invalid:inf-x", KillSiteSealTable.armRecord(a) == null);
        a = arm(id(71), "", 0.0D, 64.0D, 0.0D, "com.example.MobA", "example:moba",
                false, 12.0D, now, 30_000L, 1L);
        check("invalid:empty-dim", KillSiteSealTable.armRecord(a) == null);
        a = arm(id(71), DIM, 0.0D, 64.0D, 0.0D, null, null,
                false, 12.0D, now, 30_000L, 1L);
        check("invalid:no-family", KillSiteSealTable.armRecord(a) == null);
        a = arm(id(71), DIM, 0.0D, 64.0D, 0.0D, "", "",
                false, 12.0D, now, 30_000L, 1L);
        check("invalid:empty-family", KillSiteSealTable.armRecord(a) == null);
        check("invalid:none-recorded", KillSiteSealTable.size() == 0 && KillSiteSealTable.armRecord(null) == null);
    }
}
