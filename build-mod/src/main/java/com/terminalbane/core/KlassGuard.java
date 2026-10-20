package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 类指针守护（第31轮修11 · **通用**）。
 * <p>
 * 历史上有 mod 用 {@code Unsafe} 直接改「活对象的类指针」（把玩家换成 DeathLocalPlayer、把世界换成空世界）——
 * 这种情况下对象**引用不变**，所以引用级守护（ClientObjectGuard）看不到。
 * <p>
 * 这里做「实际类」检测：{@code instanceof} 对「类被换掉的对象」会返回 false → 记录告警（含实际类名）。
 * 不尝试重建对象（那不安全），只负责**发现 + 记录 + 进事件页**。
 *
 * <p><b>【修411 · 取长补短】</b>两处升级（源自永爱 1.1 实证）：
 * <ol>
 *   <li><b>判据：{@code instanceof} → 严格类相等</b>。永爱 1.1 的 {@code builtin/ForeverLocalPlayer}、
 *       {@code DeathLocalPlayer}、{@code ForeverClientLevel}、{@code ForeverLevelRenderer}、
 *       {@code ForeverGameRenderer}、{@code ForeverEntityRenderDispatcher} 都是**原版类的子类**——
 *       用 instanceof 判**永远为真 ⇒ 漏检**；必须 {@code obj.getClass() != 原版类}。</li>
 *   <li><b>监视面：3 处 → 7 处</b>。永爱 1.1 {@code ForeverUtil} 的换类清单为
 *       {@code Minecraft.player/.gui/.level/.levelRenderer/.gameRenderer/.entityRenderDispatcher}
 *       加 {@code ServerPlayer} ⇒ 逐一对账。</li>
 * </ol>
 * 指针还原（KlassPtr.swap）留待下一车（需先做安全评估）。
 */
public final class KlassGuard {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 【修411】已报过的「位置|实际类」——同一异常只报一次（修406 降噪纪律）。 */
    private static final java.util.Set<String> REPORTED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** 【修412】每个位置已还原次数（防拉锯：同一位置最多 {@value #MAX_RESTORE_PER_SLOT} 次）。 */
    private static final java.util.Map<String, Integer> RESTORES =
            new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    private static final int MAX_RESTORE_PER_SLOT = 3;
    private static long counter;
    /** 【车45DP · 修586】巡检自证：扫描轮次 / 检出换类次数。 */
    public static final java.util.concurrent.atomic.AtomicLong SWEEPS =
            new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong SWAPS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【车45DP · 修586】自证行片段。 */
    public static String line() {
        return "换类巡检=扫" + SWEEPS.get() + "/换" + SWAPS.get();
    }

    private KlassGuard() {
    }


    /**
     * 【修411/412】严格类相等判定：子类也算异常（永爱式换指针），同一「位置|实际类」只报一次。
     *
     * <p><b>【修412 · 指针还原】安全评估与四道闸</b>（用户要求"先做安全评估"）：
     * <ol>
     *   <li><b>仅第三方类</b>：实际类不得属于 {@code net.minecraft / net.minecraftforge / cpw.mods /
     *       com.mojang / com.terminalbane}——原版或我方自己的子类**绝不还原**（怕撞自家功能）。</li>
     *   <li><b>仅"原版类的子类"</b>：{@code vanilla.isAssignableFrom(actual)} 必须成立。字段布局在
     *       原版基础上**追加**才安全；若实际类根本不是它的子类（= 完全不同的类被塞进来），
     *       <b>只报不还原</b>（那属于结构不同、换了会崩）。</li>
     *   <li><b>仅客户端 6 处指针</b>（玩家/世界/GUI/关卡渲染器/游戏渲染器/实体渲染调度器）；
     *       服务端玩家永不还原（风险高、收益低）。</li>
     *   <li><b>每位置最多 3 次</b>：对手反复换回去也不陪它拉锯（宁漏勿战）。</li>
     * </ol>
     * 另有总开关 {@code BaneConfig.klassGuardRestore}（关掉 ⇒ 退化为只告警，与修411 行为一致）。
     */
    private static void checkStrict(String tag, Object obj, Class<?> vanilla, boolean allowRestore) {
        if (obj == null || vanilla == null) {
            return;
        }
        try {
            Class<?> actual = obj.getClass();
            if (actual == vanilla) {
                return;
            }
            String key = tag + "|" + actual.getName();
            if (REPORTED.add(key)) {
                SWAPS.incrementAndGet(); // 【车45DP · 修586】
                LOG.warn("[TerminalBane] 类指针守护：{} 被换成 {}（原版 {}）",
                        tag, actual.getName(), vanilla.getName());
                GuardEvents.reportThrottled("klassguard:" + key,
                        "类指针守护：" + tag + " 实际类 " + actual.getName()
                                + "（应为 " + vanilla.getName() + "）");
            }
            // 【修412】还原（四道闸，见方法 javadoc）
            if (!allowRestore || !BaneConfig.klassGuardRestore || isTrusted(actual)
                    || !vanilla.isAssignableFrom(actual)) {
                return;
            }
            Integer done = RESTORES.get(tag);
            int n = done == null ? 0 : done;
            if (n >= MAX_RESTORE_PER_SLOT) {
                return;
            }
            RESTORES.put(tag, n + 1);
            boolean ok = KlassPtr.swap(obj, vanilla);
            LOG.warn("[TerminalBane] 类指针还原：{} {} → {}（第 {} 次{}）",
                    tag, actual.getName(), vanilla.getName(), n + 1, ok ? "成功" : "失败");
            GuardEvents.reportThrottled("klassrestore:" + tag,
                    "类指针还原：" + tag + " " + actual.getName() + " → " + vanilla.getName()
                            + (ok ? "（第 " + (n + 1) + " 次）" : "（失败，可能 Unsafe 不可用）"));
        } catch (Throwable ignored) {
        }
    }

    /** 是否为可信来源（原版 / Forge / 我方）——可信来源的类**永不还原**。 */
    private static boolean isTrusted(Class<?> c) {
        String n = c.getName();
        return n.startsWith("net.minecraft") || n.startsWith("net.minecraftforge")
                || n.startsWith("cpw.mods") || n.startsWith("com.mojang")
                || n.startsWith("com.terminalbane");
    }

    /** 服务端：检查在线玩家对象的实际类。 */
    public static void tickServer(MinecraftServer server) {
        try {
            if (!BaneConfig.klassGuard || server == null) {
                return;
            }
            if (++counter % 40 != 0) {
                return;
            }
            SWEEPS.incrementAndGet(); // 【车45DP · 修586】
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                checkStrict("服务端玩家", player, ServerPlayer.class, false);
            }
            // 【修416】永爱 ForeverUtil 里还会换 ServerLevel（ClassUtil.replaceClass(object, ForeverServerLevel.class)）
            try {
                for (net.minecraft.server.level.ServerLevel lv : server.getAllLevels()) {
                    checkStrict("服务端世界", lv, net.minecraft.server.level.ServerLevel.class, false);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 客户端：检查本地玩家 / 本地世界对象的实际类。 */
    public static void tickClient() {
        try {
            if (!BaneConfig.klassGuard) {
                return;
            }
            if (++counter % 20 != 0) {
                return;
            }
            SWEEPS.incrementAndGet(); // 【车45DP · 修586】
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            checkStrict("本地玩家", mc.player, net.minecraft.client.player.LocalPlayer.class, true);
            checkStrict("本地世界", mc.level, net.minecraft.client.multiplayer.ClientLevel.class, true);
            // 【车45DP · 修586】P4 扩面：Minecraft 本体 + Boss 血条（换类即换回＋点名）
            checkStrict("Minecraft本体", mc, net.minecraft.client.Minecraft.class, true);
            try {
                checkStrict("Boss血条", mc.gui == null ? null : mc.gui.getBossOverlay(),
                        net.minecraft.client.gui.components.BossHealthOverlay.class, true);
            } catch (Throwable ignored) {
            }
            // 【修411】以下 4 处 = 永爱 1.1 “Forever 套装”（ForeverUtil 实证）的目标
            // 【车45DP · 修586】GUI 期望类升级：Forge 环境 = ForgeGui（原写原版 Gui 会误报）
            checkStrict("GUI", mc.gui, net.minecraftforge.client.gui.overlay.ForgeGui.class, true);
            checkStrict("关卡渲染器", mc.levelRenderer,
                    net.minecraft.client.renderer.LevelRenderer.class, true);
            checkStrict("游戏渲染器", mc.gameRenderer,
                    net.minecraft.client.renderer.GameRenderer.class, true);
            checkStrict("实体渲染调度器", mc.getEntityRenderDispatcher(),
                    net.minecraft.client.renderer.entity.EntityRenderDispatcher.class, true);
            // 【修416】把永爱的 DeathEntityType 点位也纳入：它会对 EntityType 实例做换类指针
            //   （ClassUtil.replaceClass(entityType, DeathEntityType.class)）⇒ 注册表条目类不再是 EntityType
            try {
                for (net.minecraft.world.entity.EntityType<?> t
                        : net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE) {
                    checkStrict("实体类型", t, net.minecraft.world.entity.EntityType.class, false);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }
}