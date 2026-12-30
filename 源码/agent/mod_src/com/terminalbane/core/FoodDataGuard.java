package com.terminalbane.core;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.food.FoodData;

/**
 * 【修689】<b>饥饿/饱和度写守卫</b>的判定与记账（纯逻辑 + 归属表）。
 *
 * <h2>为什么需要它（反编译实证，docs/74 §5）</h2>
 * 对手模组的 {@code killPlayer} 第 ⑪⑫ 步直接写：
 * <pre>
 *   entity.getFoodData().setFoodLevel(0);
 *   entity.getFoodData().setSaturation(0.0F);
 * </pre>
 * 而 {@code FoodData} 是独立对象，我们的"同步数据守卫"（只管 {@code SynchedEntityData}）看不见它；
 * 现在唯一的兜底是 {@code BaneGuard} 里每 tick 的"免饥饿"，而它排在
 * {@code if (!holding(player)) return;} **之后** ⇒ 剑被夺走/背包被换时正好不跑。
 *
 * <h2>判据</h2>
 * <ol>
 *   <li>写入者是第三方（{@code BaneModRegistry.fromThirdParty}，在 mixin 里判）；</li>
 *   <li>这个 {@code FoodData} 的主人是我方在线玩家（归属表在每 tick 维护）；</li>
 *   <li>主人处于护体状态（持剑 或 <b>魂绑</b>；见修685/修688）；</li>
 *   <li><b>下调</b>才拦（抬高/持平放行 —— 吃饭、回血不受影响）。</li>
 * </ol>
 *
 * <p>我方自己的写入（免饥饿/复活同步）走 {@link Reentry}，不受影响。</p>
 */
public final class FoodDataGuard {

    /** FoodData → 主人（弱引用；换实例/换世界自动失效）。 */
    private static final Map<FoodData, WeakReference<ServerPlayer>> OWNERS =
            Collections.synchronizedMap(new WeakHashMap<FoodData, WeakReference<ServerPlayer>>());

    private static volatile long blocked;

    private FoodDataGuard() {
    }

    /** 每 tick 登记归属（由 {@code BaneGuard} 在持有早退**之前**调用）。 */
    public static void bind(ServerPlayer player) {
        try {
            if (player == null) {
                return;
            }
            FoodData data = player.getFoodData();
            if (data == null) {
                return;
            }
            WeakReference<ServerPlayer> current = OWNERS.get(data);
            if (current != null && current.get() == player) {
                return;
            }
            OWNERS.put(data, new WeakReference<ServerPlayer>(player));
        } catch (Throwable t) {
            SilentWatch.note("FoodDataGuard.bind", t);
        }
    }

    /** 反查主人（拿不到 ⇒ null，一律放行）。 */
    public static ServerPlayer ownerOf(FoodData data) {
        try {
            if (data == null) {
                return null;
            }
            WeakReference<ServerPlayer> ref = OWNERS.get(data);
            return ref == null ? null : ref.get();
        } catch (Throwable t) {
            SilentWatch.note("FoodDataGuard.ownerOf", t);
            return null;
        }
    }

    /** 护体判据：持剑 **或** 魂绑（剑被夺走时后者仍成立）。 */
    public static boolean warded(ServerPlayer player) {
        try {
            return player != null
                    && (BaneGuard.holding(player) || SwordSoulbound.isBound(player.getUUID()));
        } catch (Throwable t) {
            SilentWatch.note("FoodDataGuard.warded", t);
            return false;
        }
    }

    /** 拦下之后的统一记账（10 秒节流）。 */
    public static void noteBlocked(ServerPlayer owner, String what, Object current, Object next) {
        blocked++;
        GuardEvents.reportThrottled("foodguard689:" + owner.getUUID(),
                "【修689 饥饿写守卫】第三方下调" + what + " ⇒ 已拒绝｜"
                        + current + " → " + next + "（魂绑/持剑期间饥饿恒满；累计 " + blocked + " 次）");
    }

    /** 自证行片段。 */
    public static String line() {
        return "饥饿守卫=拦" + blocked;
    }
}
