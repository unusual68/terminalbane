package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1220】【20261226 v2】实体表关键字段**统一清单 + 只读自检**。
 *
 * <p>清单 = 三份并集（共 39 条，按 1.20.1 / Forge 47.4.20 实测核对）：
 * <ol>
 *   <li>某外部实现 3.8.2 v6 的 {@code coremod/FieldTableTargets}（33 条，TABLE_VERSION=ya44-4.4/33records）；</li>
 *   <li>TB 原有 17 条（修1220 首版）；</li>
 *   <li>TB 已有关联/保护、但前两份没列的 4 条：ServerLevel#f_143244_（entityManager）、
 *       ClientLevel#f_171631_（entityStorage）、TransientEntitySectionManager#f_157640_（entityGetter）、
 *       PersistentEntitySectionManager#f_157498_（chunkLoadStatuses）。</li>
 * </ol>
 *
 * <p><b>2026-12-26 实测纠错（依据 forge-1.20.1-47.4.20-srg.jar 的 javap 字段表 +
 * build-mod/build/createMcpToSrg/output.tsrg 的 mojmap↔SRG 对照；不要盲改）：</b>
 * <ul>
 *   <li>某外部实现 记 {@code ClientLevel#f_171630_} = TransientEntitySectionManager；实测是
 *       <b>EntityTickList</b>（tickingEntities）。TransientEntitySectionManager 是
 *       {@code ClientLevel#f_171631_}（entityStorage）。本清单用 EntityTickList。</li>
 *   <li>某外部实现 记 {@code TransientEntitySectionManager#f_157639_} = Int2ObjectMap；实测是
 *       <b>LongSet</b>（tickingChunks）。Int2ObjectMap 是 {@code EntityTickList} 的
 *       f_156903_/f_156904_/f_156905_ 与 {@code EntityLookup#f_156807_}。本清单用 LongSet。</li>
 *   <li>旧注释把 {@code PersistentEntitySectionManager#f_157499_} 写成 knownUuids；实测
 *       f_157499_ = <b>chunksToUnload</b>（LongSet），knownUuids 是 <b>f_157491_</b>（Set&lt;UUID&gt;），
 *       f_157497_ 仍是 chunkVisibility（Long2ObjectMap）、f_157496_ 是 entityGetter（LevelEntityGetter）。</li>
 *   <li>某外部实现 旧描述符里 {@code ClientLevel#partEntities} 是 Forge 补丁字段（无 SRG 名），实测类型
 *       Int2ObjectMap，照旧保留。</li>
 * </ul>
 *
 * <p>第 4 列语义：{@code "W"} = TB 接管项（原版/Forge 里仍是 final 会妨碍直写，按旧版报异常）；
 * {@code "R"} = 只读登记项（原版就是 final/private final，final 属正常，不报异常；只核对"字段还在 + 类型没变"）。
 * 新并入的清单项一律按 R 登记，不改变 TB 原 17 条 W 项的判定口径。
 *
 * <p>本类只做**登记 + 只读自检**，不改行为：真正的回填/保护仍走各业务类。
 * 类找不到 / 字段不存在只把该项标"缺失"，不抛异常、不阻断 tick。
 */
public final class EntityTableFields {

    /** 关键字段：目标类名 | 字段名(SRG) | 期望类型简名 | 模式(W=接管 / R=只读登记)。 */
    private static final String[][] FIELDS = {
            // ===== 一、TB 原清单（17 条，W：接管语义，保持旧口径）=====
            {"net.minecraft.server.level.ServerLevel", "f_143243_", "EntityTickList", "W"},
            {"net.minecraft.server.level.ServerLevel", "f_143246_", "Set", "W"},
            {"net.minecraft.client.multiplayer.ClientLevel", "f_171630_", "EntityTickList", "W"},
            {"net.minecraft.client.multiplayer.ClientLevel", "partEntities", "Int2ObjectMap", "W"},
            {"net.minecraft.world.level.entity.TransientEntitySectionManager", "f_157637_", "EntityLookup", "W"},
            {"net.minecraft.world.level.entity.TransientEntitySectionManager", "f_157638_", "EntitySectionStorage", "W"},
            {"net.minecraft.world.level.entity.TransientEntitySectionManager", "f_157639_", "LongSet", "W"},
            {"net.minecraft.world.level.entity.TransientEntitySectionManager", "f_157636_", "LevelCallback", "W"},
            {"net.minecraft.world.level.entity.EntitySectionStorage", "f_156852_", "Long2ObjectMap", "W"},
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157494_", "EntityLookup", "W"},
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157495_", "EntitySectionStorage", "W"},
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157491_", "Set", "W"},
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157500_", "Queue", "W"},
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157492_", "LevelCallback", "W"},
            // 【修1150】读路径适配器：getAllEntities() 走的就是它
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157496_", "LevelEntityGetter", "W"},
            // 【修1150】f_157497_ 是 chunkVisibility（Long2ObjectMap）；knownUuids 是 f_157491_；
            //   f_157499_ 是 chunksToUnload（LongSet）。旧注释把 f_157499_ 误写成 knownUuids，这里一并更正。
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157497_", "Long2ObjectMap", "W"},
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157499_", "LongSet", "W"},

            // ===== 二、某外部实现 FieldTableTargets 独有项（18 条，R：只读登记）=====
            {"net.minecraft.world.level.entity.EntityLookup", "f_156807_", "Int2ObjectMap", "R"},
            {"net.minecraft.world.level.entity.EntityLookup", "f_156808_", "Map", "R"},
            {"net.minecraft.world.level.entity.EntitySection", "f_156827_", "ClassInstanceMultiMap", "R"},
            {"net.minecraft.server.level.ChunkMap", "f_140132_", "LongSet", "R"},
            {"net.minecraft.server.level.ChunkMap", "f_140150_", "Int2ObjectMap", "R"},
            {"net.minecraft.server.level.ChunkMap", "f_140149_", "PlayerMap", "R"},
            {"net.minecraft.world.entity.Entity", "f_146801_", "EntityInLevelCallback", "R"},
            {"net.minecraft.world.entity.Entity", "f_146795_", "RemovalReason", "R"},
            {"net.minecraft.world.level.entity.EntityTickList", "f_156903_", "Int2ObjectMap", "R"},
            {"net.minecraft.world.level.entity.EntityTickList", "f_156904_", "Int2ObjectMap", "R"},
            {"net.minecraft.world.level.entity.EntityTickList", "f_156905_", "Int2ObjectMap", "R"},
            {"net.minecraft.util.ClassInstanceMultiMap", "f_13527_", "Map", "R"},
            {"net.minecraft.util.ClassInstanceMultiMap", "f_13529_", "List", "R"},
            {"net.minecraft.world.level.chunk.ProtoChunk", "f_63157_", "List", "R"},
            {"net.minecraft.world.level.entity.LevelEntityGetterAdapter", "f_156940_", "LevelEntityGetter", "R"},
            {"net.minecraft.world.level.entity.LevelEntityGetterAdapter", "f_156941_", "EntitySectionStorage", "R"},
            {"net.minecraft.server.level.PlayerMap", "f_8241_", "Object2BooleanMap", "R"},
            {"net.minecraft.server.MinecraftServer", "f_129762_", "Map", "R"},

            // ===== 三、TB 已有关联/保护、前两份未列的 4 条（R：只读登记）=====
            // 【20261226 核实】f_171631_ 才是 ClientLevel 里的 TransientEntitySectionManager（entityStorage）；
            //   与 BytecodeEditor 的 ClientLevel 写保护名单同源。
            {"net.minecraft.client.multiplayer.ClientLevel", "f_171631_", "TransientEntitySectionManager", "R"},
            {"net.minecraft.server.level.ServerLevel", "f_143244_", "PersistentEntitySectionManager", "R"},
            {"net.minecraft.world.level.entity.TransientEntitySectionManager", "f_157640_", "LevelEntityGetter", "R"},
            // 【20261222】chunkLoadStatuses：BytecodeEditor 已列入写保护，这里补进只读自检
            {"net.minecraft.world.level.entity.PersistentEntitySectionManager", "f_157498_", "Long2ObjectMap", "R"}
    };

    private static final AtomicLong CHECKS = new AtomicLong();
    private static final AtomicLong BROKEN = new AtomicLong();
    private static volatile String lastBroken = "-";

    private EntityTableFields() {
    }

    /** 字段总数（自证用）。 */
    public static int count() {
        return FIELDS.length;
    }

    /**
     * 只读自检：逐字段 Class.forName + getDeclaredField，确认字段仍存在、类型未被换、
     * W 项不是 final。类找不到/字段不存在只标该项"缺失"，不改任何对象、不抛异常。
     */
    public static int check() {
        CHECKS.incrementAndGet();
        int bad = 0;
        for (String[] spec : FIELDS) {
            String owner = spec[0];
            String name = spec[1];
            String expect = spec[2];
            boolean takeover = spec.length < 4 || !"R".equals(spec[3]);
            try {
                Class<?> c = Class.forName(owner, false, EntityTableFields.class.getClassLoader());
                Field f;
                try {
                    f = c.getDeclaredField(name);
                } catch (NoSuchFieldException missingField) {
                    bad++;
                    lastBroken = owner + "#" + name + " 缺失(字段不存在)";
                    continue;
                }
                int m = f.getModifiers();
                String type = f.getType().getSimpleName();
                // 两类异常分开报（保持修1150口径）：
                //   类型不符 = 字段被换成别的容器（真篡改，会让我们按 SRG 名摸到错的表）；
                //   W 项仍是 final = 我们还没接管这个字段（直写 / COW 替换会静默失败）。
                //   R 项原本就是 final，不视为异常。
                boolean badType = expect.length() > 0 && !type.contains(expect);
                boolean stillFinal = takeover && Modifier.isFinal(m);
                if (badType || stillFinal) {
                    bad++;
                    lastBroken = owner + "#" + name
                            + (badType ? " 类型不符(实=" + type + "/期=" + expect + ")"
                                       : " 仍是final(实=" + type + "，写不进)");
                }
            } catch (ClassNotFoundException missingClass) {
                // 只标该项缺失（客户端/服务端分侧类、版本不一致、被隐藏都可能），不崩溃、不误导成篡改
                bad++;
                lastBroken = owner + "#" + name + " 缺失(类不存在:" + missingClass.getMessage() + ")";
            } catch (Throwable t) {
                bad++;
                lastBroken = owner + "#" + name + " " + t.getClass().getSimpleName();
            }
        }
        if (bad > 0) {
            BROKEN.addAndGet(bad);
            GuardEvents.reportThrottled("entityTableFields:" + lastBroken,
                    "[修1220 实体表字段自检] " + bad + "/" + FIELDS.length + " 字段异常：" + lastBroken);
            WarfareAudit.noteEntityTable(bad + "/" + FIELDS.length + " 异常：" + lastBroken);
        }
        return bad;
    }

    /** 自证行（体检页用）。 */
    public static String line() {
        return "实体表字段=" + FIELDS.length + " 项/查" + CHECKS.get() + "/异常" + BROKEN.get()
                + "（" + lastBroken + "）";
    }
}
