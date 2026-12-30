package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityLookup;

/**
 * 修665（A+B 合并）：**玩家列表是权威锚，实体表每 tick 用同一实例回填**。
 *
 * <p>为什么不能再只靠入口闸：2026-11-06 20:06 局证据显示，`hurt/health-data/setHealth/detach`
 * 四类入口全部拦到（`拦57→拦114`），但世界表里仍然 `世界=false`、`实血=0.0`。
 * 因为 {@code StoragePurger.explicitTables} 这类实现用**反射直接 Map.remove** 点名的八张表
 * （`EntityLookup.f_156807_`/f_156808_、`EntityTickList.f_156903_`、`ChunkMap.f_140150_`、
 * `PSEM.f_157491_` …），完全不经过任何 mixin 注入点。
 *
 * <p>口径（用户 2026-11-06 明确）：
 * <ol>
 *   <li>回填的必须是**同一个实例**（entityId / UUID / 血量都不变）⇒ 对观察者而言它从未消失，
 *       因此这不是"复活"，是把被绕过的手段造成的缺口补回原状；</li>
 *   <li>绝不允许创建替身（不 new、不 spawn、不改 UUID）；</li>
 *   <li>血槽只写回**原值**，不写"满血"，因此不会掩盖掉血过程。</li>
 * </ol>
 * 关：{@code fakeHolderInvulnerable} 或 {@code defenseEnabled} 任一关；停服；用户点「移除全部假玩家」。
 */
public final class FakeHolderAnchor {

    private FakeHolderAnchor() {
    }

    /** 回填实体表次数。 */
    public static final java.util.concurrent.atomic.AtomicLong REPUTS = new java.util.concurrent.atomic.AtomicLong();
    /** 回填玩家列表次数。 */
    public static final java.util.concurrent.atomic.AtomicLong RELISTS = new java.util.concurrent.atomic.AtomicLong();
    /** 段容器回填次数（选择器 at e 的数据源）。 */
    public static final java.util.concurrent.atomic.AtomicLong SECTION_PUTS = new java.util.concurrent.atomic.AtomicLong();
    /** 血槽被外部写坏后写回原值的次数。 */
    public static final java.util.concurrent.atomic.AtomicLong RESTORES = new java.util.concurrent.atomic.AtomicLong();
    /** 槽位被**别的对象**占住的次数（byId 里有值但不是同一实例）。 */
    public static final java.util.concurrent.atomic.AtomicLong TAKEN = new java.util.concurrent.atomic.AtomicLong();
    /** 最近一次占用者的类名（证死是不是对手换了对象）。 */
    private static volatile String taker = "-";
    /** 实体管理器/lookup/段存储的**身份指纹**（对手整体换对象时立刻可见）。 */
    private static volatile String ids = "-";
    /** 检测到"整条实体链被换过"的次数。 */
    public static final java.util.concurrent.atomic.AtomicLong SWAPS = new java.util.concurrent.atomic.AtomicLong();
    /** 最近一次动作说明（自证行用）。 */
    private static volatile String last = "-";
    /**
     * 移除态驻留次数：{@code Entity.removalReason} 非空（且非良性卸载理由）。
     * 这是"字段被直写、绕过了 setRemoved 的 HEAD 闸"的直接证据。
     */
    public static final java.util.concurrent.atomic.AtomicLong REMOVAL_STUCK =
            new java.util.concurrent.atomic.AtomicLong();
    /** 把同一实例的移除态清回 null 的次数（不 new、不换 UUID、不重新加世界）。 */
    public static final java.util.concurrent.atomic.AtomicLong UNSTUCK =
            new java.util.concurrent.atomic.AtomicLong();
    /** byUuid 槽位丢失次数：早期返回只看 byId 时会把它一直掩盖下去。 */
    public static final java.util.concurrent.atomic.AtomicLong UUID_LOST =
            new java.util.concurrent.atomic.AtomicLong();
    /**
     * 取用器（{@code f_157496_ LevelEntityGetterAdapter}）指向的表 ≠ 实体管理器维护的表 的次数。
     *
     * <p>为什么单独计：{@code lv.getEntity(id)} 走的是适配器里的那份引用；两张表一旦不是同一个对象，
     * 我们往 {@code f_157494_} 里补得再满，{@code getEntity} 也照样返回 null（"世界=false、占0、段7"正是这个形状）。
     */
    public static final java.util.concurrent.atomic.AtomicLong GETTER_FIXES =
            new java.util.concurrent.atomic.AtomicLong();
    /** 最近一次看到的移除理由（自证行用）。 */
    private static volatile String reasonSeen = "-";

    /** 【2026-12-17】反射句柄缓存：旧实现每次 get() 都 getDeclaredField + setAccessible（无缓存），
     *  ensureStored/ inSection / containsIn 在一次锚定里会调十几次 ⇒ 每 tick 纯浪费。
     *  类身份/字段表不可变，按「类名#候选名」缓存（含 miss 哨兵），上限 1024。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Object> FIELD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Object>();
    private static final Object FIELD_NONE = new Object();

    private static Field field(Class<?> owner, String... names) {
        if (owner == null || names == null || names.length == 0) {
            return null;
        }
        StringBuilder kb = new StringBuilder(owner.getName());
        for (String n : names) {
            kb.append('#').append(n);
        }
        String key = kb.toString();
        Object hit = FIELD_CACHE.get(key);
        if (hit != null) {
            return hit == FIELD_NONE ? null : (Field) hit;
        }
        Field found = null;
        Class<?> c = owner;
        while (c != null && c != Object.class) {
            for (String n : names) {
                try {
                    Field f = c.getDeclaredField(n);
                    f.setAccessible(true);
                    found = f;
                    break;
                } catch (NoSuchFieldException ignored) {
                    /* 下一个候选名 */
                }
            }
            if (found != null) {
                break;
            }
            c = c.getSuperclass();
        }
        if (FIELD_CACHE.size() > 1024) {
            FIELD_CACHE.clear();
        }
        FIELD_CACHE.putIfAbsent(key, found == null ? FIELD_NONE : found);
        return found;
    }

    /** {@code Entity.removalReason} 字段（对手直写它可绕过所有 setRemoved 入口闸）。 */
    private static volatile Field removalField;
    private static volatile boolean removalFieldBroken;

    private static Field removalField() {
        if (removalField == null && !removalFieldBroken) {
            try {
                Field f = field(Entity.class, "removalReason", "f_146795_");
                if (f == null) {
                    removalFieldBroken = true;
                    return null;
                }
                f.setAccessible(true);
                removalField = f;
            } catch (Throwable t) {
                removalFieldBroken = true;
                SilentWatch.note("FakeHolderAnchor.removalField", t);
                return null;
            }
        }
        return removalField;
    }

    /** 只读：这个实例当前的移除理由（null=没被置移除态）。不粉饰、不绕过 mixin。 */
    public static Entity.RemovalReason removalReasonOf(Entity e) {
        try {
            Field f = removalField();
            return f == null || e == null ? null : (Entity.RemovalReason) f.get(e);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.removalReasonOf", t);
            return null;
        }
    }

    /** 良性卸载/换维度理由：原版会自己回来，不许拦也不许"修"。 */
    static boolean benign(Entity.RemovalReason reason) {
        return reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                || reason == Entity.RemovalReason.CHANGED_DIMENSION;
    }

    /**
     * 把**同一个实例**上被直写进去的移除态写回 null（与原版 {@code unsetRemoved()} 的那一条 putfield 等价）。
     *
     * <p>【修666】为什么需要这一刀：{@code Entity.setRemoved} 是 {@code final}，我们的 HEAD 闸能拦住方法调用，
     * 但拦不住**反射直写字段**（{@code Suppressor.forceRemovedReason} 自己就是这么干的，对手同样可以）。
     * 2026-11-07 21:25 局实证：{@code 世界=false} 而 {@code 占0（byId 里就是本实例）}/{@code 换0}/{@code 段7} 全部正常 ⇒
     * 唯一能解释的就是 {@code isRemoved()==true}（{@code inWorld} 的第一个合取项）。
     *
     * <p>口径：**只清这一个字段**。不 new、不换 UUID、不 addFreshEntity、不写血 —— 观察者看到的仍是同一个实例。
     */
    private static boolean unstick(ServerPlayer sp) {
        try {
            Entity.RemovalReason r = removalReasonOf(sp);
            if (r == null) return false;
            // CHANGED_DIMENSION 是真·换维度：原版会自己 unsetRemoved + 重新 add，我们不该插手。
            if (r == Entity.RemovalReason.CHANGED_DIMENSION) return false;
            // 良性卸载理由（UNLOADED_*）默认放行，是为了让登出/换维度走完（有事故在先）。
            // 但"放行"不等于"真的走了"：2026-11-07 21:25 局它在玩家列表里、也在实体表里，
            // 只是 isRemoved() 恒真 ⇒ 所有按 isRemoved 过滤的路径都当它是尸体。
            // 判据：**只要它还在这局的玩家列表里，那次卸载就没有完成** ⇒ 清回 null 是恢复原状。
            if (benign(r) && !stillListed(sp)) return false;
            REMOVAL_STUCK.incrementAndGet();
            reasonSeen = r.name();
            Field f = removalField();
            if (f == null) return false;
            f.set(sp, null);
            if (removalReasonOf(sp) != null) return false;
            UNSTUCK.incrementAndGet();
            last = "移除态清回 null（原理由 " + r.name() + "）";
            return true;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.unstick", t);
            return false;
        }
    }

    /** 这一局的玩家列表里还有它吗（有 ⇒ 说明"离开世界"这件事没走完）。 */
    private static boolean stillListed(ServerPlayer sp) {
        try {
            MinecraftServer server = sp.getServer();
            return server != null && server.getPlayerList().getPlayer(sp.getUUID()) == sp;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.stillListed", t);
            return false;
        }
    }

    private static Object get(Object node, String... names) {
        if (node == null) return null;
        try {
            Field f = field(node.getClass(), names);
            return f == null ? null : f.get(node);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.get", t);
            return null;
        }
    }

    /** 该假玩家现在应该处于"被锚定"的状态吗。 */
    private static boolean anchored(ServerPlayer sp) {
        try {
            return sp != null && !sp.level().isClientSide() && FakeHolderWard.active(sp);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修683】**真人版回填**：{@code say @e} / {@code forge entity list} 是**服务端**命令，
     * 读的是服务端实体表与段容器，不是客户端那一份。
     *
     * <p>2026-11-09 14:19 局：用户杀了召唤物后血量/饥饿/紫黑全部恢复正常，但两条命令仍然
     * **搜不到自己** —— 说明客户端回插（修676）修错了半边：命令根本不看客户端表。
     *
     * <p>口径与假玩家一致：只把**同一个实例**放回它本该在的表（byId / byUuid / 段容器 / knownUuids），
     * 不 new、不换 UUID、不重新加世界。找不到就如实返回 false。
     */
    public static boolean ensureStoredForRealPlayer(ServerPlayer sp) {
        try {
            if (sp == null || sp.level() == null || sp.level().isClientSide()) return false;
            if (FakeHolderSpawner.isOurs(sp)) return false;
            // 【修1214】★尸体实例绝不回填★
            //   2026-12-10 03:29 局实证：玩家被监守者打死那一 tick，DirectKillProbe 已把它置
            //   removed(KILLED)，紧接着本方法又把这个"已死实例"塞回实体段容器；随后原版重生
            //   创建同 UUID 的新 ServerPlayer ⇒ 服务端出现两个同 UUID 玩家
            //   （日志：Force-added player with duplicate UUID）⇒ 实体追踪/区块分区断裂 ⇒
            //   客户端重生后 LocalPlayer 处于 removed 态、不 tick、输入全丢 = "重生后动不了"。
            //   回填只对**还活着**的实例有意义：真死了就该让它从表里消失，重生由新实例接管。
            if (sp.isRemoved()) return false;
            // 【修894】裸靶子不是"需要被选择器找回的真人"：它被打死之后就该彻底消失。
            // 【修897】活着的裸靶子**必须**允许回填（客户端可见性靠它）；只有尸体才不许塞回去。
            if (FakeHolderSpawner.isBareStrict(sp) && sp.isRemoved()) return false;
            net.minecraft.server.MinecraftServer server = sp.getServer();
            if (server == null) return false;
            // 只处理"名单里就是它"的在线原实例，别把别人的残留对象塞进表。
            if (server.getPlayerList().getPlayer(sp.getUUID()) != sp) return false;
            return ensureStoredCommon(sp);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.ensureStoredForRealPlayer", t);
            return false;
        }
    }

    /**
     * 【修1033】我方**带剑裸靶**的半幽灵回填：只把同一实例放回它本该在的表
     * （byId/byUuid/段容器/knownUuids），不 new、不换 UUID、不写血；尸体一律拒绝。
     *
     * <p>为什么需要：修1018 挡住死亡事件后，处决链仍可能把裸靶从实体表里摘掉 ⇒
     * `entityTable=false / 真死3` 的半幽灵（视觉死、命令搜不到、但对象还活着）。
     * 由 {@link BareSwordBodyGuard} 在 armed 裸靶上按需调用。
     */
    public static boolean ensureStoredForBare(ServerPlayer sp) {
        try {
            if (sp == null || sp.level() == null || sp.level().isClientSide()) return false;
            if (!FakeHolderSpawner.isOurs(sp) || !FakeHolderSpawner.isBareStrict(sp)) return false;
            if (sp.isRemoved()) return false;   // 尸体不许塞回（修894 铁律）
            if (sp.getServer() == null) return false;
            return ensureStoredCommon(sp);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.ensureStoredForBare", t);
            return false;
        }
    }

    /**
     * 【修1102】ensureStoredCommon 连续失败熔断：12-12 局同一异常刷到 #1354 次
     * （stored=false inSection=false wasListed=true），守卫"还在跑但每次都抛"= 实际已失效。
     * 连续失败 ≥ 阈值后降为低频重试（每 RETRY_MS 才真正做一次），且不再记异常——
     * 避免每 tick 抛异常 + 刷日志 + CPU；低频仍保留自愈机会。
     */
    private static final java.util.Map<java.util.UUID, long[]> ENSURE_FAIL =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<java.util.UUID, long[]>());
    private static final int ENSURE_FAIL_LIMIT = 3;
    private static final long ENSURE_RETRY_MS = 1000L;

    /** 【修1033】共用回填体（不做身份/尸体判定，调用方先判）。 */
    private static boolean ensureStoredCommon(ServerPlayer sp) {
        java.util.UUID uid = sp.getUUID();
        long[] state = ENSURE_FAIL.get(uid);
        if (state == null) {
            state = new long[]{0L, 0L}; // [0]=连续失败数 [1]=上次尝试ms
            ENSURE_FAIL.put(uid, state);
        }
        // 熔断后降频：低频重试，不再每 tick 抛异常
        if (state[0] >= ENSURE_FAIL_LIMIT) {
            long now = System.currentTimeMillis();
            if (now - state[1] < ENSURE_RETRY_MS) {
                return false;
            }
            state[1] = now;
        }
        try {
            net.minecraft.server.MinecraftServer server = sp.getServer();
            if (server == null) return false;
            boolean wasInSection = inSection(sp);
            boolean wasListed = server.getPlayerList().getPlayer(sp.getUUID()) == sp;
            ensureListed(server, sp);
            ensureGetter(get(sp.serverLevel(), "f_143244_", "entityManager"));
            boolean stored = ensureStored(sp);
            boolean inSection = inSection(sp);
            if (!stored || !inSection) {
                state[0]++;
                // 【修1102】只有前几次记异常留痕，之后静默（不再刷 #1354）
                if (state[0] <= ENSURE_FAIL_LIMIT) {
                    SilentWatch.note("FakeHolderAnchor.ensureStoredCommon",
                            new IllegalStateException("stored=" + stored + " inSection=" + inSection
                                    + " wasInSection=" + wasInSection + " wasListed=" + wasListed));
                }
                return false;
            }
            state[0] = 0; // 成功即清零熔断
            if (!wasInSection) {
                GuardEvents.reportThrottled("selectorRepair683:" + sp.getUUID(),
                        "【修683 服务端选择器回填】原实例不在实体段容器里"
                                + "（否则 say @e / forge entity list 搜不到）⇒ 已把同一实例放回"
                                + "（不 new、不换 UUID）");
            }
            return true;
        } catch (Throwable t) {
            state[0]++;
            if (state[0] <= ENSURE_FAIL_LIMIT) {
                SilentWatch.note("FakeHolderAnchor.ensureStoredCommon", t);
            }
            return false;
        }
    }

    /** 每 tick：列表为锚 → 表缺失就回填同一实例 → 血槽坏了就写回原值。 */
    public static void anchor(MinecraftServer server) {
        if (server == null || !server.isRunning() || server.isStopped()) return;
        for (ServerPlayer sp : FakeHolderSpawner.onlineSnapshot()) {
            try {
                if (!anchored(sp)) continue;
                // 【修734】假玩家也可能被写到地图外（-999999/NaN）：那会让它掉出 canPositionTick、
                //   自己的 tick 停摆，后面的存在性/血量锚定也就没机会跑。先用服务端 tick 看护拉回。
                PoseWatch.repairIfBad(sp);
                fingerprint(sp);
                FakeHolderDataGuard.bind(sp);
                // 【修666】先清移除态：isRemoved() 是"还在世界吗"的第一个合取项，
                //   不清它，后面把表补得多满都会被判 世界=false。
                boolean unstuck = unstick(sp);
                boolean listed = ensureListed(server, sp);
                // 取用器先对齐：它才是 lv.getEntity() 真正的数据源（表补得再满，指向不对也读不到）
                boolean getterOk = ensureGetter(get(sp.serverLevel(), "f_143244_", "entityManager"));
                boolean stored = ensureStored(sp);
                float baseline = FakeHolderSpawner.anchorHealthOf(sp);
                float raw = FakeHolderDataGuard.rawHealth(sp);
                boolean healthOk = !FakeHolderWardPolicy.brokenHealth(raw) && Math.abs(raw - baseline) < 0.001F;
                if (!healthOk) {
                    if (FakeHolderDataGuard.writeRaw(sp, baseline)) {
                        RESTORES.incrementAndGet();
                        last = "血回原值 " + raw + "→" + baseline;
                    } else {
                        last = "血回写失败 raw=" + raw;
                    }
                }
                if (!listed || !stored || !getterOk || unstuck) {
                    // 不复写上面的"血回原值"：只补一段状态，保留最近一次真实动作
                    last = last + "｜列表=" + listed + "/表=" + stored + "/占=" + taker + "/id=" + sp.getId();
                }
            } catch (Throwable t) {
                SilentWatch.note("FakeHolderAnchor.anchor", t);
            }
        }
    }

    /** 记录并对比实体链对象的身份；换了就+1并记下新指纹。 */
    private static void fingerprint(ServerPlayer sp) {
        try {
            Object lv = sp.serverLevel();
            Object mgr = get(lv, "f_143244_", "entityManager");
            Object lookup = get(mgr, "f_157494_", "visibleEntityStorage");
            Object sections = get(mgr, "f_157495_", "sectionStorage");
            // 【修666】把 f_157496_（LevelEntityGetterAdapter，lv.getEntity() 真正走的那个对象）
            //   和 byId 表对象本身也算进指纹：缺了它们，"换0"无法排除"适配器被换指向"。
            Object getter = get(mgr, "f_157496_", "entityGetter");
            Object byIdMap = get(lookup, "f_156807_", "byId");
            String now = System.identityHashCode(lv) + "/" + System.identityHashCode(mgr)
                    + "/" + System.identityHashCode(lookup) + "/" + System.identityHashCode(sections)
                    + "/" + System.identityHashCode(getter) + "/" + System.identityHashCode(byIdMap);
            String prev = ids;
            if (!"-".equals(prev) && !prev.equals(now)) {
                SWAPS.incrementAndGet();
                last = "实体链被换 " + prev + " → " + now;
            }
            ids = now;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.fingerprint", t);
        }
    }

    /** 玩家列表：不在就放回**同一个实例**（不 new）。 */
    private static boolean ensureListed(MinecraftServer server, ServerPlayer sp) {
        try {
            if (server.getPlayerList().getPlayer(sp.getUUID()) == sp) return true;
            List<ServerPlayer> players = playerListField(server);
            Map<UUID, ServerPlayer> byUuid = byUuidField(server);
            if (players != null && !players.contains(sp)) players.add(sp);
            if (byUuid != null) byUuid.put(sp.getUUID(), sp);
            boolean ok = server.getPlayerList().getPlayer(sp.getUUID()) == sp;
            if (ok) RELISTS.incrementAndGet();
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.ensureListed", t);
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<ServerPlayer> playerListField(MinecraftServer server) {
        Object o = get(server.getPlayerList(), "f_11196_", "players");
        return o instanceof List<?> l ? (List<ServerPlayer>) l : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, ServerPlayer> byUuidField(MinecraftServer server) {
        Object o = get(server.getPlayerList(), "f_11197_", "playersByUUID");
        return o instanceof Map<?, ?> m ? (Map<UUID, ServerPlayer>) m : null;
    }

    /** 实体表：byId/byUuid 里没有就放回**同一个实例**。 */
    private static boolean ensureStored(ServerPlayer sp) {
        try {
            ServerLevel lv = sp.serverLevel();
            // 早退必须同时确认"段容器里也有它"，否则 byId 在、段容器空了时会**永远走不到**回填
            // （2026-11-06 22:29 局：锚=表11 却一直 世界=false，就是被这一行早退挡住的）
            // 665c: judge by the TABLE itself, never via lv.getEntity() (which filters by isRemoved).
            // 2026-11-06 23:54 run: 锚=表3 stopped -- put back into table, getEntity() still null => ok=false.
            Object mgr = get(lv, "f_143244_", "entityManager");
            // 【修666】早退必须**两张表都有本实例**：只看 byId 时 byUuid 被掏空会永远掩盖下去
            //   （2026-11-07 21:25 局 getEntity(UUID) 是 inWorld 的第二个合取项）。
            //   另外单独把"byId 在、byUuid 不在"记一次：那是旧早退唯一会永久掩盖的形状。
            boolean idSlot = slotState(mgr, sp) == 1;
            boolean bothSlots = lookupHas(mgr, sp);
            if (idSlot && bothSlots && inSection(sp)) return true;
            if (idSlot && !bothSlots) UUID_LOST.incrementAndGet();
            Object lookup = get(mgr, "f_157494_", "visibleEntityStorage");
            if (!(lookup instanceof EntityLookup<?> raw)) return false;
            @SuppressWarnings("unchecked")
            EntityLookup<Entity> table = (EntityLookup<Entity>) raw;
            Object byId = get(table, "f_156807_", "byId");
            Object byUuid = get(table, "f_156808_", "byUuid");
            if (byId instanceof Map<?, ?> m) {
                @SuppressWarnings("unchecked")
                Map<Integer, Entity> typed = (Map<Integer, Entity>) m;
                typed.put(Integer.valueOf(sp.getId()), sp);
            }
            if (byUuid instanceof Map<?, ?> m) {
                @SuppressWarnings("unchecked")
                Map<UUID, Entity> typed = (Map<UUID, Entity>) m;
                typed.put(sp.getUUID(), sp);
            }
            // 已知 UUID 集合同样补回（否则下一次真正 add 会被判"重复"）
            Object known = get(mgr, "f_157491_", "knownUuids");
            if (known instanceof it.unimi.dsi.fastutil.longs.LongSet set) {
                set.add(sp.getUUID().getMostSignificantBits());
                set.add(sp.getUUID().getLeastSignificantBits());
            }
            // 【修665b】段容器：选择器 at e / 各种按 AABB 的实体查询走的是
            //   EntitySectionStorage.f_156852_(Long2ObjectMap) -> EntitySection.f_156827_(ClassInstanceMultiMap)，
            //   不是 byId。只补 byId 会出现"forge entity list 搜得到、at e 搜不到"（2026-11-06 22:29 局实测）。
            boolean sectionOk = ensureSection(mgr, sp);
            // 以**两张表**为判据；被占(T==2) 或只补上一张都不算成功
            boolean ok = slotState(mgr, sp) == 1 && lookupHas(mgr, sp);
            if (ok) {
                REPUTS.incrementAndGet();
                if (sectionOk) SECTION_PUTS.incrementAndGet();
            }
            return ok && sectionOk;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.ensureStored", t);
            return false;
        }
    }



    /**
     * 【修666】把"取用器"和"实体管理器自己维护的表"重新对齐。
     *
     * <p>为什么：{@code ServerLevel.getEntity(int/UUID)} 全部走
     * {@code entityManager.f_157496_（LevelEntityGetterAdapter）}，而适配器里另存着两份引用
     * （{@code f_156940_ visibleEntities} / {@code f_156941_ sectionStorage}）。
     * 管理器自己的 {@code add/remove/startTracking} 用的是 {@code f_157494_}。
     * 一旦有人把 {@code f_157494_} 换成另一份新表（或反过来改适配器），
     * **我们往管理器表里补得再满，{@code getEntity()} 也永远返回 null** ——
     * 这正是 2026-11-07 21:25 局 {@code 世界=false + 占0 + 换0 + 段7 + 表7 之后不再增长} 的形状。
     * 这里只改引用，不碰实体：不 new 实体、不换 UUID、不重新加入世界。
     */
    private static boolean ensureGetter(Object mgr) {
        try {
            Object lookup = get(mgr, "f_157494_", "visibleEntityStorage");
            Object sections = get(mgr, "f_157495_", "sectionStorage");
            Object getter = get(mgr, "f_157496_", "entityGetter");
            if (lookup == null || getter == null) return true;
            if (!(getter instanceof net.minecraft.world.level.entity.LevelEntityGetterAdapter<?>)) {
                // 不是原版适配器（被换成了别的实现）：不去猜它的内部结构，交给逐项自证暴露
                return false;
            }
            Field nearLookup = field(getter.getClass(), "f_156940_", "visibleEntities");
            Field nearSections = field(getter.getClass(), "f_156941_", "sectionStorage");
            if (nearLookup == null) return false;
            boolean ok = true;
            Object curLookup = nearLookup.get(getter);
            if (curLookup != lookup) {
                nearLookup.set(getter, lookup);
                GETTER_FIXES.incrementAndGet();
                last = "取用器表对回管理器表（" + (curLookup == null ? "null" : "另一份") + "→同一份）";
                ok = nearLookup.get(getter) == lookup;
            }
            if (nearSections != null && sections != null) {
                Object curSections = nearSections.get(getter);
                if (curSections != sections) {
                    nearSections.set(getter, sections);
                    GETTER_FIXES.incrementAndGet();
                    ok = ok && nearSections.get(getter) == sections;
                }
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.ensureGetter", t);
            return false;
        }
    }

    /** 槽位检查：0=空 1=同一实例 2=被别的对象占（占住时把类名记到 taker）。 */
    private static int slotState(Object mgr, net.minecraft.world.entity.Entity sp) {
        try {
            Object lookup = get(mgr, "f_157494_", "visibleEntityStorage");
            if (lookup == null) return 0;
            Object byId = get(lookup, "f_156807_", "byId");
            if (!(byId instanceof java.util.Map<?, ?> m)) return 0;
            Object cur = m.get(Integer.valueOf(sp.getId()));
            if (cur == null) return 0;
            if (cur == sp) return 1;
            try {
                taker = cur.getClass().getName();
            } catch (Throwable ignored) {
                taker = "?";
            }
            TAKEN.incrementAndGet();
            return 2;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.slotState", t);
            return 0;
        }
    }

    /** Read-only: are BOTH byId and byUuid holding the SAME instance (no getEntity filtering)? */
    private static boolean lookupHas(Object mgr, net.minecraft.world.entity.Entity sp) {
        try {
            Object lookup = get(mgr, "f_157494_", "visibleEntityStorage");
            if (lookup == null) return false;
            Object byId = get(lookup, "f_156807_", "byId");
            Object byUuid = get(lookup, "f_156808_", "byUuid");
            boolean idOk = byId instanceof java.util.Map<?, ?> m && m.get(Integer.valueOf(sp.getId())) == sp;
            boolean uuidOk = byUuid instanceof java.util.Map<?, ?> m2 && m2.get(sp.getUUID()) == sp;
            return idOk && uuidOk;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.lookupHas", t);
            return false;
        }
    }
    /** 段存储：把同一实例放回它所在区块的 EntitySection（选择器查询的数据源）。 */
    private static boolean ensureSection(Object mgr, net.minecraft.world.entity.Entity sp) {
        try {
            Object storage = get(mgr, "f_157495_", "sectionStorage");
            if (storage == null) return false;
            Object sections = get(storage, "f_156852_", "sections");
            if (sections == null) return false;
            long key = net.minecraft.core.SectionPos.asLong(
                    net.minecraft.core.SectionPos.blockToSectionCoord(sp.getBlockX()),
                    net.minecraft.core.SectionPos.blockToSectionCoord(sp.getBlockY()),
                    net.minecraft.core.SectionPos.blockToSectionCoord(sp.getBlockZ()));
            Object section = null;
            if (sections instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> byKey) {
                section = byKey.get(key);
            } else if (sections instanceof java.util.Map<?, ?> m) {
                section = m.get(Long.valueOf(key));
            }
            if (section == null) {
                // 该段不存在：走原版取段（会建段 + 登记 sectionIds），再放实体
                Object created = null;
                try {
                    created = storage.getClass().getMethod("m_156893_", long.class).invoke(storage, key);
                } catch (Throwable ignored) {
                    created = null;
                }
                if (created == null) return false;
                section = created;
            }
            Object holder = get(section, "f_156827_", "storage");
            if (holder instanceof net.minecraft.util.ClassInstanceMultiMap cmm) {
                // 对手可把 storage 换成“add 恒返回 false”的代理；直接 add 后即使表面不抛异常，
                // at @e 仍读不到。先尝试正常入口，失败时只替换这一节的多映射容器，
                // 保留其它实体并写入同一个实例；绝不创建/替换实体本身。
                @SuppressWarnings("unchecked")
                java.util.Collection<net.minecraft.world.entity.Entity> typed =
                        (java.util.Collection<net.minecraft.world.entity.Entity>) (java.util.Collection<?>) cmm;
                if (!containsIdentity(cmm, sp)) typed.add(sp);
                if (containsIdentity(cmm, sp)) return true;
                return replaceSectionStorage(section, cmm, sp);
            }
            if (holder instanceof java.util.Collection<?> col) {
                @SuppressWarnings("unchecked")
                java.util.Collection<net.minecraft.world.entity.Entity> typed =
                        (java.util.Collection<net.minecraft.world.entity.Entity>) col;
                if (!containsIdentity(col, sp)) typed.add(sp);
                return containsIdentity(col, sp);
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.ensureSection", t);
            return false;
        }
    }



    /** 按实例身份检查，避免代理容器重写 equals/contains 后给出假阳性。 */
    private static boolean containsIdentity(Object values, net.minecraft.world.entity.Entity sp) {
        try {
            if (!(values instanceof java.lang.Iterable<?> it)) return false;
            for (Object value : it) if (value == sp) return true;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.containsIdentity", t);
        }
        return false;
    }

    /**
     * 代理把 ClassInstanceMultiMap.add 静默拒绝时，换回原版同类容器；只换容器，不换实体。
     * 这条路径专门覆盖“实体表有、EntitySection 没有”的 at @e 缺口。
     */
    private static boolean replaceSectionStorage(Object section,
                                                  net.minecraft.util.ClassInstanceMultiMap old,
                                                  net.minecraft.world.entity.Entity sp) {
        try {
            Class<?> base = null;
            for (String name : new String[]{"f_13528_", "baseClass", "key"}) {
                try {
                    Field f = field(old.getClass(), name);
                    Object v = f == null ? null : f.get(old);
                    if (v instanceof Class<?>) { base = (Class<?>) v; break; }
                } catch (Throwable ignored) { /* 允许：代理字段不可读时换下一个候选名 */ }
            }
            if (base == null) return false;
            net.minecraft.util.ClassInstanceMultiMap fresh =
                    new net.minecraft.util.ClassInstanceMultiMap(base);
            java.util.Collection<?> all = null;
            for (String name : new String[]{"getAllInstances", "m_13532_"}) {
                try {
                    java.lang.reflect.Method m = old.getClass().getMethod(name);
                    Object v = m.invoke(old);
                    if (v instanceof java.util.Collection<?> c) { all = c; break; }
                } catch (Throwable ignored) { /* 允许：代理字段不可读时换下一个候选名 */ }
            }
            if (all != null) {
                for (Object value : all) {
                    if (value != sp) fresh.add(value);
                }
            }
            fresh.add(sp);
            java.lang.reflect.Field storage = field(section.getClass(), "f_156827_", "storage");
            if (storage == null) return false;
            storage.set(section, fresh);
            return containsIdentity(fresh, sp);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.replaceSectionStorage", t);
            return false;
        }
    }

    /** 只读：该段容器里有没有这个实例。 */
    private static boolean containsIn(Object section, net.minecraft.world.entity.Entity sp) {
        try {
            Object holder = get(section, "f_156827_", "storage");
            return containsIdentity(holder, sp);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.containsIn", t);
            return false;
        }
    }

    /** 只读：在全部段里找这个实例（治"被传送后按旧坐标找不到"）。 */
    private static boolean scanSections(Object sections, net.minecraft.world.entity.Entity sp) {
        try {
            if (sections instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> byKey) {
                for (Object v : byKey.values()) {
                    if (containsIn(v, sp)) return true;
                }
                return false;
            }
            if (sections instanceof java.util.Map<?, ?> m) {
                for (Object v : m.values()) {
                    if (containsIn(v, sp)) return true;
                }
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.scanSections", t);
            return false;
        }
    }

    /** 只读判定：这个实体是否在该区块段的 EntitySection 里（选择器查询的数据源）。 */
    public static boolean inSection(net.minecraft.world.entity.Entity sp) {
        try {
            if (sp == null || sp.level() == null) return false;
            net.minecraft.world.level.Level level = sp.level();
            if (!(level instanceof net.minecraft.server.level.ServerLevel)) return false;
            Object mgr = get(level, "f_143244_", "entityManager");
            Object storage = get(mgr, "f_157495_", "sectionStorage");
            Object sections = get(storage, "f_156852_", "sections");
            if (sections == null) return false;
            long key = net.minecraft.core.SectionPos.asLong(
                    net.minecraft.core.SectionPos.blockToSectionCoord(sp.getBlockX()),
                    net.minecraft.core.SectionPos.blockToSectionCoord(sp.getBlockY()),
                    net.minecraft.core.SectionPos.blockToSectionCoord(sp.getBlockZ()));
            Object section = null;
            if (sections instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> byKey) {
                section = byKey.get(key);
            } else if (sections instanceof java.util.Map<?, ?> m) {
                section = m.get(Long.valueOf(key));
            }
            if (section != null && containsIn(section, sp)) return true;
            // 坐标段里没有：可能被传送过 ⇒ 全段扫描（不新增任何东西，只读）
            return scanSections(sections, sp);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderAnchor.inSection", t);
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "｜锚=表" + REPUTS.get() + "/列" + RELISTS.get() + "/段" + SECTION_PUTS.get() + "/血" + RESTORES.get()
                + "/占" + TAKEN.get() + ":" + taker + "/换" + SWAPS.get()
                + "/移" + REMOVAL_STUCK.get() + ":清" + UNSTUCK.get() + ":U失" + UUID_LOST.get()
                + ":器" + GETTER_FIXES.get()
                + "（" + ids + "｜" + last + "）";
    }

    /**
     * 单实例的"哪里丢了"逐项自证（修666）。
     *
     * <p>为什么需要它：旧自证行只有 {@code 世界=false} 一个布尔，而它合了四个条件
     * （{@code isRemoved} / byId / byUuid / 段容器）。2026-11-07 21:25 局把 {@code 占0}/{@code 段7}/{@code 名单=true}
     * 全排除了，只剩 {@code isRemoved} 和"适配器指向"两个嫌疑人，却因为只有一个布尔而无从下手。
     */
    public static String where(net.minecraft.server.level.ServerPlayer sp) {
        StringBuilder sb = new StringBuilder();
        try {
            Entity.RemovalReason r = removalReasonOf(sp);
            sb.append("移=").append(r == null ? "无" : r.name());
        } catch (Throwable t) {
            sb.append("移=?");
        }
        try {
            sb.append("/id表=").append(sp.level().getEntity(sp.getId()) == sp);
        } catch (Throwable t) {
            sb.append("/id表=?");
        }
        try {
            sb.append("/uuid表=").append(sp.serverLevel().getEntity(sp.getUUID()) == sp);
        } catch (Throwable t) {
            sb.append("/uuid表=?");
        }
        try {
            sb.append("/段=").append(inSection(sp));
        } catch (Throwable t) {
            sb.append("/段=?");
        }
        return sb.toString();
    }
}
