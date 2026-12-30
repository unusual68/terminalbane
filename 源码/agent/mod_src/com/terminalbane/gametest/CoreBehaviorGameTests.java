package com.terminalbane.gametest;

import com.mojang.authlib.GameProfile;
import com.tb.gametest.UnkillableZombie;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneCore;
import com.terminalbane.core.BaneGuard;
import com.terminalbane.core.DefenseSeal;
import com.terminalbane.core.HealthTakeover;
import com.terminalbane.core.InventoryGuard;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.ModeGate;
import com.terminalbane.core.SilentWatch;
import com.terminalbane.core.Suppressor;
import com.terminalbane.core.SwordPact;
import com.terminalbane.core.SwordShield;
import com.terminalbane.item.BaneSwordItem;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.gametest.GameTestHolder;

import java.util.UUID;

/**
 * 【2026-10-21 · 评审 P1-1】**十条核心行为/夹具的 GameTest**。
 *
 * <p>目的：把“能力”从源码断言变成**在真实服务端里跑一遍**。测试使用 Forge GameTest：
 * {@code gradle runGameTestServer}（CI 见 tools/ci.sh）。结构模板是
 * {@code data/terminalbane/gameteststructures/corebehaviorgametests.empty.snbt}（7×7×7 的空气区；
 * 1.20.1 的模板格式要求简写 {@code palette:["minecraft:air"]}，不能写结构方块的
 * {@code palette:[{Name:"..."}]}）。GameTest 运行时从工作目录 {@code run/gameteststructures/}
 * 读盘上的 .snbt，因此 {@code build.gradle} 里 {@code syncGameTestStructures} 会在
 * {@code runGameTestServer} 前把 classpath 资源同步过去。
 *
 * <p>纪律：
 * <ul>
 *   <li>只改内存配置，**不 save**（否则会写测试工作目录的配置文件）；每个测试 finally 还原；</li>
 *   <li>不依赖客户端渲染；所有断言只看服务端实体/背包/事件状态；</li>
 *   <li>失败信息写“期望什么”，不写“可能是什么”。</li>
 * </ul>
 */
@GameTestHolder(TerminalBaneMod.MODID)
public final class CoreBehaviorGameTests {

    private CoreBehaviorGameTests() {
    }

    /** 1) 普通左键 → 处决链能移除目标（不是靠 999 面板伤害，execute 本身也要成功）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 200)
    public static void executeKillsZombie(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode, oc = BaneConfig.combatMaster;
        final boolean ok = BaneConfig.leftClickKill;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = true;
            BaneConfig.leftClickKill = true;

            Player player = mockPlayer(h);
            Zombie zombie = spawnZombie(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(sword));

            boolean handled = sword.onLeftClickEntity(new ItemStack(sword), player, zombie);
            h.assertTrue(handled || zombie.isRemoved() || zombie.isDeadOrDying(),
                    "左键应走处决链：handled=" + handled + " removed=" + zombie.isRemoved()
                            + " dead=" + zombie.isDeadOrDying());
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = oc;
            BaneConfig.leftClickKill = ok;
        }
    }

    /** 2) 持剑金身：真实 LivingHurtEvent 被取消。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 100)
    public static void holdingSwordCancelsHurt(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode;
        final boolean od = BaneConfig.defenseEnabled, oi = BaneConfig.immuneDamage, op = BaneConfig.swordPact;
        final int om = BaneConfig.damageMode;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.damageMode = 0;
            DefenseSeal.refresh();
            BaneConfig.defenseEnabled = true;
            DefenseSeal.refresh();
            BaneConfig.immuneDamage = true;
            DefenseSeal.refresh();
            BaneConfig.swordPact = true;
            DefenseSeal.refresh();

            Player player = mockPlayer(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(sword));

            h.assertTrue(BaneGuard.protectedNow(player), "持剑时 protectedNow 应=true");
            LivingHurtEvent hurt = new LivingHurtEvent(player, player.damageSources().magic(), 5.0F);
            BaneGuard.onHurt(hurt);
            h.assertTrue(hurt.isCanceled(), "持剑金身应取消 LivingHurtEvent");
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.damageMode = om;
            DefenseSeal.refresh();
            BaneConfig.defenseEnabled = od;
            DefenseSeal.refresh();
            BaneConfig.immuneDamage = oi;
            DefenseSeal.refresh();
            BaneConfig.swordPact = op;
            DefenseSeal.refresh();
        }
    }

    /** 3) 护盾池：吸收 → 池空 → 进入脆弱期（按最终伤害结算的单元级验证）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 100)
    public static void shieldAbsorbsThenBreaks(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode;
        final int om = BaneConfig.damageMode;
        final double op = BaneConfig.shieldPoints, ob = BaneConfig.shieldBreakSeconds, or = BaneConfig.shieldRefillSeconds;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.damageMode = 1;
            DefenseSeal.refresh();
            BaneConfig.shieldPoints = 10.0D;
            BaneConfig.shieldBreakSeconds = 1.0D;
            BaneConfig.shieldRefillSeconds = 60.0D;
            SwordShield.clearAll();

            Player player = mockPlayer(h);
            double left1 = SwordShield.absorb(player, 4.0D);
            h.assertTrue(left1 == 0.0D, "4 点伤害应全被护盾吸收，实际剩余=" + left1);
            h.assertTrue(SwordShield.pool(player) == 6.0D, "护盾池应为 6，实际=" + SwordShield.pool(player));
            double left2 = SwordShield.absorb(player, 10.0D);
            h.assertTrue(left2 == 4.0D, "破盾后应剩 4 点打到本体，实际=" + left2);
            h.assertTrue(SwordShield.vulnerable(player), "破盾后应进入脆弱期");
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.damageMode = om;
            DefenseSeal.refresh();
            BaneConfig.shieldPoints = op;
            BaneConfig.shieldBreakSeconds = ob;
            BaneConfig.shieldRefillSeconds = or;
            SwordShield.clearAll();
        }
    }

    /** 4) 对手清背包 → InventoryGuard 还原；且不产生额外物品（防复制）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 120)
    public static void inventoryGuardRestoresWithoutDuplication(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode;
        final boolean ov = BaneConfig.invGuard, od = BaneConfig.defenseEnabled;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.invGuard = true;
            BaneConfig.defenseEnabled = true;
            DefenseSeal.refresh();
            InventoryGuard.forgetAll();

            // GameTestHelper.makeMockPlayer 的匿名类把 isCreative() 恒返 true（javap 实证），
            // 会被 InventoryGuard 当成“创造模式正常搬运”而豁免。这里用 survival 子类跑“凭空消失”分支。
            Player player = survivalPlayer(h);
            for (int i = 0; i < 5; i++) {
                player.getInventory().setItem(i, new ItemStack(Items.DIAMOND, 2));
            }
            // 第一次 tick 建快照；第二次 tick 前“被清包”，应触发还原。
            InventoryGuard.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player));
            int afterSnapshot = 0;
            for (int i = 0; i < 5; i++) {
                afterSnapshot += player.getInventory().getItem(i).getCount();
            }
            for (int i = 0; i < 5; i++) {
                player.getInventory().setItem(i, ItemStack.EMPTY);
            }
            InventoryGuard.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player));

            int diamonds = 0;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                ItemStack s = player.getInventory().getItem(i);
                if (s.is(Items.DIAMOND)) {
                    diamonds += s.getCount();
                }
            }
            h.assertTrue(diamonds == 10, "清包后应还原 10 颗钻石（5 格 × 2），实际=" + diamonds
                    + "（快照后=" + afterSnapshot + "，creative=" + player.isCreative()
                    + "，menuSame=" + (player.containerMenu == player.inventoryMenu) + "）");
            h.succeed();
        } catch (Throwable t) {
            t.printStackTrace();
            h.fail("inventory 测试异常：" + t);
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.invGuard = ov;
            BaneConfig.defenseEnabled = od;
            DefenseSeal.refresh();
            InventoryGuard.forgetAll();
        }
    }

    /** 5) safeMode：真实左键入口不处理、目标不被移除；ModeGate 记录跳过。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 100)
    public static void safeModeLeavesVanilla(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode, oc = BaneConfig.combatMaster;
        final boolean ok = BaneConfig.leftClickKill;
        try {
            BaneConfig.safeMode = true;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = true;
            BaneConfig.leftClickKill = true;

            Player player = mockPlayer(h);
            Zombie zombie = spawnZombie(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            boolean handled = sword.onLeftClickEntity(new ItemStack(sword), player, zombie);
            h.assertFalse(handled, "safeMode 下左键入口必须交回原版（handled=false）");
            h.assertFalse(zombie.isRemoved(), "safeMode 下目标不应被移除");
            h.assertTrue(ModeGate.skip("GameTest.safe"), "safeMode 下 ModeGate.skip 应=true");
            zombie.discard();
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = oc;
            BaneConfig.leftClickKill = ok;
        }
    }

    /** 6) labMode：普通剑基线——攻击链不启动、目标不被移除。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 100)
    public static void labModeKeepsVanillaBaseline(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode, oc = BaneConfig.combatMaster;
        final boolean ok = BaneConfig.leftClickKill;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = true;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = true;
            BaneConfig.leftClickKill = true;

            Player player = mockPlayer(h);
            Zombie zombie = spawnZombie(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            boolean handled = sword.onLeftClickEntity(new ItemStack(sword), player, zombie);
            h.assertFalse(handled, "labMode 下攻击链不应启动（handled=false）");
            h.assertFalse(zombie.isRemoved(), "labMode 下目标不应被移除");
            h.assertTrue(ModeGate.skip("GameTest.lab"), "labMode 下 ModeGate.skip 应=true");
            zombie.discard();
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = oc;
            BaneConfig.leftClickKill = ok;
        }
    }

    /** 7) 旧上帝档配置迁移：识别 0/999/64/128/256 → 实战档，且只改这一组。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 40)
    public static void configMigrationTurnsLegacyGodProfileIntoSafe(GameTestHelper h) {
        final int ov = BaneConfig.configVersion, om = BaneConfig.damageMode;
        final double ot = BaneConfig.swordTierDamage, oa = BaneConfig.attackRange;
        final double os = BaneConfig.specialRange, op = BaneConfig.shieldPoints;
        final int ow = BaneConfig.sweepLimit, olv = BaneConfig.counterLevel;
        final double or = BaneConfig.swordYaHoldPurgeRadius;
        final double obr = BaneConfig.swordSwingBroadcastRange;
        final int obm = BaneConfig.swordSwingBroadcastMax;
        final boolean off = BaneConfig.counterFloorOff;
        try {
            BaneConfig.configVersion = 0;
            BaneConfig.damageMode = 0;
            DefenseSeal.refresh();
            BaneConfig.swordTierDamage = 999.0D;
            BaneConfig.attackRange = 64.0D;
            BaneConfig.specialRange = 128.0D;
            BaneConfig.sweepLimit = 256;
            BaneConfig.shieldPoints = 240.0D;
            BaneConfig.swordYaHoldPurgeRadius = 64.0D;
            BaneConfig.counterLevel = 2;
            BaneConfig.counterFloorOff = false;

            boolean migrated = BaneConfig.applyLegacyMigrationIfNeeded();
            h.assertTrue(migrated, "旧五键默认应被识别为上帝档");
            h.assertTrue(BaneConfig.damageMode == 1, "damageMode 应=1，实际=" + BaneConfig.damageMode);
            DefenseSeal.refresh();
            h.assertTrue(BaneConfig.swordTierDamage == 20.0D, "tier 应=20，实际=" + BaneConfig.swordTierDamage);
            h.assertTrue(BaneConfig.attackRange == 16.0D, "attackRange 应=16，实际=" + BaneConfig.attackRange);
            h.assertTrue(BaneConfig.specialRange == 64.0D, "specialRange 应=64，实际=" + BaneConfig.specialRange);
            h.assertTrue(BaneConfig.sweepLimit == 64, "sweepLimit 应=64，实际=" + BaneConfig.sweepLimit);
            h.assertTrue(BaneConfig.shieldPoints == 80.0D, "shieldPoints 应=80，实际=" + BaneConfig.shieldPoints);
            h.assertTrue(BaneConfig.configVersion == BaneConfig.CURRENT_CONFIG_VERSION, "版本应升到当前");
            h.succeed();
        } finally {
            BaneConfig.configVersion = ov;
            BaneConfig.damageMode = om;
            DefenseSeal.refresh();
            BaneConfig.swordTierDamage = ot;
            BaneConfig.attackRange = oa;
            BaneConfig.specialRange = os;
            BaneConfig.shieldPoints = op;
            BaneConfig.sweepLimit = ow;
            BaneConfig.counterLevel = olv;
            BaneConfig.swordYaHoldPurgeRadius = or;
            BaneConfig.swordSwingBroadcastRange = obr;
            BaneConfig.swordSwingBroadcastMax = obm;
            BaneConfig.counterFloorOff = off;
        }
    }

    /** 8) ChunkLoadFreezeMixin **不得**写进 mixins.json（修658/事故-出生平台外坠落）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 40)
    public static void chunkFreezeMixinIsDeclared(GameTestHelper h) {
        // 原 bug = 类存在但没写进 mixins.json ⇒ 静默不注入。这里直接查配置声明（比 handler 计数可靠：
        // dev 环境目标方法名是 mojmap tick，生产才是 SRG，handler 计数只在生产有参考意义）。
        // 【审查修复 · P1-06 更正】修656/658 与「出生平台外坠落」事故已判定：
        //   ChunkLoadFreezeMixin 取消 ServerChunkCache.tick 会连区块发送/追踪一起停，必须**不在** descriptor。
        //   原来这里断言“必须声明”，与 test_658 相反；以事故定因为准，改为断言“不得声明”。
        h.assertFalse(com.terminalbane.core.MixinPresence.isDeclared("ChunkLoadFreezeMixin"),
                "ChunkLoadFreezeMixin 又被写回 terminalbane.mixins.json ⇒ 时停期会停区块发送/追踪（修658 已判必须移除）");
        h.succeed();
    }

    /** 9) 真·不死夹具：hurt/die/remove 全空 ⇒ 处决链仍要把它按进压制名单。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 120)
    public static void unkillableFixtureIsSuppressed(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode, oc = BaneConfig.combatMaster;
        final boolean ok = BaneConfig.leftClickKill;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = true;
            BaneConfig.leftClickKill = true;
            Suppressor.clear();

            Player player = mockPlayer(h);
            UnkillableZombie fixture = spawnUnkillable(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(sword));

            sword.onLeftClickEntity(new ItemStack(sword), player, fixture);
            h.assertTrue(Suppressor.isSuppressed(fixture),
                    "不死夹具应进入压制名单（hurt/die/remove 全空也必须被按住）");
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = oc;
            BaneConfig.leftClickKill = ok;
            Suppressor.clear();
        }
    }

    /** 10) 同一夹具在 safeMode 下必须原样留下：处决链不启动、不进压制名单。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 80)
    public static void safeModeLeavesUnkillableFixture(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode, oc = BaneConfig.combatMaster;
        final boolean ok = BaneConfig.leftClickKill;
        try {
            BaneConfig.safeMode = true;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = true;
            BaneConfig.leftClickKill = true;
            Suppressor.clear();

            Player player = mockPlayer(h);
            UnkillableZombie fixture = spawnUnkillable(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(sword));

            sword.onLeftClickEntity(new ItemStack(sword), player, fixture);
            h.assertFalse(Suppressor.isSuppressed(fixture), "safeMode 下不死夹具不应进入压制名单");
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = oc;
            BaneConfig.leftClickKill = ok;
            Suppressor.clear();
        }
    }

    /** 11) 右键实体入口：interactLivingEntity 也走处决链（CR85 全交互入口）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 120)
    public static void rightClickEntityKillsZombie(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode, oc = BaneConfig.combatMaster;
        final boolean ok = BaneConfig.leftClickKill, oi = BaneConfig.swordInteractKill;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = true;
            BaneConfig.leftClickKill = true;
            BaneConfig.swordInteractKill = true;

            Player player = mockPlayer(h);
            Zombie zombie = spawnZombie(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            InteractionResult result = sword.interactLivingEntity(
                    new ItemStack(sword), player, zombie, InteractionHand.MAIN_HAND);
            h.assertTrue(result == InteractionResult.SUCCESS || zombie.isRemoved() || zombie.isDeadOrDying(),
                    "右键实体应走处决链：result=" + result + " removed=" + zombie.isRemoved()
                            + " dead=" + zombie.isDeadOrDying());
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = oc;
            BaneConfig.leftClickKill = ok;
            BaneConfig.swordInteractKill = oi;
        }
    }

    /** 12) 粘性剑契：剑被清掉后仍保护（CR85 本局绑定）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 80)
    public static void stickyPactSurvivesSwordRemoval(GameTestHelper h) {
        final boolean op = BaneConfig.swordPact, ost = BaneConfig.swordPactSticky;
        final double os = BaneConfig.swordPactSeconds;
        final int om = BaneConfig.damageMode;
        try {
            BaneConfig.swordPact = true;
            DefenseSeal.refresh();
            BaneConfig.swordPactSticky = true;
            DefenseSeal.refresh();
            BaneConfig.swordPactSeconds = 0.0D;
            DefenseSeal.refresh();
            BaneConfig.damageMode = 0;
            DefenseSeal.refresh();
            SwordPact.clearAll();
            SwordShield.clearAll();

            Player player = mockPlayer(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(sword));
            h.assertTrue(BaneGuard.protectedNow(player), "持剑时应保护");

            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            player.getInventory().clearContent();
            h.assertTrue(BaneGuard.protectedNow(player),
                    "粘性剑契：剑被清空后仍应保护（本局绑定）");
            h.succeed();
        } finally {
            BaneConfig.swordPact = op;
            DefenseSeal.refresh();
            BaneConfig.swordPactSticky = ost;
            DefenseSeal.refresh();
            BaneConfig.swordPactSeconds = os;
            DefenseSeal.refresh();
            BaneConfig.damageMode = om;
            DefenseSeal.refresh();
            SwordPact.clearAll();
            SwordShield.clearAll();
        }
    }

    /** 13) 【CR85e】静默异常必须带因：首次出现就留「异常类 + 栈顶」，热点榜能按次数读到它。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 40)
    public static void silentWatchKeepsFirstCause(GameTestHelper h) {
        String tag = "GameTest#silentCause";
        SilentWatch.count(tag, new IllegalStateException("cr85e-selftest"));
        String detail = SilentWatch.detailOf(tag);
        h.assertTrue(detail.contains("IllegalStateException"),
                "静默定因应含异常类：实际=" + detail);
        h.assertTrue(detail.contains("GameTest") || detail.contains("CoreBehaviorGameTests"),
                "静默定因应含栈顶调用点：实际=" + detail);
        h.assertTrue(SilentWatch.hotspotText(200).contains(tag),
                "热点榜应能读到该点位：实际=" + SilentWatch.hotspotText(200));
        h.succeed();
    }

    /** 14) 【CR85e】mixinGateOff 改值必须**立刻**生效（旧实现被 loaded 闩死 ⇒ 改了等于没改）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 40)
    public static void mixinGateOffTakesEffectImmediately(GameTestHelper h) {
        final String oldList = BaneConfig.mixinGateOff;
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode;
        final boolean oa = BaneConfig.mixinAttack, od = BaneConfig.mixinDefense;
        final int ot = BaneConfig.interceptionTier;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.interceptionTier = 2;
            BaneConfig.mixinAttack = true;
            BaneConfig.mixinDefense = true;

            BaneConfig.mixinGateOff = "LivingWardMixin";
            h.assertFalse(MixinGate.allow("LivingWardMixin#terminalbane$wardHurt"),
                    "写进 mixinGateOff 后应立刻拦截");
            BaneConfig.mixinGateOff = "";
            h.assertTrue(MixinGate.allow("LivingWardMixin#terminalbane$wardHurt"),
                    "清空 mixinGateOff 后应立刻放行（不允许被 loaded 闩死）");
            h.succeed();
        } finally {
            BaneConfig.mixinGateOff = oldList;
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.mixinAttack = oa;
            BaneConfig.mixinDefense = od;
            BaneConfig.interceptionTier = ot;
        }
    }

    /** 15) 【CR85e · 4.3】原版基线必须来自引擎的玩家默认属性表（不是我们先看见的那个值）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 40)
    public static void vanillaBaselineComesFromEngine(GameTestHelper h) {
        double maxHealth = com.terminalbane.core.VanillaAttributes.playerBaseline(
                net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
        double speed = com.terminalbane.core.VanillaAttributes.playerBaseline(
                net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        double attack = com.terminalbane.core.VanillaAttributes.playerBaseline(
                net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
        double atkSpeed = com.terminalbane.core.VanillaAttributes.playerBaseline(
                net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED);
        h.assertTrue(maxHealth == 20.0D, "玩家 MAX_HEALTH 原版基线应为 20，实际=" + maxHealth);
        // 0.1 在引擎里是 float ⇒ 取回来是 0.10000000149011612；容差必须按浮点误差给（不能 1e-9）
        h.assertTrue(Math.abs(speed - 0.1D) < 1.0E-6D, "玩家 MOVEMENT_SPEED 原版基线应为 0.1，实际=" + speed);
        h.assertTrue(attack == 1.0D, "玩家 ATTACK_DAMAGE 原版基线应为 1.0，实际=" + attack);
        h.assertTrue(atkSpeed == 4.0D, "玩家 ATTACK_SPEED 原版基线应为 4.0，实际=" + atkSpeed);
        h.succeed();
    }

    /** 16) 【CR85e · 4.3】基线投毒：先被写成 2048，守护要按原版按回去（不是把 2048 当基线）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 40)
    public static void poisonedAttributeBaselineIsRestored(GameTestHelper h) {
        Player player = mockPlayer(h);
        net.minecraft.world.entity.ai.attributes.AttributeInstance atk =
                player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
        net.minecraft.world.entity.ai.attributes.AttributeInstance hp =
                player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
        h.assertTrue(atk != null && hp != null, "mock 玩家应带 ATTACK_DAMAGE / MAX_HEALTH 属性");
        atk.setBaseValue(2048.0D);
        hp.setBaseValue(1024.0D);
        int fixes = com.terminalbane.core.GuardTicker.checkAttributesFor(player);
        h.assertTrue(fixes >= 2, "至少应写回两项被投毒的地基属性，实际=" + fixes);
        h.assertTrue(atk.getBaseValue() == 1.0D,
                "ATTACK_DAMAGE 应按回原版 1.0（不能把 2048 当基线），实际=" + atk.getBaseValue());
        h.assertTrue(hp.getBaseValue() == 20.0D,
                "MAX_HEALTH 应按回原版 20（不能把 1024 当基线），实际=" + hp.getBaseValue());
        h.succeed();
    }

    /** 17) 【CR85k】同 tick 去重：左键 + hurtEnemy 打同一目标，处决链只跑一次。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 120)
    public static void entryDedupeSameTick(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode, oc = BaneConfig.combatMaster;
        final boolean ok = BaneConfig.leftClickKill;
        try {
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = true;
            BaneConfig.leftClickKill = true;
            com.terminalbane.core.SwordEntry.clearAll();

            Player player = mockPlayer(h);
            Zombie zombie = spawnZombie(h);

            // 左键关闭：两个入口都不登记交战，不占用同 tick 的首次认领。
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            ItemStack stack = new ItemStack(sword);
            BaneConfig.leftClickKill = false;
            h.assertFalse(sword.onLeftClickEntity(stack, player, zombie), "左键关闭时交回原版");
            sword.hurtEnemy(stack, zombie, player);
            h.assertFalse(com.terminalbane.core.Engagement.isEngaged(zombie), "关闭左键不能登记交战");
            h.assertTrue(BaneSwordItem.controlLines().get(0).contains("普通攻击"), "提示应显示普通攻击");
            BaneConfig.leftClickKill = true;
            long before = com.terminalbane.core.SwordEntry.DEDUP.get();
            h.assertTrue(com.terminalbane.core.SwordEntry.claim(player, zombie, "leftClick"), "第一次入口认领应放行");
            h.assertFalse(com.terminalbane.core.SwordEntry.claim(player, zombie, "hurtEnemy"), "同 tick 不重复结算伤害");
            h.assertFalse(com.terminalbane.core.SwordEntry.claim(player, zombie, "sweep"), "横扫不能重复结算主目标");
            h.assertTrue(com.terminalbane.core.SwordEntry.DEDUP.get() == before + 2L, "重复计数应增加 2");
            h.assertTrue(com.terminalbane.core.SwordEntry.claim(player, spawnZombie(h), "sweep"), "不影响第二个目标");
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            BaneConfig.combatMaster = oc;
            BaneConfig.leftClickKill = ok;
            com.terminalbane.core.SwordEntry.clearAll();
        }
    }

    /** 18) 【CR85k】safeMode 下收尾链一次都不许动（新开关的确定性回归）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 80)
    public static void safeModeSkipsKillFinish(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, oe = BaneConfig.killFinishEcho;
        try {
            BaneConfig.safeMode = true;
            DefenseSeal.refresh();
            BaneConfig.killFinishEcho = false;
            long before = com.terminalbane.core.KillFinish.FINISHED.get();
            Zombie zombie = spawnZombie(h);
            com.terminalbane.core.KillFinish.finish(zombie);
            long delta = com.terminalbane.core.KillFinish.FINISHED.get() - before;
            h.assertTrue(delta == 0L, "safeMode 下收尾必须一次都不执行，实际 delta=" + delta);
            h.assertTrue(!com.terminalbane.core.KillFinish.isEchoing(), "收尾后 ECHO 闸必须复位");
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.killFinishEcho = oe;
        }
    }

    /** 19) 【CR85k】新入口也受安全模式约束：safeMode 下右键实体不得进处决链。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 80)
    public static void safeModeBlocksInteractEntry(GameTestHelper h) {
        final boolean os = BaneConfig.safeMode, ol = BaneConfig.labMode;
        try {
            BaneConfig.safeMode = true;
            DefenseSeal.refresh();
            BaneConfig.labMode = false;
            DefenseSeal.refresh();
            Suppressor.clear();
            Player player = mockPlayer(h);
            Zombie zombie = spawnZombie(h);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            sword.interactLivingEntity(new ItemStack(sword), player, zombie, InteractionHand.MAIN_HAND);
            h.assertFalse(Suppressor.isSuppressed(zombie), "safeMode 下右键入口不应启动处决链");
            h.succeed();
        } finally {
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
            BaneConfig.labMode = ol;
            DefenseSeal.refresh();
            Suppressor.clear();
        }
    }

    /** 20) 【CR85k】硬移除收窄：普通生物仍被收尾，但不再走"补移除包"那条分支。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 80)
    public static void hardRemovalSkippedForPlainMob(GameTestHelper h) {
        final boolean oh = BaneConfig.killFinishHard, oe = BaneConfig.killFinishEcho;
        final boolean os = BaneConfig.safeMode;
        try {
            BaneConfig.killFinishHard = true;
            BaneConfig.killFinishEcho = false;
            BaneConfig.safeMode = false;
            DefenseSeal.refresh();
            Zombie zombie = spawnZombie(h);
            com.terminalbane.core.KillFinish.finish(zombie);
            h.assertTrue(zombie.isRemoved() || zombie.isDeadOrDying(),
                    "普通生物仍应被收尾掉（收窄只影响补包，不影响击杀）");
            h.succeed();
        } finally {
            BaneConfig.killFinishHard = oh;
            BaneConfig.killFinishEcho = oe;
            BaneConfig.safeMode = os;
            DefenseSeal.refresh();
        }
    }

    /** 21) 【CR85z】血量接管：读=取表、写=进表，且**关闭开关时必须完全放行**（fail-open）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 100)
    public static void healthTakeoverReadsAndWritesTable(GameTestHelper h) {
        final boolean old = BaneConfig.healthTakeover;
        try {
            Zombie z = spawnZombie(h);
            float max = z.getMaxHealth();
            // ① 开关关：一次都不许接管（否则等于默认开启了"改别人的血"）
            BaneConfig.healthTakeover = false;
            h.assertTrue(HealthTakeover.read(z) == null, "开关关时 read() 必须返回 null（走原逻辑）");
            h.assertFalse(HealthTakeover.write(z, 1.0F), "开关关时 write() 必须拒绝（不接管）");
            h.assertFalse(HealthTakeover.active(z), "开关关时 active() 必须为 false");

            // ② 开关开 + 登记：读到的必须是我们写进表的值
            BaneConfig.healthTakeover = true;
            HealthTakeover.begin(z);
            h.assertTrue(HealthTakeover.active(z), "begin() 之后应处于接管状态");
            h.assertTrue(HealthTakeover.write(z, max / 2.0F), "接管期间 write() 应被接住");
            Float got = HealthTakeover.read(z);
            h.assertTrue(got != null && Math.abs(got.floatValue() - max / 2.0F) < 0.001F,
                    "read() 必须返回表里的值（期望 " + (max / 2.0F) + "，实际 " + got + "）");

            // ③ 钳位：写超上限必须被压到 getMaxHealth()，不能把 Infinity 泄出去
            HealthTakeover.write(z, max * 10.0F);
            Float clamped = HealthTakeover.read(z);
            h.assertTrue(clamped != null && clamped.floatValue() <= max + 0.001F,
                    "超上限写入必须被钳到 getMaxHealth()（实际 " + clamped + "，上限 " + max + "）");

            // ④ 写负数必须钳到 0（否则会出现"负血"这种更难查的状态）
            HealthTakeover.write(z, -5.0F);
            Float zero = HealthTakeover.read(z);
            h.assertTrue(zero != null && zero.floatValue() == 0.0F, "负值必须钳到 0（实际 " + zero + "）");

            // ⑤ end() 之后彻底放行
            HealthTakeover.end(z);
            h.assertTrue(HealthTakeover.read(z) == null, "end() 之后 read() 必须回到 null");
            h.succeed();
        } finally {
            BaneConfig.healthTakeover = old;
        }
    }

    /** 22) 【CR85z】客户端不受接管影响（CR85x 的根因回归：客户端也写血 ⇒ 残影/打空气/K 打不开）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 100)
    public static void healthTakeoverIgnoresClientSide(GameTestHelper h) {
        final boolean old = BaneConfig.healthTakeover;
        try {
            Zombie z = spawnZombie(h);
            BaneConfig.healthTakeover = true;
            // 服务端实体：正常登记
            HealthTakeover.begin(z);
            h.assertTrue(HealthTakeover.active(z), "服务端实体应可登记");

            // 客户端侧判定：本测试跑在服务端，level.isClientSide() 必须为 false；
            // 真正的"客户端不受影响"由 HealthTakeover 内部的 isClientSide() 早退保证，
            // 这里用"服务端对象永远是 false"来钉住前提，避免哪天判据被写反。
            h.assertFalse(z.level().isClientSide(), "GameTest 跑在服务端：level.isClientSide() 必须为 false");
            h.assertTrue(HealthTakeover.read(z) != null,
                    "服务端对象在接管期间必须能被读到（否则说明早退判据写反了）");
            HealthTakeover.end(z);
            h.succeed();
        } finally {
            BaneConfig.healthTakeover = old;
        }
    }

    /** 23) 【修1218】配置-UI-行为回归：右键清掉落物开关必须真生效，且剑·自我本源不被右清扫掉。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 100)
    public static void rightClickClearItemsToggle(GameTestHelper h) {
        final boolean oldClear = BaneConfig.rightClickClearItems;
        final boolean oldGuard = BaneConfig.swordDropGuard;
        try {
            ServerLevel level = h.getLevel();
            BlockPos p = h.absolutePos(new BlockPos(3, 2, 3));
            Player player = mockPlayer(h);
            player.moveTo(p.getX() + 0.5D, p.getY(), p.getZ() + 0.5D, 0.0F, 0.0F);
            BaneSwordItem sword = (BaneSwordItem) TerminalBaneMod.BANE_SWORD.get();
            BaneConfig.swordDropGuard = true;

            net.minecraft.world.entity.item.ItemEntity diamond = new net.minecraft.world.entity.item.ItemEntity(
                    level, p.getX() + 1.5D, p.getY(), p.getZ() + 0.5D, new ItemStack(Items.DIAMOND, 1));
            level.addFreshEntity(diamond);
            net.minecraft.world.entity.item.ItemEntity swordDrop = new net.minecraft.world.entity.item.ItemEntity(
                    level, p.getX() + 0.5D, p.getY(), p.getZ() + 1.5D, new ItemStack(sword));
            level.addFreshEntity(swordDrop);

            BaneConfig.rightClickClearItems = false;
            int offCount = BaneSwordItem.clearDroppedItems(level, player);
            h.assertTrue(offCount == 0, "rightClickClearItems=false 时不得清掉落物，实际清=" + offCount);
            h.assertFalse(diamond.isRemoved(), "关闭开关后钻石掉落物应保留");

            BaneConfig.rightClickClearItems = true;
            int onCount = BaneSwordItem.clearDroppedItems(level, player);
            h.assertTrue(onCount >= 1, "rightClickClearItems=true 应清掉普通掉落物，实际=" + onCount);
            h.assertTrue(diamond.isRemoved(), "开启开关后钻石掉落物应被移除");
            h.assertFalse(swordDrop.isRemoved(), "剑·自我本源（swordDropGuard）不得被右清扫掉");
            h.succeed();
        } finally {
            BaneConfig.rightClickClearItems = oldClear;
            BaneConfig.swordDropGuard = oldGuard;
        }
    }

    /** 24) 【修1218】处决时间线必须留下每一段的到达毫秒（慢刀/失败刀能直接定位段）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 80)
    public static void killTraceTimelineRecorded(GameTestHelper h) {
        try {
            Zombie zombie = spawnZombie(h);
            com.terminalbane.core.KillTrace trace = com.terminalbane.core.KillTrace.begin(zombie);
            trace.mark("入口");
            trace.mark("拆甲");
            trace.finish(false, false);
            String line = com.terminalbane.core.KillTrace.line();
            h.assertTrue(line.contains("时间线=入口@") && line.contains("拆甲@"),
                    "KillTrace.line() 必须带阶段到达时间线，实际=" + line);
            h.assertTrue(com.terminalbane.core.KillTrace.currentStages() != null,
                    "未 clearCurrent 前应能读到当前阶段列表");
        } finally {
            com.terminalbane.core.KillTrace.clearCurrent();
        }
        h.succeed();
    }

    /** 25) 【20261226】处决事务/防御租约/真值解析门面的最小行为回归（不启动真实战斗链，只验证接线与状态）。 */
    @GameTest(template = "empty", templateNamespace = TerminalBaneMod.MODID, timeoutTicks = 60)
    public static void executionTxnAndDefenseLease(GameTestHelper h) {
        final boolean oldTxn = BaneConfig.executionTxn;
        final int oldTtl = BaneConfig.executionTxnTtlMs;
        try {
            BaneConfig.executionTxn = true;
            BaneConfig.executionTxnTtlMs = 1500;
            com.terminalbane.core.ExecutionTxn.clearAll();
            com.terminalbane.core.DefenseLease.clearAll();
            Player player = mockPlayer(h);
            Zombie zombie = spawnZombie(h);

            // 防御租约：持有 → 资产覆盖 → 结束即失效
            com.terminalbane.core.DefenseLease.hold(player, "gametest", 16.0D);
            h.assertTrue(com.terminalbane.core.DefenseLease.active(player), "hold 后防御租约应 active");
            h.assertTrue(com.terminalbane.core.DefenseLease.covers(player, com.terminalbane.core.DefenseLease.SWORD),
                    "防御租约应覆盖 SWORD 资产");
            com.terminalbane.core.DefenseLease.end(player);
            h.assertFalse(com.terminalbane.core.DefenseLease.active(player), "end 后防御租约应立即失效");

            // 真值门面：原版僵尸应报告 ENTITY（实体自身即真值）
            com.terminalbane.core.TruthResolver.Report report = com.terminalbane.core.TruthResolver.resolve(zombie);
            h.assertTrue(report != null && "ENTITY".equals(report.kind),
                    "普通僵尸真值解析应为 ENTITY，实际=" + (report == null ? "null" : report.line()));

            // 处决事务：begin 建立租约/统计；finish 收口（复核由 GuardTicker 继续驱动）
            long started = com.terminalbane.core.ExecutionTxn.TXNS_STARTED.get();
            com.terminalbane.core.ExecutionTxn.Scope scope =
                    com.terminalbane.core.ExecutionTxn.begin(zombie, player, "gametest");
            h.assertTrue(scope != null, "executionTxn=true 时 begin 应返回事务句柄");
            h.assertTrue(com.terminalbane.core.ExecutionTxn.underLease(zombie),
                    "事务进行中 underLease(zombie) 应为 true");
            scope.finish(false);
            h.assertTrue(com.terminalbane.core.ExecutionTxn.TXNS_STARTED.get() == started + 1L,
                    "TXNS_STARTED 应恰好 +1");
            h.assertTrue(com.terminalbane.core.ExecutionTxn.line().contains("事务=启动"),
                    "事务自证行应可读，实际=" + com.terminalbane.core.ExecutionTxn.line());
            h.succeed();
        } finally {
            BaneConfig.executionTxn = oldTxn;
            BaneConfig.executionTxnTtlMs = oldTtl;
        }
    }

    private static UnkillableZombie spawnUnkillable(GameTestHelper h) {
        BlockPos p = h.absolutePos(new BlockPos(3, 2, 3));
        UnkillableZombie z = new UnkillableZombie(h.getLevel());
        z.moveTo(p.getX() + 0.5D, p.getY(), p.getZ() + 0.5D, 0.0F, 0.0F);
        z.setNoAi(true);
        h.getLevel().addFreshEntity(z);
        return z;
    }

    // ------------------------------------------------------------------ helpers

    /** 一个明确“非创造/非旁观”的 Player：只用于 InventoryGuard 的“凭空消失”分支。 */
    private static Player survivalPlayer(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos pos = h.absolutePos(new BlockPos(1, 2, 1));
        Player p = new Player(level, pos, 0.0F, new GameProfile(UUID.randomUUID(), "tb-survival-test")) {
            @Override
            public boolean isCreative() {
                return false;
            }

            @Override
            public boolean isSpectator() {
                return false;
            }
        };
        try {
            p.containerMenu = p.inventoryMenu;
        } catch (Throwable ignored) {
            /* 允许：字段差异 */
        }
        return p;
    }

    private static Player mockPlayer(GameTestHelper h) {
        // 用 makeMockPlayer（不是 makeMockServerPlayerInLevel）：后者会走 PlayerList 登录/发包，
        // 而 mock 的 Connection.channel() 为 null ⇒ 任何 sp.connection.send 都会炸。
        // 六条核心行为只依赖 Player/ServerLevel 的 API，不需要真连接。
        Player p = h.makeMockPlayer();
        if (p == null) {
            throw new IllegalStateException("GameTestHelper.makeMockPlayer() 返回 null");
        }
        return p;
    }

    private static Zombie spawnZombie(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        Zombie z = EntityType.ZOMBIE.create(level);
        if (z == null) {
            throw new IllegalStateException("EntityType.ZOMBIE.create() 返回 null");
        }
        z.moveTo(p.getX() + 0.5D, p.getY(), p.getZ() + 0.5D, 0.0F, 0.0F);
        z.setNoAi(true);
        level.addFreshEntity(z);
        return z;
    }
}
