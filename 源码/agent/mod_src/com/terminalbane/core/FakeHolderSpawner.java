package com.terminalbane.core;

import com.terminalbane.entity.FakeHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AW · 2026-10-11】**真·假玩家**（无人操作的 `ServerPlayer`），专供"测试剑的防御"。
 *
 * <p><b>为什么要"真玩家"**：我们整套护体/防御逻辑都是以 **`Player`** 为键的
 * （`HolderWard.active` → `BaneGuard.protectedNow(p)`、`LivingWardMixin`、写血守卫、玩家传送闸、
 * 致命命令按目标拦截……）。用"玩家外形的怪"是测不出这些的 ✗ —— 所以改用 Forge 的
 * {@code FakePlayer}（**它就是 {@code ServerPlayer} 子类**，无人操作、无连接、可被攻击/可持物）。
 *
 * <p>生成时：① 名字 {@code 假·<你的名字>-N}（每次唯一，避免同 UUID 冲突）；
 * ② **手里拿着我方剑**（这样它会自动进入"持剑金身"判定 ⇒ 正好用来测防御）；
 * ③ 血量/无敌按配置；④ 加进所在维度（会被 tick、会被打）。
 *
 * <p>注意：它**不在玩家列表里**，所以**客户端看不见它**（没有联机追踪包）——测防御（服务端语义）
 * 完全够用；想要"能看见"的诱饵请用旧按钮（玩家外观的实体）。
 */
public final class FakeHolderSpawner {

    /** 已生成的假玩家（用来"全部移除"）。 */
    private static final com.terminalbane.core.CanonicalMap<ServerPlayer> SPAWNED = new com.terminalbane.core.CanonicalMap<ServerPlayer>();

    /**
     * 【修1028 · P3】登记时的**身份快照**（把 {@link Identity#same} 的三取二真正接上线）。
     *
     * <p>动机：2026-11-29 审查指出 `Identity.same` 全仓 0 调用点——"三取二"只是纸面能力。
     * 这里在 spawn/裸靶登记时存一份 (entityId, entityUUID, profileUUID)；
     * 当三张登记表都因换类/换 UUID/被掏空而 miss 时，用"任意两条同时命中"做最后一道结构性认人，
     * 比"名字推导 UUID"更抗伪造（对手要同时伪造 id+uuid 或 id+档案才行）。
     */
    private static final java.util.Map<UUID, RegKey> KEYS = new ConcurrentHashMap<UUID, RegKey>();

    /** 【修1028】身份快照 + 种类（1=裸靶 2=持剑/诱饵假人，与 registeredKind 同口径）。 */
    private static final class RegKey {
        final int kind;
        final Identity.Key key;

        RegKey(int kind, Identity.Key key) {
            this.kind = kind;
            this.key = key;
        }
    }

    /** 【修1028】登记身份快照（spawn/裸靶登记处调用；失败只记账，不影响生成本身）。 */
    private static void rememberKey(ServerPlayer sp, int kind) {
        try {
            if (sp == null) {
                return;
            }
            Identity.Key k = Identity.of(sp);
            if (k != null) {
                KEYS.put(sp.getUUID(), new RegKey(kind, k));
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.rememberKey", t);
        }
    }

    /** 【修1028】清理身份快照（与三表同生命周期）。 */
    private static void forgetKey(UUID id) {
        try {
            if (id != null) {
                KEYS.remove(id);
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.forgetKey", t);
        }
    }

    /** 【修1028】三取二认人兜底（表全 miss 时用；返回 0=不是自家）。 */
    private static int kindByRegisteredKey(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null || KEYS.isEmpty()) {
                return 0;
            }
            for (RegKey rk : KEYS.values()) {
                if (rk != null && rk.key != null && Identity.same(e, rk.key)) {
                    return rk.kind;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.kindByRegisteredKey", t);
        }
        return 0;
    }

    /** 【修844】裸装（无防御）假玩家：不吃神躯/免死，用来测"放剑才有防御"。 */
    private static final java.util.Set<UUID> BARE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /**
     * 【修864】裸靶子实体表：**独立于 SPAWNED**。
     *
     * <p>为什么要独立：`isOurs()` 除了查表还有一层"结构性指纹"（名字前缀 + UUID 推导），
     * 所以只要名字还叫 `fakeHolderName + ...`，裸靶子就会被认成"我方假玩家"，
     * 全模组 37 处保护判据（伤害/死亡/移除/读取/范围斩）**每一处都要单独放行** —— 漏一处就杀不死。
     *
     * <p>改成：裸靶子用**另一套名字前缀**（`裸靶子-`）+ 独立表 ⇒ `isOurs()` 对它返回 false，
     * 所有保护判据一次性全部不认它。它就是一个"名字带标记的普通实体"。
     */
    private static final java.util.Map<UUID, ServerPlayer> BARE_ENTITIES =
            new java.util.concurrent.ConcurrentHashMap<UUID, ServerPlayer>();
    /** 裸靶子的名字前缀（不含 fakeHolderName，故意让结构性指纹不命中）。 */
    public static final String BARE_NAME_PREFIX = "裸靶子-";
    /** 【2026-10-21】玩家外观的实体假人（FakeHolder）也要纳入「移除全部假玩家」。 */
    private static final com.terminalbane.core.CanonicalMap<FakeHolder> SPAWNED_VISUAL = new com.terminalbane.core.CanonicalMap<FakeHolder>();
    public static final AtomicLong SPAWN_COUNT = new AtomicLong();

    /** 【修663】"正在按用户指令移除假玩家"放行标记：否则会被我们自己的神躯/移除闸挡住
     *  （{@code HolderWardEntityMixin#wardDiscard/wardRemove} 对 ward 实体是取消的）。 */
    private static final ThreadLocal<Integer> REMOVING = ThreadLocal.withInitial(() -> Integer.valueOf(0));

    public static boolean removing() {
        return REMOVING.get().intValue() > 0;
    }

    static void enterRemoving() {
        REMOVING.set(Integer.valueOf(REMOVING.get().intValue() + 1));
    }

    static void exitRemoving() {
        int next = REMOVING.get().intValue() - 1;
        if (next <= 0) REMOVING.remove();
        else REMOVING.set(Integer.valueOf(next));
    }

    /**
     * 【修663】**这是我们生成的假玩家吗**（结构性判据）。
     *
     * <p>为什么不能用"手里有没有我方剑"：剑会被对手换掉/收走（2026-11-04 局 {@code 假剑占位=43}），
     * 一旦剑没了，护体判据会静默失效 —— 假玩家就变成"看着无敌、其实裸奔"。
     * 口径是**在册 UUID**（不是实例同一性）：单人存档里客户端拿到的是一份 {@code RemotePlayer} 副本，
     * 实例不同、UUID 相同 —— 只认实例会让客户端那份"没有神躯"，血条/死亡演出照旧抖。
     * 代价：第三方若复用我们假玩家的 UUID 就能白嫖神躯 ⇒ 由 UUID 冒名守卫在别处兜。
     */
    /** 【修844】是否裸装（无防御）假玩家。 */
    /**
     * 【修1013】背包里"像剑但不是我们的剑"的物品 id（最多 2 个）。
     *
     * <p>为什么加：11-29 10:37 局用户给假人背包放了**外部模组**武器，
     * 以为会激活"带剑金身"，结果护体没开、假人被打没。判据本身是对的（只认 `terminalbane:bane_sword`，
     * 否则对手送一把刀就能给假人上神躯），但日志里当时只有一条 `hasSword=false`，看不出"为什么没剑"。
     */
    private static String foreignSwords(net.minecraft.server.level.ServerPlayer fp) {
        try {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < fp.getInventory().items.size() && sb.length() < 80; i++) {
                net.minecraft.world.item.ItemStack st = fp.getInventory().items.get(i);
                if (st == null || st.isEmpty()) {
                    continue;
                }
                net.minecraft.resources.ResourceLocation k =
                        net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem());
                if (k == null || "terminalbane".equals(k.getNamespace())) {
                    continue;
                }
                if (st.getItem() instanceof net.minecraft.world.item.SwordItem
                        || k.getPath().contains("sword") || k.getPath().contains("blade")) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(k).append("@").append(i);
                }
            }
            return sb.length() == 0 ? "无" : sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.foreignSwords", t);
            return "?";
        }
    }

    /**
     * 【修1016】按**登记表**认人（不看类）：1=裸靶 2=持剑/诱饵假人 0=不是我方。
     * UUID（含档案 UUID）与数字 id 任一命中即可——对手换 klass/换 UUID 都改不掉 id。
     */
    public static int registeredKind(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null) {
                return 0;
            }
            UUID u = e.getUUID();
            int id = e.getId();
            if (u != null && BARE_ENTITIES.containsKey(u)) {
                return 1;
            }
            if (u != null && SPAWNED.containsKey(u)) {
                return 2;
            }
            if (u != null && e instanceof net.minecraft.world.entity.player.Player p
                    && p.getGameProfile() != null && p.getGameProfile().getId() != null) {
                UUID pid = p.getGameProfile().getId();
                if (BARE_ENTITIES.containsKey(pid)) {
                    return 1;
                }
                if (SPAWNED.containsKey(pid)) {
                    return 2;
                }
            }
            for (net.minecraft.server.level.ServerPlayer sp : BARE_ENTITIES.values()) {
                if (sp != null && sp.getId() == id) {
                    return 1;
                }
            }
            for (net.minecraft.server.level.ServerPlayer sp : SPAWNED.values()) {
                if (sp != null && sp.getId() == id) {
                    return 2;
                }
            }
            // 【修1028】最后一道：登记时的身份快照（三取二）——表被掏空/换 UUID 时仍能认人。
            int byKey = kindByRegisteredKey(e);
            if (byKey != 0) {
                return byKey;
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.registeredKind", t);
        }
        return 0;
    }

    public static boolean isBare(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null) {
                return false;
            }
            if (BARE.contains(e.getUUID()) || BARE_ENTITIES.containsKey(e.getUUID())) {
                return true;
            }
            // 【修1015】按数字 id 再兜一次：对手换过 UUID（11-29 裸靶 entity uuid 与档案 uuid 分叉）
            //   时，UUID 查不到但 id 还是同一个实例。
            for (java.util.Map.Entry<java.util.UUID, net.minecraft.server.level.ServerPlayer> en
                    : BARE_ENTITIES.entrySet()) {
                net.minecraft.server.level.ServerPlayer sp = en.getValue();
                if (sp != null && sp.getId() == e.getId()) {
                    return true;
                }
            }
            // 名字兜底（注册表被对手掏空时也能认出来）
            String nm = fakeHolderNameOf(e);
            return nm != null && nm.startsWith(BARE_NAME_PREFIX);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修893 · 审查】★安全口径的裸靶子判定★
     * <p>{@link #isBare} 的最后一条是**名字前缀兜底**，而离线服里任何人都能把自己起名叫
     * {@code 裸靶子-xxx}。名字一旦被当真，就会：`isRealPlayer`=false、`[修343-W12]` 真玩家保护跳过、
     * `CombatPolicy` 的 Player 闸门跳过、`HolderWard/FakeHolderWard` 四层护体全跳过 ⇒ <b>真人被当成测试靶</b>。
     * <p>所以凡是"放宽攻击/关掉护体"的判据必须用这条：**必须是我方登记过的 UUID，或我家 {@link OwnedFakePlayer} 实例**
     * （名字只当二次确认）。纯名字命中且不是我家类的，按真人处理并留一条 `[修893 疑似冒名]`。
     */
    public static boolean isBareStrict(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null) {
                return false;
            }
            UUID id = e.getUUID();
            boolean registered = id != null && (BARE.contains(id) || BARE_ENTITIES.containsKey(id));
            if (!registered) {
                // 【修1015】UUID 被换过时按数字 id 认人（同一个实例，id 不会变）
                for (java.util.Map.Entry<UUID, ServerPlayer> en : BARE_ENTITIES.entrySet()) {
                    ServerPlayer sp = en.getValue();
                    if (sp != null && sp.getId() == e.getId()) {
                        registered = true;
                        break;
                    }
                }
            }
            boolean ownInstance = OwnedFakePlayer.isOwnInstance(e);
            boolean bare = isBare(e);
            if (bare && (registered || ownInstance)) {
                return true;
            }
            if (bare) {
                // 名字像自家靶子、但既没登记也不是我家类 ⇒ 疑似冒名（真人用这个名字就能白嫖豁免）
                // ⚠ 只在**服务端**报：客户端那份是 RemotePlayer，天然不是 OwnedFakePlayer、
                //   也不在服务端登记表里 ⇒ 在客户端报会把自己家的靶子刷成"疑似冒名"，纯噪声。
                boolean clientSide = false;
                try {
                    clientSide = e.level() != null && e.level().isClientSide();
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                if (clientSide) {
                    return false;
                }
                try {
                    com.terminalbane.core.GuardEvents.reportThrottled("bareSpoof893:" + id,
                            "[修893 疑似冒名] 名字像裸靶子但不是自家实例、也不在登记表 ⇒ 按真人处理｜"
                                    + "name=" + e.getName().getString()
                                    + "｜class=" + e.getClass().getName()
                                    + "｜registered=" + registered);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1016】所有登记在册的我方假人（裸靶 + 持剑/诱饵，按 id 去重）。 */
    public static java.util.List<net.minecraft.server.level.ServerPlayer> allRegistered() {
        java.util.Map<Integer, net.minecraft.server.level.ServerPlayer> byId =
                new java.util.LinkedHashMap<Integer, net.minecraft.server.level.ServerPlayer>();
        try {
            for (net.minecraft.server.level.ServerPlayer sp : BARE_ENTITIES.values()) {
                if (sp != null) {
                    byId.put(Integer.valueOf(sp.getId()), sp);
                }
            }
            for (net.minecraft.server.level.ServerPlayer sp : SPAWNED.values()) {
                if (sp != null) {
                    byId.put(Integer.valueOf(sp.getId()), sp);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.allRegistered", t);
        }
        return new java.util.ArrayList<net.minecraft.server.level.ServerPlayer>(byId.values());
    }

    /** tick 快判：判断是否需要锚定时不复制整份裸靶列表。 */
    static boolean hasAnchorTargets() {
        return !noneSpawned() || !BARE_ENTITIES.isEmpty();
    }

    /** 【修864】列出所有裸靶子（给 /tbk fake info 用）。 */
    public static java.util.List<ServerPlayer> bareAll() {
        return new java.util.ArrayList<ServerPlayer>(BARE_ENTITIES.values());
    }

    /**
     * 【修869】周期清理：把已经从世界消失的裸靶子从表里摘掉。
     *
     * <p>为什么需要：`FakeHolderDeathGuard` 只处理 `LivingDeathEvent`，
     * 如果靶子是被 `/kill`、区块卸载、或对手抹除的，表里会留一个死引用直到下次 clear。
     */
    public static int purgeBareGone() {
        int n = 0;
        try {
            java.util.Iterator<java.util.Map.Entry<UUID, ServerPlayer>> it = BARE_ENTITIES.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<UUID, ServerPlayer> en = it.next();
                ServerPlayer sp = en.getValue();
                // 【修894】原来是 `sp.isRemoved()` 就摘登记 ⇒ 尸体还在玩家列表里时先把身份摘了，
                //   后面所有"这是自家靶子"的判据全部失效（被当真人放过 / 报"疑似冒名"）。
                //   现在改成：**真的没有任何表再引用它**才摘。
                if (sp == null || (sp.isRemoved() && !stillReferenced(sp))) {
                    it.remove();
                    BARE.remove(en.getKey());
                    forgetKey(en.getKey());   // 【修1028】身份快照同生命周期
                    n++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.purgeBareGone", t);
        }
        return n;
    }

    /**
     * 【修894】把某个裸靶子从登记表里摘掉（死亡/被清时调）。
     * <p>注意：**不要**在"尸体还挂在玩家列表里"的时候摘——摘了之后 {@link #isBareStrict} 就认不出它是自家靶子，
     * 逐出/清理会把它当真人放过（17:25 那局 `/forge entity list` 里那只就是这么留下的）。
     */
    public static void forgetBare(UUID id) {
        try {
            if (id == null) {
                return;
            }
            BARE.remove(id);
            BARE_ENTITIES.remove(id);
            forgetKey(id);   // 【修1028】身份快照同生命周期
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.forgetBare", t);
        }
    }

    /** 【修894】这个裸靶子是否还被玩家列表/实体段引用（= 尸体没清干净）。 */
    public static boolean stillReferenced(net.minecraft.server.level.ServerPlayer sp) {
        try {
            if (sp == null) {
                return false;
            }
            net.minecraft.server.MinecraftServer srv = sp.getServer();
            if (srv != null && srv.getPlayerList().getPlayer(sp.getUUID()) == sp) {
                return true;
            }
            if (sp.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                return sl.getEntity(sp.getId()) == sp;
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.stillReferenced", t);
        }
        return false;
    }

    /** 【修864】清掉所有裸靶子（给 /tbk fake clear 用）。 */
    public static int clearBare() {
        int n = 0;
        for (ServerPlayer sp : bareAll()) {
            try {
                sp.discard();
                n++;
            } catch (Throwable ignored) {
                /* 允许：单个失败不影响其它 */
            }
            BARE.remove(sp.getUUID());
            BARE_ENTITIES.remove(sp.getUUID());
            forgetKey(sp.getUUID());   // 【修1028】身份快照同生命周期
        }
        return n;
    }

    public static boolean isOurs(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null) {
                return false;
            }
            // 【修961】结构性身份：OwnedFakePlayer 实例永远是我方裸靶，不能依赖 SPAWNED/BARE 表
            //   （登录早期表还没填时，restoreClassIfNeeded 会把裸靶换回 ServerPlayer ⇒ 之后 isOurs=false，
            //    右键开不了背包、空手打不中、剑攻击被拒）。
            if (com.terminalbane.core.OwnedFakePlayer.isOwnInstance(e)) {
                return true;
            }
            // 【修969】★裸靶登记表也算自己人★
            //   实机（11-27 16:17 局）：`[修879 裸靶子诊断] isOurs=false 但 isBare=true` ⇒ 右键开不了背包。
            //   根因：对手用 detach（DISCARDED）把我方裸靶移了一次，修966 加的"移除即注销身份"把它从
            //   OwnedFakePlayer.INSTANCES 删掉，而 SPAWNED 表里没它的名字 ⇒ 两个判据同时为假。
            //   裸靶身份以 BARE 登记表为准（那张表只在真正 spawn/清理时动）。
            // 【修974】★实体自带的签名印章**优先于任何表**★
            //   对手 detach/清表/触发弱引用回收之后，SPAWNED/BARE 都可能失配（11-27 假人开不了背包就是这么来的）。
            //   印章写在实体 NBT 里、带本进程随机盐 ⇒ 表全丢也认得出；客户端读不到 ⇒ false，继续走旧判据。
            if (com.terminalbane.core.IdentityStamp.stamped(e)) {
                return true;
            }
            if (isBareStrict(e)) {
                return true;
            }
            // 【修1028】三取二兜底（Identity.same 真实调用点）：id/entityUUID/profileUUID 任一两条对上
            if (kindByRegisteredKey(e) != 0) {
                return true;
            }
            UUID id;
            try {
                id = e.getUUID();
            } catch (Throwable t) {
                return false;
            }
            if (id == null) {
                return false;
            }
            if (SPAWNED.containsKey(id) || SPAWNED_VISUAL.containsKey(id)) {
                return true;
            }
            // 【修663b】★不能只认注册表★：2026-11-05 局自证 `假玩家神躯=巡0`，注册表在运行期是空的
            //   （对手换了 SafeInventory / 类指针那套壳）⇒ 护体判据跟着静默失效。
            //   这里再用**结构性指纹**认一遍：名字 = fakeHolderName + 拥有者名 + "-N"，
            //   UUID = nameUUIDFromBytes("terminalbane-fakeholder-" + 名字)。对手要冒充就得连 UUID 一起对上。
            String nm = fakeHolderNameOf(e);
            if (nm == null) {
                return false;
            }
            String prefix = BaneConfig.fakeHolderName == null ? "" : BaneConfig.fakeHolderName;
            if (prefix.isEmpty() || !nm.startsWith(prefix)) {
                return false;
            }
            UUID expect = UUID.nameUUIDFromBytes(
                    ("terminalbane-fakeholder-" + nm).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (!expect.equals(id)) {
                return false;
            }
            // 认出来了 ⇒ 回填缓存（下次走快路径）；填不进去也不影响本次判定。
            try {
                if (e instanceof ServerPlayer sp) {
                    SPAWNED.putIfAbsent(id, sp);
                    ProtectedTargets.add(id);
                }
            } catch (Throwable ignored) {
                /* 允许：回填失败只是少了缓存，判定已经成功 */
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修827】生成一个**出场没有任何防御**的假玩家（用于测试"放剑 → 才有防御"）。
     *
     * <p>与普通生成的差别：
     * <ul>
     *   <li>**不手持剑**（⇒ 不满足"手上持剑"的金身判据）；</li>
     *   <li>**强制非无敌**（`setInvulnerable(false)`，不看配置）；</li>
     *   <li>**不 armProtection()**（不套神躯那套读取/移除加固）；</li>
     *   <li>**清空背包与护甲**（开局裸装）；</li>
     *   <li>**生存模式**（`GameType.SURVIVAL`）。</li>
     * </ul>
     *
     * <p>然后把剑放进他的背包（任意格）⇒ {@link FakeHolderSwordWard} 判"背包带剑" ⇒ 才会开始有护体。
     *
     * @return 生成的假玩家；失败返回 null
     */
    public static OwnedFakePlayer spawnBare(net.minecraft.server.level.ServerPlayer owner) {
        // 【修1043】新裸靶 ⇒ PlayerAnchor 立即复核一次（它已降频到每 2 tick）
        try {
            PlayerAnchor.requestNow("spawnBare");
        } catch (Throwable ignored) {
            /* 允许：请求失败不影响生成 */
        }
        try {
            if (owner == null || owner.serverLevel() == null) {
                return null;
            }
            if (!owner.getServer().isSameThread()) {
                throw new IllegalStateException("fake player spawn must run on server thread");
            }
            ServerLevel lv = owner.serverLevel();
            long n = SPAWN_COUNT.incrementAndGet();
            // 【修864】名字用独立前缀（不带 fakeHolderName）⇒ isOurs 的结构性指纹不命中
            String nm = BARE_NAME_PREFIX + owner.getGameProfile().getName() + "-" + n;
            // 【修884】★裸靶子必须用随机 UUID★
            //   原来用 nameUUIDFromBytes("terminalbane-bareholder-" + nm)：名字里的计数每局从 1 开始
            //   ⇒ 每次生成的靶子 UUID 完全一样 ⇒ SwordEntry.claim 的去重表（静态、跨局保留）认为
            //   "这个目标刚打过" ⇒ 静默 return true 消费攻击 ⇒ 表现就是"打不中、不掉血"。
            java.util.UUID id = java.util.UUID.randomUUID();
            com.mojang.authlib.GameProfile profile = new com.mojang.authlib.GameProfile(id, nm);
            OwnedFakePlayer fp = new OwnedFakePlayer(lv, profile);
            if (fp == null) {
                return null;
            }
            EntityIdentityGuard.track(fp, "裸装假玩家");
            fp.moveTo(owner.getX() + 1.5D, owner.getY(), owner.getZ(), owner.getYRot(), 0.0F);
            // 生存模式 + 非无敌 + 裸装
            try {
                fp.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            } catch (Throwable ignored) {
                /* 允许：模式设置失败不影响生成 */
            }
            try {
                fp.setInvulnerable(false);
            } catch (Throwable ignored) {
                /* 允许：同上 */
            }
            try {
                fp.getInventory().clearContent();
            } catch (Throwable ignored) {
                /* 允许：同上 */
            }
            try {
                fp.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                        net.minecraft.world.item.ItemStack.EMPTY);
                fp.setItemInHand(net.minecraft.world.InteractionHand.OFF_HAND,
                        net.minecraft.world.item.ItemStack.EMPTY);
            } catch (Throwable ignored) {
                /* 允许：同上 */
            }
            try {
                fp.setCustomName(net.minecraft.network.chat.Component.literal("§8" + nm + "（无防御）"));
                fp.setCustomNameVisible(true);
            } catch (Throwable ignored) {
                /* 允许：同上 */
            }
            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance hp = fp.getAttribute(
                        net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (hp != null) {
                    hp.setBaseValue(Math.min(20.0D, (double) BaneConfig.fakeHolderHealth));
                }
                fp.setHealth((float) Math.min(20.0F, (float) BaneConfig.fakeHolderHealth));
            } catch (Throwable ignored) {
                /* 允许：同上 */
            }
            // ★注意：这里**不调用** armProtection() / FakeHolderDataGuard.bind()，
            //   所以出场没有任何读取层/移除层的加固。
            //
            // 【修871】★第二处漏改★：这里**绝对不能**写 SPAWNED。
            //   写进去 ⇒ isOurs() 返回 true ⇒ 全模组 37 处保护判据（伤害/死亡/移除/读取/范围斩）
            //   全部原地复活 ⇒ 表现就是"裸靶子不掉血、打不死"。
            //   修864 只改了 spawnBare 里的一处，这一处漏了。
            BARE_ENTITIES.put(fp.getUUID(), fp);
            rememberKey(fp, 1);   // 【修1028】身份快照（三取二兜底）
            // 【修1015】档案 UUID 也登记：裸靶的 entity uuid 与 profile uuid 会分叉（修947 实测），
            //   只记一个 ⇒ 对手换 UUID 后我们就"不认识自己人"，护体当场失效（10:55 假人被打死就是这么发生的）。
            try {
                java.util.UUID pid = fp.getGameProfile() == null ? null : fp.getGameProfile().getId();
                if (pid != null && !pid.equals(fp.getUUID())) {
                    BARE.add(pid);
                    BARE_ENTITIES.put(pid, fp);
                    com.terminalbane.core.Identity.alias(fp.getUUID(), pid);
                }
            } catch (Throwable t) {
                SilentWatch.note("FakeHolderSpawner.dualUuid", t);
            }
            // 【修879】★生成时把这些判据的实时值全打出来★
            //   已经修了 5 轮都杀不死，说明我猜的拦截点不对。让数据说话：
            //   用户一打，日志里对照这些值就知道卡在哪一条。
            try {
                com.terminalbane.core.GuardEvents.reportThrottled("bareDiag:" + fp.getUUID(),
                        "[修879 裸靶子诊断] 名字=" + fp.getName().getString()
                                + "｜isOurs=" + isOurs(fp)
                                + "｜isBare=" + isBare(fp)
                                + "｜wardedNow=" + com.terminalbane.core.HolderWard.wardedNow(fp)
                                + "｜FakeHolderWard.active=" + com.terminalbane.core.FakeHolderWard.active(fp)
                                + "｜protectedNow=" + com.terminalbane.core.BaneGuard.protectedNow(fp)
                                + "｜SovereigntySeal=" + com.terminalbane.core.SovereigntySeal.protects(fp)
                                + "｜hasSword=" + com.terminalbane.core.FakeHolderSwordWard.hasSword(fp)
                                + "｜foreignSword=" + foreignSwords(fp)
                                + "｜invulnerable=" + fp.isInvulnerable()
                                + "｜在玩家列表=" + (owner.getServer() != null
                                        && owner.getServer().getPlayerList().getPlayer(fp.getUUID()) != null));
                ActionLedger.record("修879 裸靶子诊断",
                        "名字=" + fp.getName().getString()
                                + " isOurs=" + isOurs(fp) + " isBare=" + isBare(fp));
            } catch (Throwable t879) {
                SilentWatch.note("FakeHolderSpawner.diag879", t879);
            }
            // 【修880】★裸靶子强制同步到客户端★
            //   原来跟随 fakeHolderVisible：关着的话只 addFreshEntity（仅服务端有），
            //   **客户端根本没有这个实体** ⇒ 准心命中判定永远对不上 ⇒ 表现就是"打不中"。
            //   实测证据：所有保护判据都为 false（isOurs/isBare/protectedNow/invulnerable 全放行），
            //   但日志里**一条攻击记录都没有** ⇒ 攻击事件压根没触发。
            boolean visible = false;
            try {
                visible = joinPlayerList(owner, fp);
            } catch (Throwable ignored) {
                /* 允许：入列表失败退回隐形 */
            }
            // 【修897】★只进玩家列表还不够★：客户端的可见性来自**区块追踪**，而追踪只跟踪
            //   "在服务端实体表里"的实体。19:49 那局实测：`placeNewPlayer` 成功、`加入了游戏` 也打了，
            //   但客户端 `[修682 实体数]` 一直是 1、`[修892 左键诊断]` 全程 MISS ⇒ 靶子根本没到客户端。
            //   这里补一步幂等落表（已在表里就返回 false，不做任何事）。
            try {
                if (lv.getEntity(fp.getId()) != fp) {
                    lv.addFreshEntity(fp);
                }
            } catch (Throwable ignored) {
                /* 允许：落表失败仍按老路走 */
            }
            // 【修901】★绕过区块追踪，直接把"有人进来了"发给所有真人客户端★
            //   实测（21:58 那局）：服务端 `logged in / 加入了游戏 / updatePlayerStatus(true)` 全有，
            //   客户端 `[修682 实体数]` 仍恒为 1、左键全程 MISS ⇒ 客户端根本没收到 AddPlayer。
            //   `placeNewPlayer(EmbeddedChannel, fp)` 只把实体塞进玩家列表/实体表，
            //   真正开始"被追踪"要等 ChunkMap 的 ticking 回调，而假玩家没有真实连接/区块票。
            //   这里直接补发 PlayerInfo + AddPlayer（客户端重复收会先摘同 id 再建，幂等）。
            try {
                int sent = 0;
                for (net.minecraft.server.level.ServerPlayer viewer : owner.getServer().getPlayerList().getPlayers()) {
                    if (viewer == fp || viewer.connection == null) {
                        continue;
                    }
                    try {
                        // 【修909】★PlayerInfo 必须带齐 5 个 action★
                        //   实机（01:16 那局）：`[修902 收包] AddPlayer 到达客户端` 有了，但
                        //   `[修901 客户端登记]` 没有、`[修682 实体数]` 恒 1 ⇒ 客户端 handleAddPlayer 里
                        //   `playerInfoMap.get(uuid)` 拿到 null 就直接 return（静默不建实体）。
                        //   只发 ADD_PLAYER 时 entry 信息不全，客户端会当"未知玩家"丢掉，这里补齐。
                        java.util.EnumSet<net.minecraft.network.protocol.game
                                .ClientboundPlayerInfoUpdatePacket.Action> acts909 = java.util.EnumSet.of(
                                net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                                net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                                net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
                                net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                                net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME);
                        // 【修943】每步单独 try：哪一步失败要能看见（以前一起 try 会吞掉真正原因）
                        // 【修947】★两个包必须用同一个 uuid，而且**不能用 new ClientboundAddPlayerPacket(fp)**★
                        //   01:27:25 实机：PlayerInfo 的条目 key = ServerPlayer.getUUID() = 26284eeb，
                        //   而 ClientboundAddPlayerPacket(Player) 的 playerId 取的是 Player.getGameProfile().getId()
                        //   = 2d0dd625（两处都用官方名 jar 的 javap 字节码核对过）⇒ 客户端
                        //   handleAddPlayer 查 playerInfoMap.get(2d0dd625) 得 null，打一行
                        //   "add player prior to sending player info" 后直接 return（不建实体）。
                        //   只"背靠背构造 + 重读 fp.getUUID()"救不了：分叉的两个值来自**两个不同字段**，
                        //   不是构造期间抖动。所以 AddPlayer 改成按**实体 uuid** 手工构包（public 的
                        //   FriendlyByteBuf 构造器），与 PlayerInfo 条目 key 严格对齐。
                        boolean piOk = false;
                        boolean addOk = false;
                        boolean stable = false;
                        java.util.UUID uid0 = fp.getUUID();
                        java.util.UUID prof947 = null;
                        net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket pi947 = null;
                        net.minecraft.network.protocol.game.ClientboundAddPlayerPacket ap947 = null;
                        for (int attempt = 0; attempt < 3; attempt++) {
                            pi947 = new net.minecraft.network.protocol.game
                                    .ClientboundPlayerInfoUpdatePacket(acts909,
                                    java.util.Collections.singletonList(fp));
                            // ★取"客户端会用哪个 key"而不是再读一次 fp.getUUID()★
                            //   PlayerInfo 条目的 key 就是 Entry.profileId()（客户端 handlePlayerInfoUpdate 用它 putIfAbsent），
                            //   这里直接把它抄给 AddPlayer ⇒ 两个包在构造上就不可能再分叉。
                            java.util.List<net.minecraft.network.protocol.game
                                    .ClientboundPlayerInfoUpdatePacket.Entry> ent947 = pi947.entries();
                            uid0 = (ent947 == null || ent947.isEmpty() || ent947.get(0).profileId() == null)
                                    ? fp.getUUID() : ent947.get(0).profileId();
                            ap947 = addPlayer947(fp, uid0);
                            // 实体 uuid 在构造期间有没有再被换过（换了就重来一组；只影响日志口径，不影响两包一致）
                            stable = uid0.equals(fp.getUUID());
                            if (stable) {
                                break;
                            }
                        }
                        try {
                            prof947 = fp.getGameProfile() == null ? null : fp.getGameProfile().getId();
                        } catch (Throwable ignored) {
                            /* 允许：档案读不到就按"未知"报 */
                        }
                        if (prof947 == null || !prof947.equals(uid0)) {
                            GuardEvents.reportThrottled("uuidSplit947:" + uid0 + ":" + prof947,
                                    "[修947 裸靶补发] uuid 分叉｜实体=" + uid0
                                            + "｜档案=" + String.valueOf(prof947)
                                            + "｜原版 AddPlayer 取档案 ⇒ 客户端必丢实体；"
                                            + "本次 AddPlayer 已改用 PlayerInfo 条目 key（=实体 uuid）");
                        }
                        try {
                            viewer.connection.send(pi947);
                            piOk = true;
                        } catch (Throwable tPi) {
                            GuardEvents.reportThrottled("piSendFail:" + fp.getUUID(),
                                    "[修943 裸靶补发] PlayerInfo 发送失败：" + tPi);
                        }
                        try {
                            viewer.connection.send(ap947);
                            addOk = true;
                        } catch (Throwable tAdd) {
                            GuardEvents.reportThrottled("addSendFail:" + fp.getUUID(),
                                    "[修943 裸靶补发] AddPlayer 发送失败：" + tAdd);
                        }
                        GuardEvents.reportThrottled("push943:" + uid0 + ":" + viewer.getUUID(),
                                "[修943 裸靶补发] 发给 " + viewer.getName().getString()
                                        + "｜PlayerInfo=" + (piOk ? "ok" : "fail")
                                        + "｜AddPlayer=" + (addOk ? "ok" : "fail")
                                        + "｜uuid（=PlayerInfo条目key）= " + uid0
                                        + "｜档案uuid=" + String.valueOf(prof947)
                                        + "｜档案一致=" + (prof947 != null && prof947.equals(uid0) ? "是" : "否")
                                        + "｜实体uuid未变=" + (stable ? "是" : "否"));
                        // 【修1081-M2】broadcastGhost 内部会向**所有**真客户端广播；原在 viewer
                        //   循环里每轮都调一次 ⇒ N 客户端收 N×N 份幻影包。移到循环外只调一次。
                        sent++;
                    } catch (Throwable ignored) {
                        /* 允许：单个接收方失败不影响其它人 */
                    }
                }
                try {
                    // 【修1081-M2】broadcastGhost 内部会向**所有**真客户端广播；原在 viewer
                    //   循环里每轮都调一次 ⇒ N 客户端收 N×N 份幻影包。移到循环外只调一次；
                    //   uuid 用实体最终态（uid0 是循环内局部变量，构造期换 uuid 后以最终态为准）。
                    com.terminalbane.net.GhostNet.broadcastGhost(owner.getServer(), fp, fp.getUUID());
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                // 【修947】幻影包改为按 viewer 随 PlayerInfo/AddPlayer 一起下发（同 uuid 快照）
                ActionLedger.cause("修901 裸靶补发", "客户端可见性",
                        fp.getGameProfile().getName() + " ⇒ 已向 " + sent + " 个真客户端补发 PlayerInfo+AddPlayer");
            } catch (Throwable t) {
                SilentWatch.note("FakeHolderSpawner.pushAdd901", t);
            }
            // 【修901 自证】服务端这侧到底在不在实体表/玩家列表，一次写清楚
            try {
                boolean inGetter = lv.getEntity(fp.getId()) == fp;
                boolean inList = owner.getServer().getPlayerList().getPlayer(fp.getUUID()) == fp;
                ActionLedger.cause("修901 落表自证", "spawnBare",
                        nm + "｜getEntity=" + inGetter + "｜玩家列表=" + inList
                                + "｜isRemoved=" + fp.isRemoved() + "｜同level=" + (fp.level() == lv));
            } catch (Throwable ignored) {
                /* 允许 */
            }
            if (!visible) {
                // 【修1081-M3】前面"幂等落表"可能已把实体放进世界：此时 addFreshEntity 返回
                //   false 并不代表失败（旧版误 return null ⇒ 生成成功却报失败）。按"是否已在表"判断。
                if (lv.getEntity(fp.getId()) != fp && !lv.addFreshEntity(fp)) {
                    return null;
                }
            }
            try {
                ActionLedger.record("修880 裸靶子同步",
                        nm + " 已加入玩家列表=" + visible + "（false 则表示客户端看不到，会打不中）");
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 【修864】★不写 SPAWNED★：裸靶子不属于"我方假玩家"，所有保护判据不该认它
            // 【修1081-M4】登记去重：BARE_ENTITIES.put/rememberKey/pid 分叉段在上方"幂等落表"
            //   之前已整段执行过一遍，此处保留无条件 BARE.add 一条即可（重复 put 幂等但属补丁残留）。
            BARE.add(fp.getUUID());
            try {
                ActionLedger.record("修827 裸装假玩家",
                        "生成 " + nm + "（生存/无防御/空背包）⇒ 往他背包里放剑才会开始有护体");
            } catch (Throwable ignored) {
                /* 允许：台账失败不影响生成 */
            }
            return fp;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.spawnBare", t);
            return null;
        }
    }

    /** 取"假玩家的注册名"：优先 GameProfile（真·假玩家），退回自定义名（外观假人），去掉颜色码。 */
    private static String fakeHolderNameOf(net.minecraft.world.entity.Entity e) {
        try {
            if (e instanceof net.minecraft.world.entity.player.Player p) {
                com.mojang.authlib.GameProfile gp = p.getGameProfile();
                if (gp != null && gp.getName() != null && !gp.getName().isEmpty()) {
                    return gp.getName();
                }
            }
        } catch (Throwable ignored) {
            /* 允许：拿不到 GameProfile 就退回自定义名 */
        }
        try {
            net.minecraft.network.chat.Component cn = e.getCustomName();
            if (cn == null) {
                return null;
            }
            String s = cn.getString();
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\u00a7') {
                    i++;   // 跳过 §x 颜色码
                    continue;
                }
                sb.append(c);
            }
            String out = sb.toString().trim();
            return out.isEmpty() ? null : out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 生成时的血量基线（锚定用：血被写坏就回到这个值，不是回到“满血”）。 */
    private static final com.terminalbane.core.CanonicalMap<Float> ANCHOR_HEALTH = new com.terminalbane.core.CanonicalMap<Float>();

    /** 记下这个假玩家的血量基线。 */
    static void recordAnchorHealth(ServerPlayer sp) {
        try {
            if (sp != null) {
                float base = sp.getMaxHealth() > 0.0F ? sp.getMaxHealth() : 1.0F;
                ANCHOR_HEALTH.put(sp.getUUID(), Float.valueOf(base));
            }
        } catch (Throwable ignored) {
            /* 允许：记不住基线时锚定退回“不写血” */
        }
    }

    /** 取血量基线（没有记录就取当前 max_health）。 */
    static float anchorHealthOf(ServerPlayer sp) {
        try {
            Float v = sp == null ? null : ANCHOR_HEALTH.get(sp.getUUID());
            if (v != null && v.floatValue() > 0.0F) {
                return v.floatValue();
            }
            return sp == null ? 1.0F : Math.max(1.0F, sp.getMaxHealth());
        } catch (Throwable t) {
            return 1.0F;
        }
    }

    /** 【修663】一个假玩家都没生成 ⇒ 神躯判据可以直接短路（这是每帧热路径上的快判）。 */
    public static boolean noneSpawned() {
        return SPAWNED.isEmpty() && SPAWNED_VISUAL.isEmpty();
    }

    /** 【修663b】在册条数（自证用：区分"没登记"与"登记了但没巡到"）。 */
    public static int registeredCount() {
        return SPAWNED.size() + SPAWNED_VISUAL.size();
    }

    /** 【修696c】客户端/包闸识别：这个 UUID 是不是我方在册假玩家（integrated server 下客户端可读同一份表）。 */
    public static boolean isSpawned(java.util.UUID id) {
        try {
            return id != null && SPAWNED.containsKey(id);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修696c】玩家外观诱饵（FakeHolder 实体）的 UUID。 */
    /**
     * 【修1033 · D4】客户端"这是我方需要锚定的实体"判据：在册假人/裸靶 **或** 已武装裸靶
     * （单机同一 JVM：服务端 {@code BareSwordBodyGuard} 每 ~100ms 刷新 {@code armedForBare} 的
     * LAST_TRUE，客户端线程读得到）。专用服/双客户端下客户端没有服务端 LAST_TRUE ⇒ 退化为旧行为。
     */
    public static boolean clientAnchored(net.minecraft.world.entity.Entity e) {
        try {
            if (e == null) {
                return false;
            }
            java.util.UUID id = e.getUUID();
            if (id != null && (isSpawned(id) || isSpawnedVisual(id))) {
                return true;
            }
            if (!(e instanceof net.minecraft.world.entity.player.Player p)) {
                return false;
            }
            return isOurs(e) && isBareStrict(e)
                    && FakeHolderSwordWard.armedForBare(p, DefenseSeal.wardHoldGraceMs());
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.clientAnchored", t);
            return false;
        }
    }

    /** 【修1033】按 UUID 找在册假玩家/裸靶实例（客户端 serverPos 兜底用；不依赖单一表）。 */
    public static net.minecraft.server.level.ServerPlayer byUuid(java.util.UUID id) {
        try {
            if (id == null) {
                return null;
            }
            net.minecraft.server.level.ServerPlayer sp = SPAWNED.get(id);
            if (sp != null) {
                return sp;
            }
            return BARE_ENTITIES.get(id);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderSpawner.byUuid", t);
            return null;
        }
    }

    public static boolean isSpawnedVisual(java.util.UUID id) {
        try {
            return id != null && SPAWNED_VISUAL.containsKey(id);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修663】在册真·假玩家的**快照**（tick 驱动用；调用方可安全遍历，不会被并发改）。 */
    public static java.util.List<ServerPlayer> onlineSnapshot() {
        try {
            return new java.util.ArrayList<ServerPlayer>(SPAWNED.values());
        } catch (Throwable t) {
            return java.util.Collections.emptyList();
        }
    }

    private FakeHolderSpawner() {
    }

    /**
     * 在 {@code owner} 身边生成一个真·假玩家。
     *
     * @return 生成出来的 ServerPlayer；失败返回 null
     */
    public static ServerPlayer spawn(ServerPlayer owner) {
        try {
            if (owner == null) {
                return null;
            }
            if (!owner.getServer().isSameThread()) {
                throw new IllegalStateException("fake player spawn must run on server thread");
            }
            ServerLevel lv = owner.serverLevel();
            if (lv == null) {
                return null;
            }
            long n = SPAWN_COUNT.incrementAndGet();
            String nm = String.valueOf(BaneConfig.fakeHolderName) + owner.getGameProfile().getName() + "-" + n;
            // 名字唯一 ⇒ UUID 也唯一（FakePlayerFactory 以 GameProfile 为键，避免复用同一个假玩家）
            UUID id = UUID.nameUUIDFromBytes(("terminalbane-fakeholder-" + nm).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            com.mojang.authlib.GameProfile profile = new com.mojang.authlib.GameProfile(id, nm);
            OwnedFakePlayer fp = new OwnedFakePlayer(lv, profile);
            if (fp == null) {
                return null;
            }
            // 【修738】登记进「实体换类巡检」：假玩家是最容易被换成空壳的对象（见 EntityIdentityGuard）
            EntityIdentityGuard.track(fp, "假玩家");
            fp.moveTo(owner.getX() + 1.5D, owner.getY(), owner.getZ(), owner.getYRot(), 0.0F);
            // 手里拿我方剑（⇒ 会进入"持剑金身"判定，正好用来测防御）
            try {
                fp.setItemInHand(InteractionHand.MAIN_HAND, fakeSword());
            } catch (Throwable ignored) {
            }
            try {
                fp.setCustomName(net.minecraft.network.chat.Component.literal("§7" + nm));
                fp.setCustomNameVisible(true);
            } catch (Throwable ignored) {
            }
            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance hp = fp.getAttribute(
                        net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (hp != null) {
                    hp.setBaseValue((double) BaneConfig.fakeHolderHealth);
                }
                fp.setHealth((float) BaneConfig.fakeHolderHealth);
            } catch (Throwable ignored) {
            }
            try {
                fp.setInvulnerable(com.terminalbane.core.DefenseSeal.fakeHolderInvulnerable());
            } catch (Throwable ignored) {
            }
            // 完成构造和初血初始化后、发布到世界之前武装。
            SPAWNED.put(fp.getUUID(), fp);
            rememberKey(fp, 2);   // 【修1028】身份快照（三取二兜底）
            ProtectedTargets.add(fp.getUUID());
            recordAnchorHealth(fp);
            FakeHolderDataGuard.bind(fp);
            fp.armProtection();
            boolean visible = false;
            // 【修626-AX · 2】可见路径：进**玩家列表** ⇒ 服务端会给周围玩家发追踪包 ⇒ 客户端看得见
            try {
                if (BaneConfig.fakeHolderVisible) {
                    visible = joinPlayerList(owner, fp);
                }
            } catch (Throwable t) {
                try {
                    GuardEvents.reportThrottled("fakeHolderVisibleFail",
                            "[修626-AX 假玩家] 入玩家列表失败（退回隐形）：" + t);
                } catch (Throwable ignored) {
                }
            }
            if (!visible) {
                if (!lv.addFreshEntity(fp)) {
                    return null;
                }
            }
            SPAWNED.put(fp.getUUID(), fp);
            rememberKey(fp, 2);   // 【修1028】身份快照（三取二兜底）
            ProtectedTargets.add(fp.getUUID());
            try {
                ActionLedger.record("fakeHolder", "生成真·假玩家 " + nm + "（手持我方剑，用于测试防御）");
            } catch (Throwable ignored) {
            }
            return fp;
        } catch (Throwable t) {
            try {
                com.terminalbane.core.GuardEvents.reportThrottled("fakeHolderFail",
                        "[修626-AW 假玩家] 生成失败：" + t);
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    /** 登记玩家外观的实体假人（BanePages 生成后调用；旧版没登记 ⇒ 「移除全部假玩家」清不到）。 */
    public static void trackVisual(FakeHolder fh) {
        try {
            if (fh != null) {
                SPAWNED_VISUAL.put(fh.getUUID(), fh);
                ProtectedTargets.add(fh.getUUID());
            }
        } catch (Throwable ignored) {
            /* 允许：登记失败最多清不到这个假人，不影响生成 */
        }
    }

    /** 给假玩家手里的剑打标记：只清"假玩家掉的剑"，不碰玩家自己丢的剑。 */
    public static ItemStack fakeSword() {
        ItemStack st = new ItemStack(com.terminalbane.TerminalBaneMod.BANE_SWORD.get());
        try {
            st.getOrCreateTag().putBoolean("terminalbane_fake_holder", true);
        } catch (Throwable ignored) {
            /* 允许：NBT 打标失败不影响生成 */
        }
        return st;
    }

    /** 在**服务端线程**清全部假玩家（UI 从客户端线程调用时用这个，避免跨线程 discard）。 */
    public static void removeAllAsync() {
        try {
            net.minecraft.server.MinecraftServer srv =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv != null) {
                srv.execute(FakeHolderSpawner::removeAll);
                return;
            }
        } catch (Throwable ignored) {
            /* 允许：拿不到服务端就退回当前线程清理 */
        }
        removeAll();
    }

    /** 移除所有通过本功能生成的假玩家（含玩家外观的 FakeHolder 与标记过的掉剑）。 */
    public static int removeAll() {
        // 【修663】先打"用户正在移除"标记：否则假玩家神躯会把 discard/remove 全拦下来 ⇒ 按钮点了没反应。
        enterRemoving();
        try {
            return removeAllInternal();
        } finally {
            exitRemoving();
        }
    }

    private static int removeAllInternal() {
        int n = 0;
        try {
            // ① 玩家外观的实体假人（旧版漏掉的正是这一批）
            for (FakeHolder fh : SPAWNED_VISUAL.values()) {
                try {
                    if (fh != null && !fh.isRemoved()) {
                        fh.discard();
                        n++;
                    }
                    // 【修966b】外观假人同样要注销身份（它也是 OwnedFakePlayer/FakeHolder 系实例）
                    try {
                        com.terminalbane.core.OwnedFakePlayer.forget(fh);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个假人清理失败不阻断其余 */
                }
            }
            for (java.util.UUID id : SPAWNED_VISUAL.keySet()) {
                ProtectedTargets.remove(id);
            }
            SPAWNED_VISUAL.clear();
            // ② 真·假玩家
            for (ServerPlayer sp : SPAWNED.values()) {
                try {
                    if (sp != null && !sp.isRemoved()) {
                        try {
                            net.minecraft.server.MinecraftServer srv = sp.getServer();
                            if (srv != null) {
                                srv.getPlayerList().remove(sp);   // 【修626-AX】从玩家列表摘掉（客户端也会移除）
                            }
                        } catch (Throwable ignored) {
                        }
                        sp.discard();
                        n++;
                        try {
                            com.terminalbane.core.OwnedFakePlayer.forget(sp);
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            for (java.util.UUID id : SPAWNED.keySet()) {
                ProtectedTargets.remove(id);
            }
            SPAWNED.clear();
            KEYS.clear();   // 【修1028】身份快照同生命周期
            // 【修893 · 审查】★裸靶子必须一起清★
            //   修864/修871 把裸靶子从 SPAWNED 摘出去之后，本方法①②只扫 SPAWNED / SPAWNED_VISUAL
            //   ⇒ `/tbk fake clear` **清不掉裸靶子**（clearBare() 写了却没人调，是死代码）。
            //   长局里每按一次 /tbk fake bare 就多一个清不掉的靶子，BARE_ENTITIES 只会靠惰性清理慢慢掉。
            try {
                n += clearBare();
            } catch (Throwable ignored) {
                /* 允许：裸靶子清理失败不阻断其余清理 */
            }
            // ③ 已经掉在地上的「假玩家的剑」：只清带标记的，不碰玩家自己丢的剑
            try {
                net.minecraft.server.MinecraftServer srv =
                        net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                if (srv != null) {
                    for (ServerLevel lv : srv.getAllLevels()) {
                        for (net.minecraft.world.entity.Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                            if (e instanceof FakeHolder fh && !fh.isRemoved()) {
                                // 旧版生成、没进 SPAWNED_VISUAL 的假人也一并清掉
                                fh.discard();
                                n++;
                            } else if (e instanceof net.minecraft.world.entity.item.ItemEntity ie && isFakeSword(ie.getItem())) {
                                ie.discard();
                                n++;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：清掉落物失败不影响已清的假玩家 */
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    private static boolean isFakeSword(ItemStack st) {
        try {
            return st != null && !st.isEmpty() && st.hasTag()
                    && st.getTag().getBoolean("terminalbane_fake_holder");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【P1 · 2026-10-20】移除**单个**假玩家（自检实弹用完就清）。
     *
     * <p>为什么不能只 `discard()`：`fakeHolderVisible=true` 时假玩家被放进了**玩家列表**，
     * 只 discard 实体不会摘列表项 ⇒ 会留下一个 ghost 玩家（TAB/玩家列表里一直挂着）。
     * 这里与 {@link #removeAll()} 同口径：先 `playerList.remove`，再 `discard`，最后从在册表摘掉。
     */
    public static boolean remove(ServerPlayer sp) {
        enterRemoving();
        try { return removeInternal(sp); } finally { exitRemoving(); }
    }

    private static boolean removeInternal(ServerPlayer sp) {
        try {
            if (sp == null) {
                return false;
            }
            try {
                net.minecraft.server.MinecraftServer srv = sp.getServer();
                if (srv != null) {
                    srv.getPlayerList().remove(sp);
                }
            } catch (Throwable ignored) {
                /* 允许：摘玩家列表失败仍继续 discard（至少实体不会留在世界） */
            }
            try {
                enterRemoving();   // 【修663】单个移除同样要放行
                try {
                    sp.discard();
                } finally {
                    exitRemoving();
                }
            } catch (Throwable ignored) {
                /* 允许：实体已被移除 */
            }
            SPAWNED.remove(sp.getUUID());
            forgetKey(sp.getUUID());   // 【修1028】身份快照同生命周期
            ProtectedTargets.remove(sp.getUUID());
            // 【修1081】裸靶表同生命周期：单移除路径此前只清 SPAWNED/KEYS ⇒
            //   裸靶单独 remove 时 BARE/BARE_ENTITIES 残留死引用（靠 purgeBareGone 惰性兜底）。
            //   这里显式清掉 + 注销 OwnedFakePlayer 身份（forget 幂等、非裸靶无操作）。
            try {
                BARE.remove(sp.getUUID());
                BARE_ENTITIES.remove(sp.getUUID());
                java.util.UUID pid0 = sp.getGameProfile() == null ? null : sp.getGameProfile().getId();
                if (pid0 != null) {
                    BARE.remove(pid0);
                    BARE_ENTITIES.remove(pid0);
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            com.terminalbane.core.OwnedFakePlayer.forget(sp);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 一行摘要（体检页/按钮提示）。 */
    public static String line() {
        return "假玩家=生成" + SPAWN_COUNT.get() + "/在册" + SPAWNED.size()
                + "/外观" + SPAWNED_VISUAL.size();
    }

    /**
     * 【修947】按**实体 uuid** 手工构一个 AddPlayer 包。
     *
     * <p>为什么不能 `new ClientboundAddPlayerPacket(fp)`：javap 实测它的 playerId 取的是
     * `Player.getGameProfile().getId()`，而 PlayerInfoUpdate 的条目 key 取的是
     * `ServerPlayer.getUUID()`（`Entry(ServerPlayer)` 构造）。第三方把 GameProfile 换掉之后
     * （01:27:25：实体=26284eeb / 档案=2d0dd625）两个包永远对不上 ⇒ 客户端 `handleAddPlayer`
     * 查 `playerInfoMap` 得 null，打一行 warn 就 return，实体根本不建。
     *
     * <p>字段顺序（`ClientboundAddPlayerPacket(FriendlyByteBuf)` 构造器，javap 实测）：
     * VarInt id、UUID、double x/y/z、byte yRot、byte xRot。
     */
    private static net.minecraft.network.protocol.game.ClientboundAddPlayerPacket addPlayer947(
            ServerPlayer fp, java.util.UUID uid) {
        net.minecraft.network.FriendlyByteBuf buf = new net.minecraft.network.FriendlyByteBuf(
                io.netty.buffer.Unpooled.buffer(64));
        try {
            buf.writeVarInt(fp.getId());
            buf.writeUUID(uid == null ? fp.getUUID() : uid);
            buf.writeDouble(fp.getX());
            buf.writeDouble(fp.getY());
            buf.writeDouble(fp.getZ());
            buf.writeByte((int) (fp.getYRot() * 256.0F / 360.0F));
            buf.writeByte((int) (fp.getXRot() * 256.0F / 360.0F));
            return new net.minecraft.network.protocol.game.ClientboundAddPlayerPacket(buf);
        } finally {
            try {
                buf.release();
            } catch (Throwable ignored) {
                /* 允许：释放失败不影响已解出的包 */
            }
        }
    }

    /** 【修626-AX · 2】把假玩家**正式放进玩家列表**（于是客户端能看见）：假连接 + 丢弃出站包。 */
    private static boolean joinPlayerList(ServerPlayer owner, net.minecraft.server.level.ServerPlayer fp) {
        try {
            net.minecraft.server.MinecraftServer srv = owner.getServer();
            if (srv == null) {
                return false;
            }
            net.minecraft.network.Connection conn =
                    new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
            // 套一个 EmbeddedChannel：channel() 可用（placeNewPlayer 需要），且不会真的发网络
            new io.netty.channel.embedded.EmbeddedChannel(conn);
            // 【修942】★镜像连接★：假玩家的出站包转发给房主 ⇒ 原版可见性链路自然生效
            FakeConnListener listener = new MirrorConnListener(srv, conn, fp, owner.getUUID());
            fp.connection = listener;
            srv.getPlayerList().placeNewPlayer(conn, fp);
            // 原版 join 时会对所有人广播 PlayerInfo；假玩家走的是 placeNewPlayer，
            // 为了确保"每个真客户端都有这条 uuid 的条目"，这里再广播一次（幂等）。
            try {
                java.util.EnumSet<net.minecraft.network.protocol.game
                        .ClientboundPlayerInfoUpdatePacket.Action> acts = java.util.EnumSet.of(
                        net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
                        net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
                        net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
                        net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
                        net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME);
                srv.getPlayerList().broadcastAll(new net.minecraft.network.protocol.game
                        .ClientboundPlayerInfoUpdatePacket(acts, java.util.Collections.singletonList(fp)));
            } catch (Throwable ignored) {
                /* 允许：广播失败仍可走后面的手动补发 */
            }
            try {
                ActionLedger.record("fakeHolder", "假玩家已入玩家列表（客户端可见）：" + fp.getGameProfile().getName());
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            try {
                GuardEvents.reportThrottled("fakeHolderJoinFail",
                        "[修626-AX 假玩家] placeNewPlayer 失败：" + t);
            } catch (Throwable ignored) {
            }
            return false;
        }
    }
}
