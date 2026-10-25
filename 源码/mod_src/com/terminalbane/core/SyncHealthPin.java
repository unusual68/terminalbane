package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修432 · 取长补短】<b>血量"同步层兜底"（钉住）</b>。
 *
 * <p>动机（对手侧实证）：super-steve 6.8.10sp 会把自己玩家的 {@code SynchedEntityData}
 * 用 {@code klassPtr} 换成 {@code SSUtil$SafeSynchedEntityData} —— 那个子类在
 * {@code DATA_HEALTH} 这一项上<b>一律返回/写入 20.0f</b>，等于把"血量"钉死在<b>同步数据层</b>，
 * 而不是在每个实体类里打补丁。
 *
 * <p>我们这边对应的两个反问题：
 * <ol>
 *   <li><b>已判死的目标被"改回血"（诈尸）</b>：对手把血写回 &gt; 0 ⇒ 我们在这里按名单<b>每 5 tick 复核并重钉 0</b>
 *       （同时写实体自身与同步数据项）；</li>
 *   <li><b>我方剑携带者被"偷改血"</b>（例如被改到 0 但不走死亡流程）⇒ 采样自然血量，异常时写回。</li>
 * </ol>
 *
 * <p>纪律：
 * <ul>
 *   <li>不点名：判据是"是不是我们刚判死的目标"与"是不是握着我们这把剑的玩家"（都是结构性事实）；</li>
 *   <li>名单有上限（{@link #MAX_PIN}），条目有 TTL（{@link #TTL_MS}），复核节流（每 5 tick 一次、每次最多 8 条）；</li>
 *   <li>玩家侧只做"异常归零"这一种情形，正常受伤/正常死亡完全不碰。</li>
 * </ul>
 * 计数进自证行：{@code 血钉=钉N/复M/完K/护L}。
 */
public final class SyncHealthPin {

    /** 新钉入名单的次数。 */
    public static final AtomicLong PINS = new AtomicLong();
    /** 复核时发现"又被改回血" ⇒ 重钉的次数。 */
    public static final AtomicLong REPINS = new AtomicLong();
    /** 目标真的消失（removed）⇒ 结账。 */
    public static final AtomicLong DONE = new AtomicLong();
    /** 我方玩家侧"异常归零被写回"的次数。 */
    public static final AtomicLong PLAYER_FIX = new AtomicLong();
    /** 玩家血量采样次数。 */
    public static final AtomicLong PLAYER_SAMPLE = new AtomicLong();

    private static final int MAX_PIN = 64;
    private static final long TTL_MS = 20_000L;
    private static final int PER_PASS = 8;
    /** 复核节流：每 5 tick 一次。 */
    private static final int CHECK_EVERY = 5;
    /** 玩家侧采样/守护：每 10 tick 一次。 */
    private static final int PLAYER_EVERY = 10;

    /** 一条"应钉 0 血"的账。 */
    private static final class Pin {
        final WeakReference<LivingEntity> ref;
        final int entityId;
        final float value;
        final long born;

        Pin(LivingEntity e, float value) {
            this.ref = new WeakReference<>(e);
            this.entityId = e.getId();
            this.value = value;
            this.born = TrustedClock.monoMillis();
        }
    }

    private static final Map<UUID, Pin> PINS_MAP = new ConcurrentHashMap<>();
    private static final Map<UUID, Float> PLAYER_LAST = new ConcurrentHashMap<>();
    private static final AtomicLong TICKS = new AtomicLong();

    private SyncHealthPin() {
    }

    /** 把"刚判死"的目标钉住（血 = value，通常是 0）。 */
    public static void pinDead(LivingEntity e, float value) {
        if (e == null) {
            return;
        }
        try {
            UUID id = e.getUUID();
            if (id == null) {
                return;
            }
            if (PINS_MAP.size() >= MAX_PIN && !PINS_MAP.containsKey(id)) {
                return;
            }
            PINS_MAP.put(id, new Pin(e, value));
            PINS.incrementAndGet();
            pinNow(e, value);
        } catch (Throwable ignored) {
        }
    }

    /** 被钉住的条数（判读用）。 */
    public static int pinned() {
        return PINS_MAP.size();
    }

    /** 每 tick（内部自节流）：复核已判死目标的血，顺带守护我方玩家的血。 */
    public static void tick(MinecraftServer server) {
        // 【CR88c 评审修复】安全模式/研究档只观测：血钉复核与玩家血兜底都是写操作，必须让路。
        if (ModeGate.skip("SyncHealthPin.tick")) {
            return;
        }
        long n = TICKS.incrementAndGet();
        try {
            if (n % CHECK_EVERY == 0 && !PINS_MAP.isEmpty()) {
                checkDead(server);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (n % PLAYER_EVERY == 0 && server != null) {
                guardPlayers(server);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "血钉=钉" + PINS.get() + "/复" + REPINS.get() + "/完" + DONE.get() + "/护" + PLAYER_FIX.get();
    }

    // ------------------------------------------------------------------ 内部

    private static void checkDead(MinecraftServer server) {
        long now = TrustedClock.monoMillis();
        int done = 0;
        Iterator<Map.Entry<UUID, Pin>> it = PINS_MAP.entrySet().iterator();
        while (it.hasNext() && done < PER_PASS) {
            Map.Entry<UUID, Pin> en = it.next();
            Pin p = en.getValue();
            if (p == null || now - p.born > TTL_MS) {
                it.remove();
                continue;
            }
            done++;
            LivingEntity e = resolve(server, p);
            if (e == null || e.isRemoved()) {
                it.remove();
                DONE.incrementAndGet();
                continue;
            }
            float hp;
            try {
                hp = e.getHealth();
            } catch (Throwable t) {
                continue;
            }
            if (hp > 0.5F) {
                // 又被改回血 ⇒ 重钉（实体自身 + 同步数据项）
                pinNow(e, p.value);
                REPINS.incrementAndGet();
            }
        }
    }

    /** 钉一次：写实体血量 + 写同步数据项（双保险）。 */
    private static void pinNow(LivingEntity e, float value) {
        EntryProbe.enter("SyncHealthPin.pinNow");
        try {
            // 【车45CY · 修573】先把已被写歪的同步槽（Float 落进 INT 槽等）按声明类型复位
            SyncSlots.repairPolluted(e);
        } catch (Throwable ignored) {
        }
        try {
            e.setHealth(value);
        } catch (Throwable ignored) {
        }
        try {
            HealthFieldProbe.pinDataItem(e, value);
        } catch (Throwable ignored) {
        }
    }

    private static LivingEntity resolve(MinecraftServer server, Pin p) {
        LivingEntity e = p.ref.get();
        if (e != null && !e.isRemoved()) {
            return e;
        }
        if (server == null) {
            return null;
        }
        try {
            for (ServerLevel lv : server.getAllLevels()) {
                if (lv == null) {
                    continue;
                }
                Entity byId = lv.getEntity(p.entityId);
                if (byId instanceof LivingEntity le && !le.isRemoved()) {
                    return le;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 我方玩家血量兜底：只处理"被归零但没走死亡流程"这一种异常。 */
    private static void guardPlayers(MinecraftServer server) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p == null || !holdsOurSword(p)) {
                continue;
            }
            try {
                UUID id = p.getUUID();
                float hp = p.getHealth();
                PLAYER_SAMPLE.incrementAndGet();
                if (hp > 0.0F) {
                    PLAYER_LAST.put(id, Float.valueOf(hp));
                    continue;
                }
                // hp <= 0：正常死亡/濒死不碰；只有"没在死亡流程里"才写回
                if (p.isDeadOrDying() || p.hurtTime > 0) {
                    continue;
                }
                Float last = PLAYER_LAST.get(id);
                if (last != null && last.floatValue() > 0.0F) {
                    pinNow(p, last.floatValue());
                    PLAYER_FIX.incrementAndGet();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 是否握着我方那把剑（结构性判据，不看玩家名）。 */
    private static boolean holdsOurSword(ServerPlayer p) {
        try {
            return p.getMainHandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem
                    || p.getOffhandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem;
        } catch (Throwable t) {
            return false;
        }
    }
}