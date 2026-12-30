package com.terminalbane.core;

/**
 * 【修667 · 2026-11-08】**真人护体在"死亡物品"式处置下的三条纯判据**（无 Minecraft 依赖 ⇒ 可离线跑真值表）。
 *
 * <p>为什么单独抽出来：2026-11-08 00:43 那局，外部模组的 {@code 第三方工具.killPlayer} 依次做了四件
 * **绕过一切方法级闸门**的事（反编译实证）：
 * <ol>
 *   <li>{@code setHealth(0)} / {@code DataItem.setValue(health, 0)} —— 这两条我们拦住了（写血守卫/数据项守卫）；</li>
 *   <li>{@code entity.f_20919_ = 20}（**直写死亡计时**）—— 驱动原版 tickDeath 走完移除；</li>
 *   <li>{@code entity.onRemovedFromWorld()} + {@code ClassUtils.replaceClass(entity, DeathServerPlayer.class)}，
 *       而 {@code DeathServerPlayer.m_6075_()}（baseTick）里**直接写** {@code this.f_146795_ = DISCARDED}
 *       （SRG 行号对齐 javap 实证：{@code m_6075_} = baseTick）—— 绕过 {@code setRemoved} 的 HEAD 闸；</li>
 *   <li>{@code entity.m_20084_(UUID.randomUUID())}（**换 UUID**）—— 之后玩家名单/会话/剑契/缓存全部对不上。</li>
 * </ol>
 *
 * <p>纪律：这里只放**纯布尔判定**，不读配置、不碰实体 —— 配置与实体状态由调用方换算成入参，
 * 这样 {@code tests/test_player_anchor667.py} 能直接断言每一种组合（含反面对照）。
 */
public final class PlayerWardPolicy {

    private PlayerWardPolicy() {
    }

    /**
     * 要不要把死亡计时按回 0。
     *
     * <p>旧写法只在 {@code HolderWard.readActive}（= 金身档 damageMode=0）时按 —— 而这一局是**护盾档**
     * （{@code damageMode=1}），于是 {@code deathTime=20} 直达原版 tickDeath ⇒ 20 tick 后实体被移除
     * ⇒ 只能靠"重生"（用户明确不要那种"复活"）。
     * 死亡免疫判据 {@link HolderWard#deathActive} 本来就是档位无关的，按它来才对齐。
     */
    public static boolean lockDeathTime(boolean readActive, boolean deathActive) {
        return readActive || deathActive;
    }

    /**
     * 要不要把被**直写**进去的移除态清回 null（只改字段，不 new、不换 UUID、不重新加入世界）。
     *
     * @param warded     护体判据（死亡免疫 或 移除闸生效）
     * @param reasonName 当前 {@code removalReason} 的名字（null = 没被置）
     * @param listed     是否仍在玩家名单里（**在** ⇒ 那次"离开世界"没走完，清了才是恢复原状）
     */
    public static boolean clearRemoval(boolean warded, String reasonName, boolean listed) {
        if (!warded || reasonName == null) return false;
        // 真·换维度：原版会自己 unsetRemoved + 重新 add，我们不该插手。
        if ("CHANGED_DIMENSION".equals(reasonName)) return false;
        // 良性卸载：只有"还留在名单里"才说明卸载没走完；真登出必须放行（2026-10-16 卡死事故）。
        if (("UNLOADED_WITH_PLAYER".equals(reasonName) || "UNLOADED_TO_CHUNK".equals(reasonName))
                && !listed) {
            return false;
        }
        return true;
    }

    /**
     * 【修674】**血量被清零之后要不要按回原值。**
     *
     * <p>2026-11-08 23:34 局现象：血量 `20.0 → 0.0`，日志却写着"伤害来源为空"，
     * 紧接着 `CLONE_START` → `RESPAWN_COMMITTED`（新实例诞生，正是用户禁止的"换新"）。
     *
     * <p>为什么现有防线没拦住：`外部模组写血` 守卫挂在 `setHealth` 上，而这一次清零走的不是它
     * （对手的 `ExternalEntity` 在场，每 tick 都在写；而真正致命的那一下绕过守卫）。
     * `PlayerAnchor` 只按住 `deathTime` / `removalReason`，**血量是空门** ——
     * `alive = rawAlive(sp)` 一旦读到 0，后面整段护体直接 return。
     *
     * <p>判据（三条同时成立才按回）：
     * <ol>
     *   <li><b>护体成立</b>：这是"我方在保的人"，不是随便一个玩家；</li>
     *   <li><b>没有真实伤害来源</b>：`getLastDamageSource() == null` ⇒ 不是被打死的（真被打死要认）；</li>
     *   <li><b>上一刻还活着</b>：`lastKnown > 0` ⇒ 是"掉下去"的，不是本来就 0。</li>
     * </ol>
     * 按回的是**原值**（`lastKnown`），不是把血拉满 —— 用户要求过"血只能恢复回原基线"。
     */
    public static boolean restoreHealth(boolean warded, boolean hasRealSource, float lastKnown, float now) {
        if (!warded) return false;
        if (hasRealSource) return false;      // 真被打死的要认
        if (!(lastKnown > 0.0F)) return false; // 本来就 0（或从没记过）⇒ 不动
        if (Float.isNaN(now) || Float.isInfinite(now)) return false;
        // 只在"确实掉到 <=0"时按回；掉了一点但还活着不干预（那属于正常掉血）
        return now <= 0.0F;
    }

    /**
     * 【修669】**客户端：这个死亡/结算界面该不该关掉。**
     *
     * <p>2026-11-08 14:36 局现象：**血量没归零**（写血守卫把 setHealth(0) 拦住了），屏幕上却弹了死亡界面。
     * 原因是三层客户端闸全部要求 protectedRecoveryPending 或 HolderWard.readActive，
     * 而这两个都只在**金身档（damageMode=0）**成立 —— 本局是护盾档（damageMode=1）
     * ⇒ 三层一起静默不跑，最后只剩 DeathRescue 那一句（它还要求 protectedPending）。
     *
     * <p>判据：护体成立且**本地玩家还活着**（血 >0）⇒ 死亡/结算界面不该留在屏幕上；
     * 服务端已确认在恢复窗口内时无条件关（那是明确的一次假死）。
     *
     * <p>【修1112】2026-12-07 13:07 局实证：旧判据 {@code warded && clientAlive} 在**死亡界面出现的
     * 那一刻恒为 false** —— 界面正是 {@code getHealth()<=0 / deathTime>0} 时才被塞进来的，
     * 于是"护体成立"也过不了 {@code clientAlive} 这一关，四层客户端闸（setScreen 闸、DeathRescue、
     * DeathScreenPurge、包闸）全部静默放行，屏幕永久停在死亡界面。
     * 改为：<b>护体成立即关</b>（护体的语义就是"服务端在护着、不会真死"，与客户端血槽无关），
     * 或客户端血量仍为正也关。真死时 {@code warded} 会因 {@code allowDeathProgress(REAL_DEAD)=true}
     * 变 false、{@code clientAlive} 也因血=0 为 false ⇒ 不会误关真死界面。
     */
    public static boolean closeDeathScreen(boolean warded, boolean deathish,
                                           boolean protectedPending, boolean clientAlive) {
        return closeDeathScreen(warded, deathish, protectedPending, clientAlive, false);
    }

    /**
     * 【修1120】**持剑即吞**：连"服务端真死"的界面也不放过。
     *
     * <p>用户 2026-12-07 16:02 明确要求：「把真的死亡界面也吞掉，持剑就是不死」。
     *
     * <p>与修1114 的关系：修1114 用 {@link ServerDeathMark} 把"网络来源的真死包"当成不可覆盖的
     * 权威判死（因为客户端算不出服务端是否真死）。修1120 把这条权威判死降级为**默认值**：
     * 只有"此刻手里确实拿着我方剑"（{@code holdingSword}）时才压过它。
     * 语义区别很关键 ——
     * <ul>
     *   <li>{@code warded}：护体（含魂绑 / 剑契 / 最近持剑 10 秒宽限）⇒ 曾经有剑也算；</li>
     *   <li>{@code holdingSword}：此刻手上/副手/背包里就有剑 ⇒ 用户说的"持剑"。</li>
     * </ul>
     * 用后者做真死界面的唯一否决条件，避免"剑早被清掉、10 秒宽限已过"时还靠旧记录硬吞。
     *
     * <p>关掉 {@code BaneConfig.swallowRealDeath} 即恢复修1114 行为（真死界面必须出现）。
     */
    public static boolean closeDeathScreen(boolean warded, boolean deathish,
                                           boolean protectedPending, boolean clientAlive,
                                           boolean holdingSword) {
        if (!deathish) return false;
        // 【修1120】持剑 ⇒ 连真死界面一起吞（用户指令优先于修1114 的"真死必须可见"）。
        if (holdingSword) return true;
        // 【修1142 · v59】金身档 + 持剑 ⇒ 连真死界面一起吞（有剑才有金身）。
        //   v58 修1139 曾不要求持剑；v59 按用户"有剑才有金身档"加回 holdingSword。
        //   合法出口：总防御关 / safeMode / labMode（DefensePolicy.enabled 内含后两者）。
        if (com.terminalbane.core.BaneConfig.goldenNoDeath
                && com.terminalbane.core.DefenseSeal.damageMode() == 0
                && holdingSword
                && com.terminalbane.core.DefensePolicy.enabled()) {
            return true;
        }
        // 【修1114】服务端已下发真死包（CombatKill，网络来源）⇒ 任何界面都不要再关。
        //   「护体」只是客户端算出来的，不能压过服务端权威判死：联机时本机没有服务端会话
        //   （phase=OFFLINE）、单机时 LocalPlayer 也不算 ServerPlayer ⇒ warded 恒可能为 true，
        //   旧实现会把真死界面当假死关掉 ⇒ 没有重生入口。标记由重生包清除。
        if (ServerDeathMark.active()) return false;
        if (protectedPending) return true;
        return warded || clientAlive;
    }

    /**
     * 【修668】**要不要先把"类指针"换回原版 {@code ServerPlayer}。**
     *
     * <p>2026-11-08 12:35 局实证：对手模组把玩家类换成 {@code DeathServerPlayer}，而那个类是
     * {@code ServerPlayer} 的**子类**，它**覆写**了
     * {@code getHealth()=0}、{@code isRemoved()=true}、{@code isAlive()=false}、{@code isDeadOrDying()=true}、
     * {@code setHealth(x)→super.setHealth(0)}、{@code baseTick()→直写 removalReason=DISCARDED 再递归 killPlayer}。
     *
     * <p>★这是全链路的关键：我们所有读取锚定/写回都是注入在 **父类** {@code LivingEntity/Entity} 的方法头上的★，
     * 子类覆写**不调 super** ⇒ 那些注入**一行都不会执行**。于是：
     * {@code 写血守卫拦住了 → 但 setHealth 仍把它写成 0}、{@code 血看着是 0 → isDeadOrDying 恒真 →
     * 恢复判据 recoverProtectedPlayer 判"救不回来"→ markRealDeath → 放行原版死亡链 → 克隆重生}。
     * 所以**任何判据之前都要先换类**，否则后面看到的每个数都是它编的。
     */
    public static boolean restoreClass(boolean warded, boolean vanillaClass) {
        return warded && !vanillaClass;
    }

    /**
     * 【修668】保护恢复到底成没成功——**只看真实血槽，不看被覆写的 {@code getHealth()}**。
     *
     * <p>旧实现用 {@code player.getHealth() > 0 && !player.isDeadOrDying()} 当成功判据，而这两个方法在
     * {@code DeathServerPlayer} 下分别恒为 0 / 恒真 ⇒ 恢复永远"失败" ⇒ 直接进 REAL_DEAD。
     */
    public static boolean recoveryOk(float rawHealth, boolean removed) {
        return !removed && rawHealth > 0.0F && !Float.isNaN(rawHealth) && !Float.isInfinite(rawHealth);
    }

    /**
     * 要不要驳回这次 {@code setUUID}。
     *
     * <p>{@code 第三方工具.killPlayer} 会 {@code entity.setUUID(UUID.randomUUID())}。换掉之后：
     * 玩家名单按旧 UUID 找不到它、生命周期会话对不上、剑契/持剑缓存全部失效 —— 后续每一次判据都"看不见"它，
     * 表现为"带着剑照样死"。UUID 一旦被换，唯一能做的就是**当场驳回**（我们已经拿不到旧 UUID 去还原）。
     */
    public static boolean rejectUuidChange(boolean warded, boolean sameUuid) {
        return warded && !sameUuid;
    }
}
