package com.terminalbane.core;

import java.util.List;
import com.terminalbane.item.BaneSwordItem;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.entity.PartEntity;

/** 用真实生产选敌、认领和 Forge 的 AABB/Vec3 比较两版；每个场景均由 sweepNow 触发。 */
public final class SweepTest {
    static final class Own extends LivingEntity {
        Own(ServerLevel level) { super(level, 0, 1); }
    }
    private static ServerLevel world;
    private static ServerPlayer actor;
    private static boolean baseline;
    private static int checks;

    private static void reset() {
        world = new ServerLevel();
        actor = new ServerPlayer(world);
        BaneConfig.swordSectorSweep = false;
        BaneConfig.swordSectorMax = 128;
        BaneConfig.sweepRange = 6;
        BaneConfig.leftClickMode = BaneConfig.LeftClickMode.EXECUTE;
        SwordEntry.clearAll();
        BaneCore.hits.clear();
        SwordHealthGate.watches = BaneSwordItem.drops = HealthOnlyAttack.calls = 0;
    }
    private static LivingEntity mob(double x, double z) {
        LivingEntity e = new LivingEntity(world, x, z);
        world.entities.add(e);
        return e;
    }
    private static PartEntity<Entity> part(Entity body, double z) {
        PartEntity<Entity> e = new PartEntity<>(world, body, 0, z);
        world.parts.add(e);
        return e;
    }
    private static void expect(String scenario, Entity... expected) {
        boolean hit = SwordSweep.sweepNow(actor);
        List<Entity> actual = BaneCore.hits;
        assert hit == (expected.length > 0) : scenario + " result=" + hit;
        assert actual.size() == expected.length : scenario + " hits=" + actual.size();
        for (int i = 0; i < expected.length; i++) assert actual.get(i) == expected[i] : scenario + " slot=" + i;
        assert SwordHealthGate.watches == expected.length && BaneSwordItem.drops == expected.length : scenario;
        checks++;
    }
    private static void compare() {
        reset();
        Entity side = mob(1, 2), aimed = mob(0, 5);
        expect("aim vs nearer side mob", baseline ? side : aimed);
        reset();
        LivingEntity huge = mob(0, 8);
        huge.width = 4;
        if (baseline) expect("center too far"); else expect("surface at 6", huge);
        reset();
        Entity boss = mob(25, 40);
        part(boss, 4);
        if (baseline) expect("missing part"); else expect("separate part table", boss);
        reset();
        BaneConfig.swordSectorSweep = true;
        BaneConfig.swordSectorMax = 1;
        Entity first = mob(0, 8), second = mob(0, 9);
        assert SwordEntry.reserve(actor, first);
        if (baseline) expect("claimed wastes slot"); else expect("refill vacant slot", second);
        reset();
        BaneConfig.swordSectorSweep = true;
        BaneConfig.swordSectorMax = 1;
        boss = mob(0, 60);
        world.entities.add(part(boss, 8));
        side = mob(0, 10);
        expect("part vs body distance", baseline ? side : boss);
        reset();
        BaneConfig.swordSectorSweep = true;
        side = mob(0.45, 2);
        aimed = mob(0, 5);
        if (baseline) expect("sector order", side, aimed); else expect("aim first", aimed, side);
        reset();
        world.entities.add(new LivingEntity(world, 0, 2) {
            @Override public boolean isAlive() { throw new IllegalStateException("bad candidate"); }
        });
        aimed = mob(0, 4);
        if (baseline) expect("iteration aborted"); else expect("candidate isolated", aimed);
        System.out.println((baseline ? "baseline: side, miss, miss, miss, other mob, side first, miss" :
                "current:  aimed, surface, parent, refilled, parent, aim first, isolated") + " (" + checks + " comparisons)");
    }
    private static void geometry() {
        reset();
        mob(0, 8.0001).width = 4;
        expect("surface outside");
        reset();
        mob(0, 4);
        world.wallZ = 2;
        expect("blocked");
        reset();
        LivingEntity huge = mob(0, 5);
        huge.width = 4;
        world.wallZ = 4;
        expect("surface before wall", huge);
        reset();
        Entity near = mob(0, 2);
        mob(0, 4);
        mob(1, 1);
        expect("front intersection", near);
        assert world.clips == 1 && world.scans == 1 : "redundant block ray or snapshot";
        reset();
        Entity inside = mob(0, 0);
        expect("inside box", inside);
        reset();
        LivingEntity zero = mob(1, 3);
        zero.width = zero.height = 0;
        mob(0, -1);
        expect("zero-sized cone fallback", zero);
        reset();
        LivingEntity up = mob(0, 0);
        up.y = 6;
        actor.look = new Vec3(0, 1, 0);
        expect("vertical", up);
        reset();
        mob(0, 3).alive = false;
        Entity alive = mob(1, 2);
        expect("living before fallback", alive);
        reset();
        LivingEntity fallback = mob(0, 3);
        fallback.alive = false;
        expect("present fallback", fallback);
        reset();
        mob(0, 3).alive = false;
        world.entities.get(0).present = false;
        expect("absent fallback");
    }
    private static void sectorAndGuards() {
        reset();
        BaneConfig.swordSectorSweep = true;
        LivingEntity boss = mob(0, 70);
        boss.alive = false;
        part(boss, 18);
        world.entities.add(part(boss, 8));
        part(boss, 9);
        Entity other = mob(0, 10);
        expect("nearest part also drives 16-block fallback", boss, other);
        reset();
        BaneConfig.swordSectorSweep = true;
        boss = mob(0, 5);
        part(boss, 2);
        part(boss, 4);
        expect("one body, two parts, two paths", boss);
        reset();
        BaneConfig.swordSectorSweep = true;
        BaneConfig.swordSectorMax = 1;
        boss = mob(0, 5);
        part(boss, 2);
        mob(0, 3);
        expect("primary counted once in top N", boss);
        reset();
        BaneConfig.swordSectorSweep = true;
        part(actor, 1);
        ServerPlayer alias = new ServerPlayer(world);
        alias.uuid = actor.uuid;
        part(alias, 2);
        part(new LivingEntity(new ServerLevel(), 0, 2), 3);
        part(null, 3);
        world.entities.addAll(List.of(actor, alias, new Own(world), new ItemEntity(world), new ExperienceOrb(world)));
        mob(Double.NaN, 1);
        mob(0, -5);
        Entity gone = mob(0, 2);
        gone.removed = true;
        gone.present = false;
        expect("self, stale, foreign world, invalid positions and technical targets");
        reset();
        Entity aimed = mob(0, 4);
        mob(1, 2);
        assert SwordEntry.reserve(actor, aimed);
        expect("claimed single does not redirect");
        assert SwordEntry.sweepReady(actor, TrustedClock.millis) : "duplicate consumed cooldown";
        world.tick++;
        expect("next tick", aimed);
        reset();
        BaneConfig.swordSectorSweep = true;
        mob(0, 10);
        world.wallZ = 1;
        expect("sector independent of wall", world.entities.get(0));
        reset();
        BaneConfig.swordSectorSweep = true;
        BaneConfig.swordSectorMax = 5;
        for (int i = 0; i < 80; i++) mob(0, 90 - i);
        TimeBudget.expired = true;
        expect("partial scan respects cap", world.entities.get(30), world.entities.get(29), world.entities.get(28),
                world.entities.get(27), world.entities.get(26));
        TimeBudget.expired = false;
    }
    private static void modes() {
        reset();
        Entity target = mob(0, 3);
        SwordSweep.onSwing(actor, InteractionHand.OFF_HAND);
        ModeGate.disabled = true;
        expect("non-intervention");
        ModeGate.disabled = false;
        BaneConfig.combatMaster = false;
        expect("master off");
        BaneConfig.combatMaster = true;
        BaneConfig.swordSweep = false;
        expect("sweep off");
        BaneConfig.swordSweep = true;
        BaneConfig.leftClickKill = false;
        expect("left off");
        BaneConfig.leftClickKill = true;
        actor.sword = false;
        expect("not sword");
        actor.sword = true;
        assert world.scans == 0;
        BaneConfig.leftClickMode = BaneConfig.LeftClickMode.HEALTH_CHANGE;
        HealthOnlyAttack.success = true;
        expect("health mode", target);
        assert HealthOnlyAttack.calls == 1;
        reset();
        BaneConfig.leftClickMode = BaneConfig.LeftClickMode.HEALTH_CHANGE;
        HealthOnlyAttack.success = false;
        expect("health mode fallback", mob(0, 2));
        assert HealthOnlyAttack.calls == 1;
    }
    public static void main(String[] args) {
        baseline = "baseline".equals(args[0]);
        compare();
        if (baseline) return;
        geometry();
        sectorAndGuards();
        modes();
        assert SilentWatch.ignored == 1;
        System.out.println("PASS " + checks + " scenarios (real AABB and Vec3, stub world, no game launched)");
    }
}
