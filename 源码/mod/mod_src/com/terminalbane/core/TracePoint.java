package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DE · 修577】<b>写入者取证统一入口</b>（观测面；不改任何行为）。
 *
 * <p>动机（加强路线图 N2）：修573/574 已经证明「写入者类#方法:行」是把拉锯定责的最强证据；
 * 但此前只有同步槽/血条/mixin 三处会点名。本类把同一套取证铺到四个 choke point：
 * <ol>
 *   <li><b>实体移除链</b>（Entity.setRemoved，经 {@code EntityRemovedGuardMixin}）——"谁在移除"；</li>
 *   <li><b>背包/槽位写</b>（Inventory.setItem，经 {@code InventoryGuardMixin}）——"谁在动背包"；</li>
 *   <li><b>服务端→客户端包</b>（Connection.send/Send+Listener，经 {@code ConnectionSendTraceMixin}）
 *       ——只看关注名单包型（BossEvent/实体数据/装备/容器/属性/效果/实体增删等）；</li>
 *   <li><b>属性/效果写</b>（AttributeInstance.setBaseValue、LivingEntity.addEffect，经两个 trace mixin）
 *       ——"谁在改属性/上效果"。</li>
 *   <li><b>实体加入链</b>（ServerLevel.addFreshEntity，经 {@code EntityAddGuardMixin}）——"谁在加"（修584）；</li>
 *   <li><b>伤害链</b>（LivingEntity.hurt／setHealth，经 {@code DamageTraceMixin}）——"谁在打/谁在改血"（修584）；</li>
 *   <li><b>命令面</b>（Commands.performCommand，经 {@code CommandTraceMixin}）——"谁在用命令"（修584）。</li>
 * </ol>
 *
 * <p><b>纪律（热路径要轻）</b>：每个 choke point 都先过 {@link #sample} 节流（默认 2s/bucket），
 * 采样放行后才拍栈判来源；**只有第三方发起**才记账与播报（我方/原版/Forge 一律不记）。
 * 全部 try/catch；开关 {@code writerTrace}（默认 true）。
 * 计数进自证行：{@code 取证=移N/包N/属N/效N/槽N/加N/伤N/令N}（修584 扩 3 项）。
 */
public final class TracePoint {

    /** 移除链取证计数。 */
    public static final AtomicLong REMOVE = new AtomicLong();
    /** 发包取证计数。 */
    public static final AtomicLong PACKET = new AtomicLong();
    /** 属性写取证计数。 */
    public static final AtomicLong ATTR = new AtomicLong();
    /** 效果写取证计数。 */
    public static final AtomicLong EFFECT = new AtomicLong();
    /** 槽位写取证计数。 */
    public static final AtomicLong SLOT = new AtomicLong();
    /** 【车45DN · 修584】实体加入链取证计数。 */
    public static final AtomicLong JOIN = new AtomicLong();
    /** 【车45DN · 修584】伤害链取证计数（hurt／setHealth）。 */
    public static final AtomicLong DAMAGE = new AtomicLong();
    /** 【车45DN · 修584】命令面取证计数。 */
    public static final AtomicLong CMD = new AtomicLong();

    private static final Map<String, Long> LAST = new ConcurrentHashMap<String, Long>();
    private static final int MAX_KEYS = 256;

    private TracePoint() {
    }

    /** 总闸（默认 true）。 */
    public static boolean on() {
        try {
            return BaneConfig.writerTrace;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "取证=移" + REMOVE.get() + "/包" + PACKET.get() + "/属" + ATTR.get() + "/效" + EFFECT.get() + "/槽" + SLOT.get()
                + "/加" + JOIN.get() + "/伤" + DAMAGE.get() + "/令" + CMD.get();
    }

    /** 节流采样：同一 bucket 每 ms 毫秒最多放行一次（热路径前置门）。 */
    public static boolean sample(String bucket, long ms) {
        try {
            long now = TrustedClock.monoMillis();
            Long last = LAST.get(bucket);
            if (last != null && now - last.longValue() < ms) {
                return false;
            }
            if (LAST.size() > MAX_KEYS) {
                LAST.clear();
            }
            LAST.put(bucket, Long.valueOf(now));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 仅「第三方发起」才记账：先采样节流，再拍栈判来源。
     *  @return 记到的第三方写入者「类#方法:行」；未记账返回 null（供调用方接着喂断源/嫌疑板）。 */
    public static String noteThirdParty(String kind, String detail, String bucket, long ms, AtomicLong counter) {
        try {
            if (!on() || !sample(bucket, ms)) {
                return null;
            }
            if (!BaneModRegistry.fromThirdParty(BaneModRegistry.snapshotStack())) {
                return null;
            }
            counter.incrementAndGet();
            String w = writerOf();
            GuardEvents.reportThrottled("trace:" + kind + ":" + bucket,
                    "[车45DE 写入者取证] " + kind + "：" + detail + "｜写入者=" + w);
            // 【车45DK · 修582】喂嫌疑聚合板（mod 侧写入器；与 agent 侧同文件）
            try {
                int h = w == null ? -1 : w.indexOf('#');
                SuspectsFile.note("写入者", kind + "：" + detail, SuspectsFile.rootOf(h > 0 ? w.substring(0, h) : w));
            } catch (Throwable ignored) {
            }
            return w;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 服务端→客户端包采样：只看关注名单里的包型，命中且第三方才记账。 */
    public static void notePacket(Object packet) {
        try {
            if (!on() || packet == null) {
                return;
            }
            String cn = packet.getClass().getName();
            if (!watched(cn)) {
                return;
            }
            if (!sample("pkt:" + cn, 2000L)) {
                return;
            }
            if (!BaneModRegistry.fromThirdParty(BaneModRegistry.snapshotStack())) {
                return;
            }
            PACKET.incrementAndGet();
            GuardEvents.reportThrottled("trace:pkt:" + cn,
                    "[车45DE 写入者取证] 服务端→客户端包：" + cn + "｜发出者=" + writerOf());
        } catch (Throwable ignored) {
        }
    }

    /** 关注包型（结构性：按类名形状，不认任何 mod）。 */
    private static boolean watched(String cn) {
        return cn.contains("BossEvent")
                || cn.contains("SetEntityData")
                || cn.contains("SetEquipment")
                || cn.contains("ContainerSetContent")
                || cn.contains("ContainerSetSlot")
                || cn.contains("UpdateAttributes")
                || cn.contains("UpdateMobEffect")
                || cn.contains("RemoveEntities")
                || cn.contains("AddEntity");
    }

    /** 第一个「不是 JDK / 不是原版 / 不是 Forge / 不是本工具」的栈帧 = 写入者（取证用）。 */
    public static String writerOf() {
        try {
            for (StackTraceElement s : new Throwable().getStackTrace()) {
                String c = s.getClassName();
                if (c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.")
                        || c.startsWith("net.minecraft.") || c.startsWith("net.minecraftforge.")
                        || c.startsWith("cpw.mods.") || c.startsWith("com.terminalbane.core.TracePoint")) {
                    continue;
                }
                return c + "#" + s.getMethodName() + ":" + s.getLineNumber();
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }
}