package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修704】**段回调闸**：我方实体的 {@code levelCallback} 只准原版登记回调（或 NULL）。
 *
 * <h2>为什么（11-14 01:56 局实证）</h2>
 * <pre>
 *   01:56:27 假玩家写前拦截：detach id=5 … caller=<第三方模组>.第三方死亡回调
 * </pre>
 * 对手模组把归零兽的 {@code Entity.levelCallback}（SRG {@code f_146801_}）换成了**自己持有的**
 * {@code 第三方死亡回调}，然后在回调里直接调 {@code EntityLookup.remove/EntityTickList.remove} 摘表。
 * 这条路径**不经过** {@code remove/setRemoved}，所以修702/703 的方法闸与表闸都挡不到；结果就是
 * “每 0.3–0.5s 被摘一次 → 我们再拉回一次”的死循环（该局 656 次字段清零 / 251 次重加）。
 *
 * <h2>判据（只保护我方实体，普通实体一条都不碰）</h2>
 * <ol>
 *   <li>回调 == {@link EntityInLevelCallback#NULL} ⇒ 放行（生成/摘除的正常中间态）；</li>
 *   <li>回调类名是 {@code net.minecraft.world.level.entity.*$Callback} 且**不是包名伪装**
 *       （{@link ClassOrigin#disguised}）⇒ 放行；</li>
 *   <li>其它 ⇒ 拒绝，并在 {@code HolderWardEntityMixin} 里留一行“回调类 + 调用者”。</li>
 * </ol>
 * 另提供**存量修复**：对手若已把回调装上了，用原版管理器的 {@code $Callback} 重新绑一个（读回自证）。
 */
public final class CallbackGuard {

    /** 判定次数。 */
    public static final AtomicLong CHECKED = new AtomicLong();
    /** 拒绝次数（= 拦住多少次“换回调”）。 */
    public static final AtomicLong REJECTED = new AtomicLong();
    /** 存量修复成功/失败。 */
    public static final AtomicLong REPAIRED = new AtomicLong();
    public static final AtomicLong REPAIR_FAIL = new AtomicLong();
    /** 最近一次动作（自证行）。 */
    private static volatile String last = "-";

    /** {@code Entity.levelCallback}（SRG {@code f_146801_}）。 */
    private static volatile Field CALLBACK_FIELD;
    private static volatile boolean FIELD_RESOLVED;

    private CallbackGuard() {
    }

    /** 该实体是不是“我方受保护实体”（归零兽/剑御傀儡/假人/真·假玩家）。 */
    public static boolean isProtected(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            // 【只排除自己】显式攻击目标不受「我方实体回调保护」约束者外的拦截。
            if (AttackScope.isAttackTarget(e)) {
                return false;
            }
            String cn = e.getClass().getName();
            if (cn.startsWith("com.terminalbane.")) {
                return true;
            }
            // 只有“玩家类”才可能是真·假玩家：非玩家直接放行，别为每个实体做名字指纹
            if (e instanceof net.minecraft.world.entity.player.Player) {
                return FakeHolderSpawner.isOurs(e);
            }
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.isProtected", t);
        }
        return false;
    }

    /**
     * 这次 {@code setLevelCallback} 要不要放行。
     *
     * @return true = 放行；false = 取消（调用方必须 {@code ci.cancel()}）
     */
    public static boolean accept(Entity self, EntityInLevelCallback callback) {
        try {
            if (!isProtected(self)) {
                return true;
            }
            CHECKED.incrementAndGet();
            if (callback == null || callback == EntityInLevelCallback.NULL) {
                return true;
            }
            String n = callback.getClass().getName();
            if (isVanillaCallback(callback)) {
                return true;
            }
            REJECTED.incrementAndGet();
            last = "拒绝 " + n + " ⇒ " + (self.getClass().getSimpleName());
            return false;
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.accept", t);
            return true; // 判据异常按放行：宁漏一次，不把生成/卸载链卡死
        }
    }

    /** 回调类是否原版登记回调（包名 + 伪装双重判据）。 */
    public static boolean isVanillaCallback(Object callback) {
        try {
            if (callback == null) {
                return false;
            }
            String n = callback.getClass().getName();
            if (!n.startsWith("net.minecraft.world.level.entity.") || !n.contains("$Callback")) {
                return false;
            }
            return !ClassOrigin.disguised(n, callback.getClass());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 实体当前 {@code levelCallback} 的类名（读不到写 null）。 */
    public static String callbackClass(Entity e) {
        try {
            Object cb = callback(e);
            return cb == null ? "null" : cb.getClass().getName();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 实体当前回调是否原版（NULL 视为正常）。 */
    public static boolean callbackOk(Entity e) {
        try {
            Object cb = callback(e);
            return cb == null || cb == EntityInLevelCallback.NULL || isVanillaCallback(cb);
        } catch (Throwable t) {
            return true; // 读不到按正常处理：别把“我们不会看”当成“对手在动手”
        }
    }

    /** 读 {@code levelCallback} 字段。 */
    public static Object callback(Entity e) {
        try {
            Field f = callbackField();
            return e == null || f == null ? null : f.get(e);
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.callback", t);
            return null;
        }
    }

    /**
     * 存量修复：把实体重新绑到**原版管理器的 $Callback**（对手已经装上的情况）。
     *
     * @param manager        该维度的实体管理器（{@code PersistentEntitySectionManager}）
     * @param sectionStorage 同一管理器的 {@code EntitySectionStorage}
     * @return true = 现在回调是原版的（读回自证）
     */
    public static boolean repair(Object manager, Object sectionStorage, Entity e) {
        try {
            if (manager == null || sectionStorage == null || e == null) {
                REPAIR_FAIL.incrementAndGet();
                last = "修复失败：缺管理器/段容器";
                return false;
            }
            // 【修729】“回调是原版类”不等于“回调记的段是对的”。
            //   16:27:50 局实证：对手模组把客户端副本 moveTo(-999) 后，原版 $Callback 的
            //   currentSection 仍指着 SectionPos{-63,-63,-63}；旧判据只看类名 ⇒ 永不重绑，
            //   实体每帧 onMove 都报 "wasn't found in section ... (moving to ...)" 数百次。
            if (callbackOk(e) && sectionMatches(callback(e), e, sectionStorage)) {
                return true;
            }
            Object cb = newVanillaCallback(manager, sectionStorage, e);
            if (cb == null) {
                REPAIR_FAIL.incrementAndGet();
                last = "修复失败：造不出原版回调";
                return false;
            }
            e.setLevelCallback((EntityInLevelCallback) cb);
            boolean ok = callbackOk(e) && sectionMatches(callback(e), e, sectionStorage);
            if (ok) {
                REPAIRED.incrementAndGet();
                last = "已写回 " + cb.getClass().getName();
            } else {
                REPAIR_FAIL.incrementAndGet();
                last = "写回后仍非原版/段不对";
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.repair", t);
            REPAIR_FAIL.incrementAndGet();
            return false;
        }
    }

    /**
     * 【修729】回调里记的段是否还等于实体当前所在段。
     *
     * <p>PersistentEntitySectionManager$Callback 的字段是 {@code f_157610_/f_157611_}；
     * TransientEntitySectionManager$Callback 是 {@code f_157669_/f_157670_}。
     * 取不到段（实体未加载）或取不到字段（未知回调形态）时按“对”处理，避免每 tick 空转重绑。
     */
    private static boolean sectionMatches(Object cb, Entity e, Object sectionStorage) {
        try {
            if (cb == null || cb == EntityInLevelCallback.NULL || e == null) {
                return false;   // 还没绑：需要重绑
            }
            Field keyF = fieldOf(cb.getClass(), "f_157669_", "f_157610_", "currentSectionKey");
            Field secF = fieldOf(cb.getClass(), "f_157670_", "f_157611_", "currentSection");
            if (keyF == null && secF == null) {
                return true;
            }
            // 以 key 为准：真实运行期 getOrCreateSection(同一 key) 返回同一段；测试桩每次都 new，
            // 比对象身份会把“段没变”误判成“段变了”。只有拿不到 key 字段时才退化为对象身份比较。
            if (keyF != null) {
                return keyF.getLong(cb) == net.minecraft.core.SectionPos.asLong(e.blockPosition());
            }
            Object section = sectionOf(sectionStorage, e);
            if (section == null) {
                return true;
            }
            return secF.get(cb) == section;
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.sectionMatches", t);
            return true;
        }
    }

    private static Field fieldOf(Class<?> owner, String... names) {
        try {
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
                for (String n : names) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f;
                    } catch (NoSuchFieldException ignored) {
                        /* 换下一个候选名/上一层 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.fieldOf", t);
        }
        return null;
    }

    /** 造一个原版 {@code $Callback}（服务端/客户端管理器同形，构造器都含 outer 实例）。 */
    private static Object newVanillaCallback(Object manager, Object sectionStorage, Entity e) {
        try {
            Class<?> cbClass = vanillaCallbackClass(manager);
            if (cbClass == null) {
                return null;
            }
            Object section = sectionOf(sectionStorage, e);
            if (section == null) {
                return null;
            }
            long key = net.minecraft.core.SectionPos.asLong(e.blockPosition());
            for (Constructor<?> c : cbClass.getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 4 && p[0].isInstance(manager) && p[1].isInstance(e)
                        && (p[2] == long.class || p[2] == Long.class)) {
                    c.setAccessible(true);
                    return c.newInstance(manager, e, Long.valueOf(key), section);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.newCallback", t);
        }
        return null;
    }

    private static Class<?> vanillaCallbackClass(Object manager) {
        try {
            String mn = manager.getClass().getName();
            String base = "net.minecraft.world.level.entity.PersistentEntitySectionManager$Callback";
            if (mn.startsWith("net.minecraft.world.level.entity.PersistentEntitySectionManager")) {
                return Class.forName(base);
            }
            String transientBase = "net.minecraft.world.level.entity.TransientEntitySectionManager$Callback";
            if (mn.startsWith("net.minecraft.world.level.entity.TransientEntitySectionManager")) {
                return Class.forName(transientBase);
            }
            return Class.forName(base); // 未知管理器：先试服务端形态，构造器匹配失败会返回 null
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.callbackClass", t);
            return null;
        }
    }

    /** 【修729】按段存储类缓存取段方法：repair 现在每 tick/每帧都会核段，不能每次扫 getMethods。 */
    private static final Map<Class<?>, Method> SECTION_METHOD = new ConcurrentHashMap<Class<?>, Method>();
    private static final Set<Class<?>> SECTION_METHOD_ABSENT = ConcurrentHashMap.newKeySet();

    private static Object sectionOf(Object sectionStorage, Entity e) {
        try {
            if (sectionStorage == null || e == null) {
                return null;
            }
            long key = net.minecraft.core.SectionPos.asLong(e.blockPosition());
            Class<?> sc = sectionStorage.getClass();
            Method cached = SECTION_METHOD.get(sc);
            if (cached == null && !SECTION_METHOD_ABSENT.contains(sc)) {
                Method byShape = null;
                for (Method m : sc.getMethods()) {
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length != 1 || (p[0] != long.class && p[0] != Long.class)) {
                        continue;
                    }
                    String name = m.getName();
                    // ① Mojmap 名能对上就优先（测试桩/开发环境）：getOrCreateSection(long) / getSection(long)
                    if (name.startsWith("getOrCreate") || name.startsWith("getSection")) {
                        try {
                            Object v = m.invoke(sectionStorage, Long.valueOf(key));
                            if (v != null) {
                                return v;
                            }
                        } catch (Throwable t) {
                            SilentWatch.note("CallbackGuard.sectionName", t);
                        }
                    }
                    // ② 【修709】运行期是 SRG（m_156894_ 之类）——反射字符串不 remap，按名字永远找不到。
                    //   改按“参数 long、返回 EntitySection 形状”兜底匹配，不依赖方法名。
                    if (byShape == null && m.getReturnType() != void.class
                            && m.getReturnType().getName().contains("EntitySection")) {
                        byShape = m;
                    }
                }
                if (byShape != null) {
                    byShape.setAccessible(true);
                    SECTION_METHOD.put(sc, byShape);
                    cached = byShape;
                } else {
                    SECTION_METHOD_ABSENT.add(sc);
                }
            }
            if (cached != null) {
                return cached.invoke(sectionStorage, Long.valueOf(key));
            }
        } catch (Throwable t) {
            SilentWatch.note("CallbackGuard.section", t);
        }
        return null;
    }

    private static Field callbackField() {
        if (FIELD_RESOLVED) {
            return CALLBACK_FIELD;
        }
        synchronized (CallbackGuard.class) {
            if (FIELD_RESOLVED) {
                return CALLBACK_FIELD;
            }
            try {
                for (Class<?> c = Entity.class; c != null && c != Object.class; c = c.getSuperclass()) {
                    for (String n : new String[]{"levelCallback", "f_146801_"}) {
                        try {
                            Field f = c.getDeclaredField(n);
                            f.setAccessible(true);
                            CALLBACK_FIELD = f;
                            break;
                        } catch (NoSuchFieldException ignored) {
                            /* 换下一个候选名/上一层 */
                        }
                    }
                    if (CALLBACK_FIELD != null) {
                        break;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("CallbackGuard.field", t);
            }
            FIELD_RESOLVED = true;
            return CALLBACK_FIELD;
        }
    }

    /** 一行摘要（归零兽账本/GuardPulse 用）。 */
    public static String line() {
        return "段回调=判" + CHECKED.get() + "/拒" + REJECTED.get()
                + "/修" + REPAIRED.get() + "/修败" + REPAIR_FAIL.get()
                + (last.equals("-") ? "" : "（" + last + "）");
    }
}
