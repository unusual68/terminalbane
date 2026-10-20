package com.terminalbane.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.List;

/**
 * 【修626-W · D1】**剥掉对手实体类的死亡链覆写**（让原版实现接手）。
 *
 * <p><b>为什么必须"删方法"而不是"封印"</b>：对手的实体类（实证
 * {@code net.minecraft.FantasyBoundary.entity.yukari.Yukari}）**直接覆写**了整条死亡链：
 * {@code hurt / actuallyHurt / setHealth / getHealth / die / remove(RemovalReason) / kill /
 * isAlive / isDeadOrDying}。若把这些方法"封印成返回默认值"，{@code hurt} 会变成"返回 false
 * **且不调 super**"⇒ **反而永远免伤**。正确做法是把覆写**整段删掉**，让调用落到
 * {@code LivingEntity}/{@code Entity} 的**原版实现**上 —— 这样"打不死"的根就断了。
 *
 * <p><b>只删这几个方法**（其余一律不碰）**：不碰构造函数、不碰 {@code tick}、不碰 NBT/网络序列化，
 * 否则会把实体玩坏（渲染/存档/同步全崩）。
 *
 * <p>命中判据：类名 contains {@code stripOverrides} 里任一条（默认点名 57 号那种对手实体类）；
 * 且**来源必须在 mods/ 或可写目录**（防误伤原版类）。
 * 台账 tag {@code stripOverrides}；日志（限次）一行说明删了哪几个。
 */
final class OverrideStripper {

    /** 【修626-W】要剥的死亡链方法（SRG 名；实证取自对手实体类的 javap 输出）。 */
    static final String[] DEATH_CHAIN = {
            "m_6469_",   // hurt(DamageSource, float): boolean
            "m_6475_",   // actuallyHurt(DamageSource, float): void
            "m_21153_",  // setHealth(float): void
            "m_21223_",  // getHealth(): float
            "m_6667_",   // die(DamageSource): void
            "m_142687_", // remove(Entity.RemovalReason): void
            "m_6074_",   // kill(): void
            "m_6084_",   // isAlive(): boolean
            "m_21224_"   // isDeadOrDying(): boolean
    };

    private OverrideStripper() {
    }

    /** 这个类是否要剥覆写：① 显式点名；② 【修626-AB】**自动点名** —— 点名对手 jar 里、且**继承原版实体**的类。 */
    static boolean wanted(AgentConfig cfg, String slash, byte[] bytes) {
        try {
            if (cfg == null || slash == null) {
                return false;
            }
            if (cfg.stripOverrides != null) {
                for (String p : cfg.stripOverrides) {
                    if (p != null && p.length() > 3 && slash.contains(p)) {
                        return true;
                    }
                }
            }
            // 【修626-AB】自动点名：不用人手写类名 —— 只要是"点名对手"的 jar 里、父类是原版实体的类，
            //   它就是对手的实体类（死亡链覆写正是它"打不死"的根）。非实体类一律不碰。
            if (!cfg.stripOverridesAuto) {
                return false;
            }
            String dot = slash.replace('/', '.');
            if (!cfg.drillCovers(dot)) {
                return false;
            }
            String sup = superNameOf(bytes);
            return sup != null && sup.startsWith("net/minecraft/world/entity/");
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 取父类内部名（廉价：只读类头）。 */
    private static String superNameOf(byte[] in) {
        try {
            return in == null ? null : new ClassReader(in).getSuperName();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 执行剥离；返回新字节（没删到任何方法则返回 null = 无需改写）。 */
    static byte[] strip(String slash, byte[] in) {
        if (in == null || in.length == 0) {
            return null;
        }
        try {
            // 【修626-CS · 2026-10-12】★缓冲区/类名一致性自检★
            //   实机疑点：日志里出现过 `[修626-W D1 剥覆写] net.minecraft.FantasyBoundary.util.YukariList
            //   删掉死亡链覆写 9 个 ⇒ [m_6074_…]`，但那个类**根本没有**这些方法（javap 实证：只有
            //   register/unregister/updateBackup/getTrackedBackup/hasBackupForUUID）。
            //   要么是字节与类名错配（并发/缓存），要么是上报口径错。无论是哪种，都说明
            //   "我们对某个类动了手"这句话可能不成立 —— 所以这里加一道硬校验：
            //   字节里自报的类名与调用方给的类名不一致 ⇒ **拒绝改写 + 记台账**，绝不改错类。
            ClassReader cr0 = new ClassReader(in);
            String self = cr0.getClassName();
            if (slash != null && self != null && !slash.equals(self)) {
                AgentLog.warn("[修626-CS 缓冲区错配] D1 收到 className=" + slash.replace('/', '.')
                        + "，但字节里自报的类是 " + self.replace('/', '.') + " ⇒ 拒绝改写（防「改错类」）");
                ActionLedger.record("stripMismatch", slash.replace('/', '.') + "｜字节内类=" + self.replace('/', '.'));
                return null;
            }
            final List<String> removed = new ArrayList<String>();
            ClassWriter cw = new ClassWriter(cr0, 0);
            cr0.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String desc,
                                                                   String sig, String[] ex) {
                    for (int i = 0; i < DEATH_CHAIN.length; i++) {
                        if (DEATH_CHAIN[i].equals(name)) {
                            removed.add(name + desc);
                            return null;   // ★ 删掉这个覆写（调用将落到原版实现）
                        }
                    }
                    return super.visitMethod(access, name, desc, sig, ex);
                }
            }, 0);
            if (removed.isEmpty()) {
                return null;
            }
            byte[] out = cw.toByteArray();
            AgentLog.warn("[修626-W D1 剥覆写] " + slash.replace('/', '.') + " 删掉死亡链覆写 "
                    + removed.size() + " 个 ⇒ " + removed + "（调用落到原版实现：它不再能自己宣布「不死」）");
            ActionLedger.record("stripOverrides", slash.replace('/', '.') + " ⇒ 删 " + removed);
            return out;
        } catch (Throwable t) {
            AgentLog.warn("[修626-W D1 剥覆写] " + slash + " 失败（保持原字节）：" + t);
            return null;
        }
    }
}
