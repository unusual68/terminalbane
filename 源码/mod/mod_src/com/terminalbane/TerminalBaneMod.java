package com.terminalbane;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneGuard;
import com.terminalbane.core.BusGuard;
import com.terminalbane.core.EntityPurge;
import com.terminalbane.core.HookBridge;
import com.terminalbane.core.InventoryGuard;
import com.terminalbane.item.BaneSwordItem;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.Tier;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 「元设定权柄」主类。
 *
 * <p><b>设计取向（不是"零点名"，请按事实读）</b>：主路径是**通用**的 —— 剑是通用硬实力，
 * 防护以"来源判定"（第三方 = 非原版 / Forge / JDK / 框架）为判据，接管是通用系统开关，
 * agent 侧另有「@third 通用调用点防线」。
 *
 * <p><b>20261222 规则合规清理</b>：已移除按第三方模组包名/类名/命名空间/线程名的定向处置，
 * 只保留通用行为判据（类来源、自愈会话、已抹除状态、渲染/实体表一致性等）。新增能力不得再点名第三方模组。
 */
@Mod(TerminalBaneMod.MODID)
public class TerminalBaneMod {

    public static final String MODID = "terminalbane";
    public static final Logger LOGGER = LoggerFactory.getLogger("TerminalBane");

    /** 【20261224】剑右键蓄力事件拦截监听器的幂等闸：只注册一次，防重入/重复构造叠加监听器。 */
    private static final java.util.concurrent.atomic.AtomicBoolean SWORD_EVENT_LISTENERS =
            new java.util.concurrent.atomic.AtomicBoolean();

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, MODID);
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID);
    /** 【第31轮修74】自定义实体（照 外部模组 的 ModEntity.ENTITY_TYPES）。 */
    public static final DeferredRegister<net.minecraft.world.entity.EntityType<?>> ENTITIES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, MODID);

    /** 【第31轮修74】「元设定权柄」自己的闪电（带 useType 配色；专属渲染器 TerminalBoltRenderer）。 */
    public static final RegistryObject<net.minecraft.world.entity.EntityType<com.terminalbane.entity.TerminalBolt>> TERMINAL_BOLT =
            ENTITIES.register("terminal_bolt", () -> net.minecraft.world.entity.EntityType.Builder
                    .<com.terminalbane.entity.TerminalBolt>of(com.terminalbane.entity.TerminalBolt::new,
                            net.minecraft.world.entity.MobCategory.MISC)
                    .sized(0.0F, 0.0F)
                    .clientTrackingRange(16)
                    .updateInterval(Integer.MAX_VALUE)
                    .build("terminal_bolt"));

    /** 【第32轮修283】持剑测试生物「元设定权柄·剑御傀儡」（完整防御 + 主手常驻剑）。 */
    public static final RegistryObject<net.minecraft.world.entity.EntityType<com.terminalbane.entity.SwordWarden>> SWORD_WARDEN =
            ENTITIES.register("sword_warden", () -> net.minecraft.world.entity.EntityType.Builder
                    .<com.terminalbane.entity.SwordWarden>of(com.terminalbane.entity.SwordWarden::new,
                            net.minecraft.world.entity.MobCategory.MONSTER)
                    .sized(0.6F, 1.95F)
                    .clientTrackingRange(8)
                    .updateInterval(3)
                    .build("sword_warden"));
    /** 【修626-AV】假玩家（手持我方剑的诱饵）。 */
    public static final RegistryObject<net.minecraft.world.entity.EntityType<com.terminalbane.entity.FakeHolder>>
            FAKE_HOLDER = ENTITIES.register("fake_holder",
            () -> net.minecraft.world.entity.EntityType.Builder
                    .of(com.terminalbane.entity.FakeHolder::new, net.minecraft.world.entity.MobCategory.MISC)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(10)
                    .build("fake_holder"));

    /** 【修696】归零兽：释放者的全维度清场生物（杀死/移除除释放者外的所有生物）。 */
    public static final RegistryObject<net.minecraft.world.entity.EntityType<com.terminalbane.entity.AnnihilationBeast>>
            ANNIHILATION_BEAST = ENTITIES.register("annihilation_beast",
            () -> net.minecraft.world.entity.EntityType.Builder
                    .of(com.terminalbane.entity.AnnihilationBeast::new,
                            net.minecraft.world.entity.MobCategory.MONSTER)
                    .sized(0.9F, 2.4F)
                    .clientTrackingRange(10)
                    .updateInterval(3)
                    .build("annihilation_beast"));

    /** 【修750】研究台六种生物共用一个 ResearchMob（Mode 区分）。 */
    public static final RegistryObject<net.minecraft.world.entity.EntityType<com.terminalbane.entity.ResearchMob>>
            RESEARCH_MOB = ENTITIES.register("research_mob",
            () -> net.minecraft.world.entity.EntityType.Builder
                    .of(com.terminalbane.entity.ResearchMob::new,
                            net.minecraft.world.entity.MobCategory.MISC)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(10)
                    .updateInterval(3)
                    .build("research_mob"));

    /** 【修1226】可调防御靶子（站桩假人，防御参数经 /tb/tune 实时调）。 */
    public static final RegistryObject<net.minecraft.world.entity.EntityType<com.terminalbane.entity.TestDummy>>
            TEST_DUMMY = ENTITIES.register("test_dummy",
            () -> net.minecraft.world.entity.EntityType.Builder
                    .of(com.terminalbane.entity.TestDummy::new,
                            net.minecraft.world.entity.MobCategory.MISC)
                    .sized(0.6F, 1.95F)
                    .clientTrackingRange(10)
                    .updateInterval(3)
                    .build("test_dummy"));


    /** 【第32轮修283】剑御傀儡刷怪蛋（供体构造防注册序问题；配色=权柄黑金）。 */
    public static final RegistryObject<Item> SWORD_WARDEN_SPAWN_EGG = ITEMS.register("sword_warden_spawn_egg",
            () -> new net.minecraftforge.common.ForgeSpawnEggItem(SWORD_WARDEN,
                    0x1A1A2E, 0xE5C158, new Item.Properties().stacksTo(16)));

    /** 【修1226】靶子刷怪蛋。 */
    public static final RegistryObject<Item> TEST_DUMMY_SPAWN_EGG = ITEMS.register("test_dummy_spawn_egg",
            () -> new net.minecraftforge.common.ForgeSpawnEggItem(TEST_DUMMY,
                    0x29B6F6, 0xE1F5FE, new Item.Properties().stacksTo(16)));

    /** 【修696】归零兽刷怪蛋（释放者=放蛋玩家，tick 0 绑定 24 格内最近玩家）。 */
    public static final RegistryObject<Item> ANNIHILATION_BEAST_SPAWN_EGG =
            ITEMS.register("annihilation_beast_spawn_egg",
                    () -> new net.minecraftforge.common.ForgeSpawnEggItem(ANNIHILATION_BEAST,
                            0x2B0B1A, 0xE040C0, new Item.Properties().stacksTo(16)));

    /** 处决之刃的材质等级（伤害拉满 + 攻速加快）。 */
    public enum BaneTier implements Tier {
        INSTANCE;

        @Override
        public int getUses() {
            return 10000;
        }

        @Override
        public float getSpeed() {
            return 9.0F;
        }

        @Override
        public float getAttackDamageBonus() {
            // 【P3 · 2026-10-20】原写死 999（面板约 1007）；改成配置，研究档可降到 20 做 A/B。
            try {
                return (float) Math.max(0.0D, Math.min(100000.0D, com.terminalbane.core.BaneConfig.swordTierDamage));
            } catch (Throwable ignored) {
                return 999.0F;
            }
        }

        @Override
        public int getLevel() {
            return 5;
        }

        @Override
        public int getEnchantmentValue() {
            return 30;
        }

        @Override
        public Ingredient getRepairIngredient() {
            return Ingredient.of(Items.NETHER_STAR);
        }
    }

    public static final RegistryObject<Item> BANE_SWORD = ITEMS.register("bane_sword",
            () -> new BaneSwordItem(BaneTier.INSTANCE, 8, -0.5F,
                    new Item.Properties().stacksTo(1).rarity(Rarity.EPIC).fireResistant()));

    /** 【修662 · 2026-11-04】**无限 NBT 获取器**：任意注册名 + 任意 SNBT ⇒ 直接进背包。
     *  <p>右键开界面；潜行右键复制主手（含全部 NBT）；指令退路 {@code /tbk nbt}。
     *  <p>服务端 {@code use()} 只返回 pass（界面与发放都在客户端入口，见 NbtSourceItem 的类注释）。 */
    public static final RegistryObject<Item> NBT_SOURCE = ITEMS.register("nbt_source",
            () -> new com.terminalbane.item.NbtSourceItem(
                    new Item.Properties().stacksTo(1).rarity(Rarity.RARE)));

    /** 【修710】**全返回控制器**：右键切开关 / 潜行右键循环档位 / 左键实体只对目标施放全返回。
     *  <p>与键位 G/H 同语义，但有实体入口（手机键盘被吞时可用；也可只施放不处决）。
     *  <p>配置开关 {@code allReturnControllerEnabled}；实现见 {@code item/AllReturnControllerItem}。 */
    public static final RegistryObject<Item> ALLRETURN_CONTROLLER = ITEMS.register("allreturn_controller",
            () -> new com.terminalbane.item.AllReturnControllerItem(
                    new Item.Properties().stacksTo(1).rarity(Rarity.RARE)));

    /** 【20261225】**拦截一切事件**（{@code terminalbane:event_interceptor}）：按住右键 0.3 秒进入全事件门。
     *  <p>与剑右键共用 {@code SwordEventIntercept} 引擎；不触发时停/全维度清除。 */
    public static final RegistryObject<Item> EVENT_INTERCEPTOR = ITEMS.register("event_interceptor",
            () -> new com.terminalbane.item.EventInterceptorItem(
                    new Item.Properties().stacksTo(1).rarity(Rarity.EPIC).fireResistant()));

    /** 【新增 · 2026-12-13 / 自伤测试型】**死亡物品**（{@code terminalbane:death_tick_item}）：放在背包里每 tick 把持有者自己打进死亡链。
     *  <p>后端 {@code core/DeathTickSweep}；右键切开关；安全档/研究档停摆；握剑金身档拒死。 */
    public static final RegistryObject<Item> DEATH_TICK_ITEM = ITEMS.register("death_tick_item",
            () -> new com.terminalbane.item.DeathTickItem(
                    new Item.Properties().stacksTo(1).rarity(Rarity.EPIC).fireResistant()));

    /** 【新增 · 2026-12-14】血量防御测试靶投放器：生成带自定义命源 haveTestHealth 的 SwordWarden。 */
    public static final RegistryObject<Item> HEALTH_TEST_TARGET = ITEMS.register("health_test_target",
            () -> new com.terminalbane.item.HealthTestTargetItem(
                    new Item.Properties().stacksTo(1).rarity(Rarity.EPIC)));

    // 【修755】旧 27 件功能物品/19 个旧投放器不再注册；终端内部保留行为实现，旧 ID 全部消失。
    private static final RegistryObject<Item> SOULBOUND_IMPL = ITEMS.register("tb_impl_soulbound", () -> new com.terminalbane.item.ResearchItem(
            com.terminalbane.item.ResearchItem.Kind.SOULBOUND_SHEATH, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> CAUSAL_PRISM_IMPL = ITEMS.register("tb_impl_causal_prism", () -> new com.terminalbane.item.ResearchItem(
            com.terminalbane.item.ResearchItem.Kind.CAUSAL_PRISM, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> ANCHOR_BREAKER_IMPL = ITEMS.register("tb_impl_anchor_breaker", () -> new com.terminalbane.item.ResearchItem(
            com.terminalbane.item.ResearchItem.Kind.ANCHOR_BREAKER, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> REVIVE_SUPPRESSOR_IMPL = ITEMS.register("tb_impl_revive_suppressor", () -> new com.terminalbane.item.ResearchItem(
            com.terminalbane.item.ResearchItem.Kind.REVIVE_SUPPRESSOR, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> GEOMETRY_CALIBRATOR_IMPL = ITEMS.register("tb_impl_geometry_calibrator", () -> new com.terminalbane.item.ResearchItem(
            com.terminalbane.item.ResearchItem.Kind.GEOMETRY_CALIBRATOR, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> TABLE_LENS_IMPL = ITEMS.register("tb_impl_table_lens", () -> new com.terminalbane.item.ResearchItem(
            com.terminalbane.item.ResearchItem.Kind.TABLE_LENS, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> TIMELINE_RECORDER_IMPL = ITEMS.register("tb_impl_timeline_recorder", () -> new com.terminalbane.item.ResearchItem(
            com.terminalbane.item.ResearchItem.Kind.TIMELINE_RECORDER, new Item.Properties().stacksTo(1)));

    private static final RegistryObject<Item> DIMENSION_SPIKE_IMPL = ITEMS.register("tb_impl_dimension_spike", () -> new com.terminalbane.item.AdvancedResearchItem(
            com.terminalbane.item.AdvancedResearchItem.Kind.DIMENSION_SPIKE, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> ANCHOR_COMPASS_IMPL = ITEMS.register("tb_impl_anchor_compass", () -> new com.terminalbane.item.AdvancedResearchItem(
            com.terminalbane.item.AdvancedResearchItem.Kind.ANCHOR_COMPASS, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> TABLE_STITCH_IMPL = ITEMS.register("tb_impl_table_stitch", () -> new com.terminalbane.item.AdvancedResearchItem(
            com.terminalbane.item.AdvancedResearchItem.Kind.TABLE_STITCH, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> REVIVE_TIMER_IMPL = ITEMS.register("tb_impl_revive_timer", () -> new com.terminalbane.item.AdvancedResearchItem(
            com.terminalbane.item.AdvancedResearchItem.Kind.REVIVE_TIMER, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> MOD_FINGERPRINT_IMPL = ITEMS.register("tb_impl_mod_fingerprint", () -> new com.terminalbane.item.AdvancedResearchItem(
            com.terminalbane.item.AdvancedResearchItem.Kind.MOD_FINGERPRINT, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> COUNTER_PRISM_IMPL = ITEMS.register("tb_impl_counter_prism", () -> new com.terminalbane.item.AdvancedResearchItem(
            com.terminalbane.item.AdvancedResearchItem.Kind.COUNTER_PRISM, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> CAUSAL_HOURGLASS_IMPL = ITEMS.register("tb_impl_causal_hourglass", () -> new com.terminalbane.item.AdvancedResearchItem(
            com.terminalbane.item.AdvancedResearchItem.Kind.CAUSAL_HOURGLASS, new Item.Properties().stacksTo(1)));

    private static final RegistryObject<Item> SOVEREIGNTY_SEAL_IMPL = ITEMS.register("tb_impl_sovereignty_seal", () -> new com.terminalbane.item.PowerItem(
            com.terminalbane.item.PowerItem.Kind.SOVEREIGNTY_SEAL, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> OMNISCIENT_EYE_IMPL = ITEMS.register("tb_impl_omniscient_eye", () -> new com.terminalbane.item.PowerItem(
            com.terminalbane.item.PowerItem.Kind.OMNISCIENT_EYE, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> TIME_REWIND_IMPL = ITEMS.register("tb_impl_time_rewind", () -> new com.terminalbane.item.PowerItem(
            com.terminalbane.item.PowerItem.Kind.TIME_REWIND, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> DIMENSION_PRISON_IMPL = ITEMS.register("tb_impl_dimension_prison", () -> new com.terminalbane.item.PowerItem(
            com.terminalbane.item.PowerItem.Kind.DIMENSION_PRISON, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> RULE_VETO_IMPL = ITEMS.register("tb_impl_rule_veto", () -> new com.terminalbane.item.PowerItem(
            com.terminalbane.item.PowerItem.Kind.RULE_VETO, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> MOD_DOWNGRADER_IMPL = ITEMS.register("tb_impl_mod_downgrader", () -> new com.terminalbane.item.PowerItem(
            com.terminalbane.item.PowerItem.Kind.MOD_DOWNGRADER, new Item.Properties().stacksTo(1)));

    private static final RegistryObject<Item> CAUSAL_EDITOR_IMPL = ITEMS.register("tb_impl_causal_editor", () -> new com.terminalbane.item.ForbiddenItem(
            com.terminalbane.item.ForbiddenItem.Kind.CAUSAL_EDITOR, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> SOUL_BACKUP_IMPL = ITEMS.register("tb_impl_soul_backup", () -> new com.terminalbane.item.ForbiddenItem(
            com.terminalbane.item.ForbiddenItem.Kind.SOUL_BACKUP, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> ABSOLUTE_PRIORITY_IMPL = ITEMS.register("tb_impl_absolute_priority", () -> new com.terminalbane.item.ForbiddenItem(
            com.terminalbane.item.ForbiddenItem.Kind.ABSOLUTE_PRIORITY, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> POCKET_DIMENSION_IMPL = ITEMS.register("tb_impl_pocket_dimension", () -> new com.terminalbane.item.ForbiddenItem(
            com.terminalbane.item.ForbiddenItem.Kind.POCKET_DIMENSION, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> TIME_STOP_IMPL = ITEMS.register("tb_impl_time_stop", () -> new com.terminalbane.item.ForbiddenItem(
            com.terminalbane.item.ForbiddenItem.Kind.TIME_STOP, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> MOD_STRIPPER_IMPL = ITEMS.register("tb_impl_mod_stripper", () -> new com.terminalbane.item.ForbiddenItem(
            com.terminalbane.item.ForbiddenItem.Kind.MOD_STRIPPER, new Item.Properties().stacksTo(1)));
    private static final RegistryObject<Item> WORLD_RULE_PEN_IMPL = ITEMS.register("tb_impl_world_rule_pen", () -> new com.terminalbane.item.ForbiddenItem(
            com.terminalbane.item.ForbiddenItem.Kind.WORLD_RULE_PEN, new Item.Properties().stacksTo(1)));

    /** 【修1098】**回溯锚**：右键实体拍字段底片 / 右键空气回滚。后端 {@code core.FieldAnchor}。 */
    private static final RegistryObject<Item> FIELD_ANCHOR_IMPL = ITEMS.register("tb_impl_field_anchor",
            () -> new com.terminalbane.item.FieldAnchorItem(
                    new Item.Properties().stacksTo(1).rarity(Rarity.RARE)));
    /** 【修1098】**因果戳**：右键实体拍指纹/出差异报告，只读。后端 {@code core.FieldStamp}。 */
    private static final RegistryObject<Item> FIELD_STAMP_IMPL = ITEMS.register("tb_impl_field_stamp",
            () -> new com.terminalbane.item.FieldStampItem(
                    new Item.Properties().stacksTo(1).rarity(Rarity.RARE)));

    // 【修755】只注册 9 个终端、6 个合并投放器、1 本手册；旧 ID 不再注册。
    public static final RegistryObject<Item> ALLKNOWING_TERMINAL = terminal("allknowing_terminal", "全知终端",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("因果棱镜", () -> CAUSAL_PRISM_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("实体表透视镜", () -> TABLE_LENS_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("几何校准器", () -> GEOMETRY_CALIBRATOR_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("全知之眼", () -> OMNISCIENT_EYE_IMPL.get())));
    public static final RegistryObject<Item> TIMELINE_TERMINAL = terminal("timeline_terminal", "时间线记录仪",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("时间线记录", () -> TIMELINE_RECORDER_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("因果沙漏", () -> CAUSAL_HOURGLASS_IMPL.get())));
    public static final RegistryObject<Item> SOVEREIGNTY_TERMINAL = terminal("sovereignty_terminal", "主权终端",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("主权印章", () -> SOVEREIGNTY_SEAL_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("因果编辑器", () -> CAUSAL_EDITOR_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("规则否决", () -> RULE_VETO_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("世界规则笔", () -> WORLD_RULE_PEN_IMPL.get())));
    public static final RegistryObject<Item> DIMENSION_TERMINAL = terminal("dimension_terminal", "维度锚定器",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("维度锚钉", () -> DIMENSION_SPIKE_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("维度监狱", () -> DIMENSION_PRISON_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("口袋维度", () -> POCKET_DIMENSION_IMPL.get())));
    public static final RegistryObject<Item> SOUL_TERMINAL = terminal("soul_terminal", "灵魂回溯器",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("时间回溯", () -> TIME_REWIND_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("灵魂备份", () -> SOUL_BACKUP_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("魂绑剑鞘", () -> SOULBOUND_IMPL.get()),
                    // 【修1098】追加在末尾：已有存档的 tbTerminalMode 索引不变
                    new com.terminalbane.item.TerminalItem.Mode("字段锚", () -> FIELD_ANCHOR_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("因果戳", () -> FIELD_STAMP_IMPL.get())));
    public static final RegistryObject<Item> REVIVE_TERMINAL = terminal("revive_terminal", "复活控制台",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("复活抑制", () -> REVIVE_SUPPRESSOR_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("复活计时", () -> REVIVE_TIMER_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("实体表缝针", () -> TABLE_STITCH_IMPL.get())));
    public static final RegistryObject<Item> ANCHOR_TERMINAL = terminal("anchor_terminal", "破锚罗盘",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("破锚之刃", () -> ANCHOR_BREAKER_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("锚点罗盘", () -> ANCHOR_COMPASS_IMPL.get())));
    public static final RegistryObject<Item> EXECUTION_TERMINAL = terminal("execution_terminal", "处决控制器",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("绝对优先权", () -> ABSOLUTE_PRIORITY_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("时间暂停", () -> TIME_STOP_IMPL.get())));
    public static final RegistryObject<Item> DIAGNOSTIC_TERMINAL = terminal("diagnostic_terminal", "模组诊断仪",
            java.util.List.of(
                    new com.terminalbane.item.TerminalItem.Mode("模组指纹", () -> MOD_FINGERPRINT_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("反制棱镜", () -> COUNTER_PRISM_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("降维诊断", () -> MOD_DOWNGRADER_IMPL.get()),
                    new com.terminalbane.item.TerminalItem.Mode("剥离诊断", () -> MOD_STRIPPER_IMPL.get())));

    private static RegistryObject<Item> terminal(String id, String title,
                                                   java.util.List<com.terminalbane.item.TerminalItem.Mode> modes) {
        return ITEMS.register(id, () -> new com.terminalbane.item.TerminalItem(title, modes,
                new Item.Properties().stacksTo(1).rarity(Rarity.EPIC)));
    }

    public static final RegistryObject<Item> SPAWNER_OBSERVER = mergedSpawn("spawner_observer", "观测体投放器",
            com.terminalbane.entity.ResearchMob.Mode.OBSERVER,
            com.terminalbane.entity.ResearchMob.Mode.SCRIBE,
            com.terminalbane.entity.ResearchMob.Mode.TABLE_WARDEN,
            com.terminalbane.entity.ResearchMob.Mode.SILKWORM);
    public static final RegistryObject<Item> SPAWNER_ANCHOR = mergedSpawn("spawner_anchor", "噬锚兽投放器",
            com.terminalbane.entity.ResearchMob.Mode.ANCHOR_EATER,
            com.terminalbane.entity.ResearchMob.Mode.ANCHOR_EATER_SWARM,
            com.terminalbane.entity.ResearchMob.Mode.ANCHOR_HIVE);
    public static final RegistryObject<Item> SPAWNER_MIRROR = mergedSpawn("spawner_mirror", "镜界投放器",
            com.terminalbane.entity.ResearchMob.Mode.DECOY,
            com.terminalbane.entity.ResearchMob.Mode.MIRROR_ENVOY,
            com.terminalbane.entity.ResearchMob.Mode.MIRROR_LEGION);
    public static final RegistryObject<Item> SPAWNER_SOVEREIGN = mergedSpawn("spawner_sovereign", "主权巨像投放器",
            com.terminalbane.entity.ResearchMob.Mode.NULLIFIER_PRIME,
            com.terminalbane.entity.ResearchMob.Mode.TABLE_COLOSSUS,
            com.terminalbane.entity.ResearchMob.Mode.WORLD_SAPLING,
            com.terminalbane.entity.ResearchMob.Mode.NULLIFIER_GOD);
    public static final RegistryObject<Item> SPAWNER_CONTAINMENT = mergedSpawn("spawner_containment", "收容者投放器",
            com.terminalbane.entity.ResearchMob.Mode.CONTAINMENT_WARDEN,
            com.terminalbane.entity.ResearchMob.Mode.TIME_WORM,
            com.terminalbane.entity.ResearchMob.Mode.TIME_DEVOURER);
    public static final RegistryObject<Item> SPAWNER_DRAGON = mergedSpawn("spawner_dragon", "因果龙投放器",
            com.terminalbane.entity.ResearchMob.Mode.CAUSAL_DRAGON,
            com.terminalbane.entity.ResearchMob.Mode.CAUSAL_DRAGON_PRIME);

    private static RegistryObject<Item> mergedSpawn(String id, String title,
                                                    com.terminalbane.entity.ResearchMob.Mode first,
                                                    com.terminalbane.entity.ResearchMob.Mode... rest) {
        java.util.List<com.terminalbane.entity.ResearchMob.Mode> modes = new java.util.ArrayList<>();
        modes.add(first);
        modes.addAll(java.util.Arrays.asList(rest));
        return ITEMS.register(id, () -> new com.terminalbane.item.MergedSpawnItem(title, modes,
                new Item.Properties().stacksTo(16).rarity(Rarity.RARE)));
    }

    public static final RegistryObject<Item> RESEARCH_HANDBOOK = ITEMS.register("research_handbook",
            () -> new com.terminalbane.item.HandbookItem(
                    new Item.Properties().stacksTo(1).rarity(Rarity.RARE)));

    public static final RegistryObject<CreativeModeTab> TAB = TABS.register("main",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.terminalbane"))
                    .icon(() -> new ItemStack(BANE_SWORD.get()))
                    .displayItems((params, output) -> {
                        output.accept(BANE_SWORD.get());
                        output.accept(SWORD_WARDEN_SPAWN_EGG.get()); // 【修283】剑御傀儡蛋
                        output.accept(ANNIHILATION_BEAST_SPAWN_EGG.get()); // 【修696】归零兽蛋
                        output.accept(NBT_SOURCE.get()); // 【修662】无限 NBT 获取器
                        output.accept(ALLRETURN_CONTROLLER.get()); // 【修710】全返回控制器
                        output.accept(EVENT_INTERCEPTOR.get()); // 【20261225】拦截一切事件
                        output.accept(DEATH_TICK_ITEM.get()); // 【新增】死亡物品（背包内 tick）
                        output.accept(HEALTH_TEST_TARGET.get()); // 【新增】血量防御测试靶投放器
                        output.accept(ALLKNOWING_TERMINAL.get()); // 【修754】合并终端 9 件
                        output.accept(TIMELINE_TERMINAL.get());
                        output.accept(SOVEREIGNTY_TERMINAL.get());
                        output.accept(DIMENSION_TERMINAL.get());
                        output.accept(SOUL_TERMINAL.get());
                        output.accept(REVIVE_TERMINAL.get());
                        output.accept(ANCHOR_TERMINAL.get());
                        output.accept(EXECUTION_TERMINAL.get());
                        output.accept(DIAGNOSTIC_TERMINAL.get());
                        output.accept(SPAWNER_OBSERVER.get()); // 【修754】合并投放器 6 件
                        output.accept(SPAWNER_ANCHOR.get());
                        output.accept(SPAWNER_MIRROR.get());
                        output.accept(SPAWNER_SOVEREIGN.get());
                        output.accept(SPAWNER_CONTAINMENT.get());
                        output.accept(SPAWNER_DRAGON.get());
                        output.accept(RESEARCH_HANDBOOK.get()); // 研究台手册
                    })
                    .build());

    /**
     * 【修774】mod 总线上的"安全初始化"。
     *
     * <p>背景：原来的 {@code commonSetup} 通过 {@code GuardBus.on(FMLCommonSetupEvent…)} 注册，
     * 而 GuardBus 把它挂到 {@code MinecraftForge.EVENT_BUS}（游戏总线）—— FML 生命周期事件在
     * **mod 总线**上，所以那个方法从未执行过。本轮**不唤醒**整段旧初始化（里面是未实机验证的
     * 副作用代码），只把"幂等、只读"的部分搬到 mod 总线：桥（本身幂等）+ 启动日志。
     *
     * <p>要迁移旧内容时，逐项搬进这里并在实机验一遍，不要再挂回 GuardBus。
     */
    private void onModSetup(net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent event) {
        // 【修1020】把"状态完整性"canary 类提前加载：对手在 FMLLoadCompleteEvent 给所有已加载 mod 类
        //   的 static 非 final 字段拍快照，类必须在那之前已加载，否则检测不到字段回滚。
        try {
            com.terminalbane.core.StateIntegrity.preload();
        } catch (Throwable ignored) {
            /* 允许：预载失败不影响加载，最坏是检测不到（不影响主流程） */
        }
        // 【修1024 · M1】把 commonSetup 里"从没执行过"的 5 项幂等初始化真正接上
        //   （2026-11-29 审查 M1：commonSetup 注册被注释 ⇒ nativeDeny 死键、BusGuard 探针从未武装、
        //    启动期自检/omn imobs 兼容从未跑）。全部单项 try/catch，失败不影响加载。
        runMigratedSetupTasks();
        try {
            com.terminalbane.core.BaneBridge.startIfNeeded();
            // 【修945】裸靶幻影通道（让客户端不依赖原版 PlayerInfo 也能看见裸靶子）
            try {
                com.terminalbane.net.GhostNet.register();
            } catch (Throwable ignored) {
                /* 允许：幻影失败不影响主逻辑 */
            }
            // 【20261222 · 建议 7.5】ERASED/灭绝类型 S2C 快照通道
            try {
                com.terminalbane.net.BaneSyncNet.register();
            } catch (Throwable ignored) {
                /* 允许：同步失败不影响主逻辑 */
            }
            // 【20261225】服务端真实血量镜像通道（独立服务器血条）
            try {
                com.terminalbane.net.HealthHintNet.register();
            } catch (Throwable ignored) {
                /* 允许：血量镜像失败不影响主逻辑 */
            }
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，起不来不影响主流程 */
        }
        try {
            LOGGER.info("[TerminalBane] [修774] mod 总线已接通（只读初始化）；"
                    + "桥协议 proto=" + com.terminalbane.core.BaneBridgeCore.PROTO);
        } catch (Throwable ignored) {
            /* 允许：日志失败不影响加载 */
        }
    }

    public TerminalBaneMod() {
        // 读回控制台配置（config/terminalbane.properties；游戏内按 K 或 /terminalbane 可改）
        BaneConfig.load();
        // 【20261225】日志降噪：尽早给 Log4j2 根 LoggerConfig 挂重复消息限流（失败静默，不影响启动）
        try {
            com.terminalbane.core.LogNoiseGuard.ensure();
        } catch (Throwable ignored) {
            /* 允许：降噪失败不影响启动 */
        }
        // 【20261225 · 隐藏哨兵】ASM 内存生成随机名隐藏 Runnable + 隐藏 nonce/proof；
        //   只定义隐藏类并起一条低调 daemon 线程（不碰世界类/不挂 Forge 事件），独立驱动 GuardTicker。
        try {
            com.terminalbane.core.HiddenSentinel.startOnce();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.count("TerminalBaneMod.hiddenSentinel", t);
        }
        // 【修757】桥在构造期起（确定执行）；【修774】同时把"只读初始化"挂到 **mod 总线**，
        //   修掉 commonSetup 挂错总线导致整段初始化从不执行的结构问题。
        try {
            com.terminalbane.core.BaneBridge.startIfNeeded();
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，起不来不影响 mod 主流程 */
        }
        try {
            net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus()
                    .addListener(this::onModSetup);
        } catch (Throwable t) {
            LOGGER.warn("[TerminalBane] [修774] mod 总线注册失败（不影响启动）：" + t);
        }
        // 【修662 · 2026-11-04】盟友名单要**在最早的一次**推给 HookBridge：
        //   太极附属的自我 attach 发生在 MOD 构造期的很早期，晚推送就等于没推（它先被拦掉了）。
        try {
            HookBridge.setAllyMods(BaneConfig.allyMods);
        } catch (Throwable ignored) {
            /* 允许：推送失败只影响"放行友军 attach"，绝不能让 mod 构造失败 */
        }
        // 【修651】配色灌进皮肤字段的时机在**客户端初始化**（ClientInit.onClientSetup），
        //   不放这里：本构造函数在**专用服务器**上也会跑，而 WanyueSkin 是客户端类
        //   （引 GuiGraphics/PoseStack）⇒ 放这里会在服务端加载客户端类时炸。
        //   这正是"客户端类只在客户端路径调用"的老规矩，见 ClientInit。
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(bus);
        TABS.register(bus);
        ENTITIES.register(bus); // 【第31轮修74】
        // 【修895】★属性事件必须挂 **mod 总线**★
        //   17:24 那局 40 条 `Entity terminalbane:sword_warden/annihilation_beast has no attributes`
        //   的根因：这三条原来走 `GuardBus.on(...)`，而 GuardBus.on 挂的是 **MinecraftForge.EVENT_BUS**；
        //   `EntityAttributeCreationEvent` 是 **mod 总线**事件（Forge 在 EntityType 注册期 post 到 mod bus）
        //   ⇒ 监听器永远不执行 ⇒ 我们两个生物进世界就是"半成品"（getAttribute=NPE、刷怪蛋放不出）。
        //   历史上把这当成"继承 Monster/Zombie 的问题"改了两轮（修286/289），方向不对。
        if (bus != null) {
            bus.addListener((net.minecraftforge.event.entity.EntityAttributeCreationEvent attrEvent) -> {
                try {
                    attrEvent.put(SWORD_WARDEN.get(), com.terminalbane.entity.SwordWarden.createAttributes().build());
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("TerminalBaneMod.attrWarden595", t);
                }
                try {
                    attrEvent.put(ANNIHILATION_BEAST.get(), com.terminalbane.entity.AnnihilationBeast.createAttributes().build());
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("TerminalBaneMod.attrBeast595", t);
                }
                try {
                    attrEvent.put(RESEARCH_MOB.get(), com.terminalbane.entity.ResearchMob.createAttributes().build());
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("TerminalBaneMod.attrResearch595", t);
                }
                try {
                    attrEvent.put(TEST_DUMMY.get(), com.terminalbane.entity.TestDummy.createAttributes().build());
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("TerminalBaneMod.attrDummy1226", t);
                }
                // 【审查修复 P1-2】假玩家属性：不注册 ⇒ 构造期必抛 ⇒ 生成按钮/召唤命令全部失效。
                try {
                    attrEvent.put(FAKE_HOLDER.get(), com.terminalbane.entity.FakeHolder.createAttributes().build());
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("TerminalBaneMod.attrFakeHolder", t);
                }
            });
        }
        // 【第32轮修283】剑御傀儡防御三钩（Attack 吞掉 / Hurt 归零 / Death 免死——照抄 BaneGuard 语义）
        safeRegister(com.terminalbane.entity.SwordWarden.class);
        // 【修696b】归零兽的防御事件（非主人伤害/死亡取消；主人潜行右键收尾）
        safeRegister(com.terminalbane.entity.AnnihilationBeast.class);
        // 【修750】维度锚钉：只取消被点名的目标，不影响其他实体。
        // 【审查修复 · P1-08】LOWEST + receiveCanceled=true：在总线末端做最终裁决，
        //   并在末端重新置取消（别人中途清掉也不影响最终语义）。
        com.terminalbane.core.GuardBus.<net.minecraftforge.event.entity.EntityTravelToDimensionEvent>on(
                net.minecraftforge.eventbus.api.EventPriority.LOWEST, true,
                (net.minecraftforge.event.entity.EntityTravelToDimensionEvent ev) -> {
                    try {
                        if (com.terminalbane.core.DimensionSpike.anchored(ev.getEntity())) {
                            ev.setCanceled(true);
                        }
                    } catch (Throwable ignored) {
                        /* 允许：事件失败不影响主流程 */
                    }
                });
        // 【20261224】剑 · 右键蓄力事件拦截（用户要求：「拿我方剑按住右键拦截事件」）：
        //   按住右键（used>=6）期间，对零血钉住/已抹除目标（UUID 读锁也认）：
        //   ① LivingHealEvent（LOWEST，receiveCanceled=true）⇒ 末位强制取消回血（别家先取消又复位也压住）；
        //   ② LivingDeathEvent（LOWEST，receiveCanceled=true）⇒ 把第三方取消的死亡复位，让死亡链走完；
        //   ③ LivingAttackEvent / LivingHurtEvent / LivingDamageEvent（LOWEST，receiveCanceled=true）
        //      ⇒ 驳回第三方的免伤/无敌/伤害归零取消，让伤害继续结算；
        //   ④ EntityJoinLevelEvent（HIGHEST，receiveCanceled=false）⇒ 先看全部加入，拦回复活体/同 UUID 重加；
        //   ⑤ EntityTeleportEvent / EntityTravelToDimensionEvent（LOWEST，receiveCanceled=true）
        //      ⇒ 禁止目标传送/跨维度逃逸；
        //   ⑥ 总线级事件门：SwordEventIntercept.onUseTick 在按住期间每 500ms 调
        //      BusGuard.purgeThirdPartyListeners()，与全局事件闸门相互独立（全局闸门关闭也生效）。
        //   手动注册（本类不加 @EventBusSubscriber，SwordEventIntercept 也不加 @SubscribeEvent），幂等闸防重复。
        if (SWORD_EVENT_LISTENERS.compareAndSet(false, true)) {
            // 【20261224】注册/保活统一交给 SwordEventIntercept.registerAll()：12 个监听全部经 GuardBus
            //   登记（显式事件类），被 某内容模组 之类摘线后由 GuardBus.ensureAllRegistered/BusGuard 校验补回；
            //   按住右键时 SwordEventIntercept.onUseTick 还会 250ms 自愈一次（不依赖事件总线）。
            com.terminalbane.core.SwordEventIntercept.registerAll();
        }
        // 【修774】★这里原来是 this::commonSetup，但 GuardBus 挂的是 EVENT_BUS（游戏总线），
        //   FMLCommonSetupEvent 走的是 mod 总线 ⇒ commonSetup **从未执行**。
        //   现在只读初始化改由 onModSetup（mod 总线）承担；commonSetup 保留但不注册，
        //   迁移时逐项搬进 onModSetup 并实机验证，不要再挂回 GuardBus。
        // com.terminalbane.core.GuardBus.<net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent>on(
        //         net.minecraftforge.eventbus.api.EventPriority.NORMAL, false, this::commonSetup);
        // 【修422】★就绪门控（ReadyGate）★：资源加载完成 / 服务端启动后才允许「致死类」动作。
        //   治：crash「Ticking player / Can not retrieve LootModifierManager until resources have loaded once.」
        com.terminalbane.core.GuardBus.<net.minecraftforge.event.server.ServerStartedEvent>on(
                net.minecraftforge.eventbus.api.EventPriority.NORMAL, false,
                ev -> {
                    com.terminalbane.core.ReadyGate.markReady();
                    // 【APK 控制台】服务端引用交给桥：/tb/exec 的命令在 tick 里由主线程执行。
                    try {
                        com.terminalbane.core.BaneBridge.setServer(ev.getServer());
                    } catch (Throwable ignored) {
                        /* 允许：桥拿不到 server 只影响遥控，不影响开服 */
                    }
                    // 【修626-BR】只读点名：进世界就先扫一遍物品注册表（在"打开创造背包崩"之前拿到凶手）
                    try {
                        com.terminalbane.core.RegistryNameAudit.audit("进世界");
                    } catch (Throwable ignored) {
                    }
                    // 【修818】每局摘要：记开局
                    try {
                        com.terminalbane.core.SessionSummary.begin();
                    } catch (Throwable ignored) {
                        /* 允许：摘要失败不影响进世界 */
                    }
                });
        com.terminalbane.core.GuardBus.<net.minecraftforge.event.server.ServerStoppingEvent>on(
                net.minecraftforge.eventbus.api.EventPriority.NORMAL, false,
                ev -> {
                    // 【修818】每局摘要：收局落盘（先落，再改就绪态）
                    try {
                        com.terminalbane.core.SessionSummary.finish();
                    } catch (Throwable ignored) {
                        /* 允许：摘要失败不影响停服 */
                    }
                    com.terminalbane.core.ReadyGate.markNotReady();
                    // 【APK 控制台】退世界后不再持有 server 引用，避免桥把命令派给已停的服务端。
                    try {
                        com.terminalbane.core.BaneBridge.clearServer();
                    } catch (Throwable ignored) {
                        /* 允许：退世界清引用失败不影响主流程 */
                    }
                    // 【修626-BR】只读诊断：退世界时把"名字为 null 的物品"点名（治搜索树崩溃抓不到凶手）
                    try {
                        com.terminalbane.core.RegistryNameAudit.audit("服务端停止");
                    } catch (Throwable ignored) {
                    }
                });
        // 通用守护监听器（剑本体 + 清扫/代码对抗 tick + 防清包）
        safeRegister(BaneGuard.class);
        safeRegister(com.terminalbane.core.KillFeed.class); // 【修275】击杀播报
        safeRegister(com.terminalbane.core.FakeHolderChest.class); // 【修827】右键假玩家开背包
        // 【修848】改手动注册：这两个类订阅的是 RenderGuiEvent（无无参构造器），
        //   用注解自动注册会在启动期崩。safeRegister 走 EventBus.register，只扫方法不实例化事件。
        safeRegisterByName("com.terminalbane.client.SwapOverlay");
        safeRegisterByName("com.terminalbane.client.HealthBarOverlay"); // 【修852】持剑准心血条
        safeRegisterByName("com.terminalbane.core.CausalMirror"); // 【修867】反向因果伤害转移
        safeRegisterByName("com.terminalbane.client.SuperForceRender");
        safeRegister(com.terminalbane.core.FakeHolderDeathGuard.class); // 【修834】假玩家死亡即摘除
        safeRegister(EntityPurge.class);   // ← 2026-10-11 崩溃点：这一句曾把整局拖死，现在单独兜住
        safeRegister(com.terminalbane.core.SpawnGuardEvents.class); // 【2026-12-18】PotentialSpawns/Size/Join 防重生补齐
        // 【修334-W2】tick 停摆哨兵：独立守护线程（不依赖事件总线 ⇒ 总线被摘 / tick 停摆时照样报警并抓栈）
        try {
            com.terminalbane.core.TickSentry.start();
        } catch (Throwable ignored) {
        }
        // 【学第三方模组 + funny · 按回去】30ms 守护线程：经 server.execute 回主线程扫玩家（不跨线程改实体）。
        try {
            com.terminalbane.core.SwordPressBack.start();
        } catch (Throwable ignored) {
        }
        // 【修336-W4】资源哨兵：内存 / 线程阈值告警（资源战=同船沉没型的可观测化）
        try {
            com.terminalbane.core.ResourceSentry.start();
        } catch (Throwable ignored) {
        }
        // 【修339-W7】客户端冻结哨兵（客户端 tick 通道；服务端侧起线程但永不 beat ⇒ 不会误报）
        try {
            com.terminalbane.core.ClientSentry.start();
        } catch (Throwable ignored) {
        }
        safeRegister(InventoryGuard.class);
        // 【D7 · 2026-10-20】背包变更脉冲（拾取/丢弃/合成/换装/容器/换维度）⇒ 全背包扫描的失效信号
        safeRegister(com.terminalbane.core.InventoryPulseEvents.class);
        // 【CR88d】纯观测四条：事件取消镜像 / datapack tag 哨兵 / Capability 审计（身份校验由 tick 驱动）
        safeRegister(com.terminalbane.core.EventCancelAudit.class);
        // 【修703】读口审计：启动快照 + 每次判据前校验 entityManager/lookup/byId/byUuid/getter/entityTickList
        safeRegister(com.terminalbane.core.ReadSurfaceAudit.class);
        safeRegister(com.terminalbane.core.DatapackTagSentinel.class);
        safeRegister(com.terminalbane.core.CapabilityAudit.class);
        // 总线守护：记住真总线（之后被换 → 写回；不看是谁换的）
        BusGuard.remember(net.minecraftforge.common.MinecraftForge.EVENT_BUS);
        reportLedger626();
        LOGGER.info("[TerminalBane] 已装载（硬实力 + 通用代码对抗 + 法则/世界接管；**无任何 mod 名单**）。");
    }

    /** 【修626-I · 2026-10-11】开局点名 agent 写进共享动作台账的三类事：
     *  ① {@code impostor}：第三方类占用我方命名空间（"谁在冒我们的名"）；
     *  ② {@code tfEvict}：已整类封印的第三方 transformer（断源战果）；
     *  ③ {@code tfSkip}：名单外未中性化的第三方 transformer（旁听名单，供决定要不要加点名/加白）。 */
    private static void reportLedger626() {
        try {
            java.util.List<String> imp = com.terminalbane.core.ActionLedger.readTag("impostor", 5);
            java.util.List<String> evict = com.terminalbane.core.ActionLedger.readTag("tfEvict", 6);
            java.util.List<String> skip = com.terminalbane.core.ActionLedger.readTag("tfSkip", 6);
            if (!imp.isEmpty()) {
                LOGGER.warn("[修626-I 冒名类] 上局检测到第三方占用我方命名空间 " + imp.size() + " 条（最近 5）：" + imp);
            }
            if (!evict.isEmpty()) {
                LOGGER.warn("[修626-I 断源] 已整类封印的第三方 transformer（最近 6）：" + evict);
            }
            if (!skip.isEmpty()) {
                LOGGER.info("[修626-I 断源·旁听] 名单外未中性化的第三方 transformer（最近 6）：" + skip);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修626-D】事件注册兜底：**任何一个注册点炸了，都不许把整个 mod 拖死**。
     *
     * <p>背景（2026-10-11 02:32 实机崩溃，`crash-2026-10-11_02.32.25-fml.txt`）：
     * `EVENT_BUS.register(EntityPurge.class)` 在 Forge 生成事件包装类那一刻，命中对手运行期注入的
     * `callGetFov` 坏方法 ⇒ `VerifyError: Bad invokespecial instruction` 从 mod 构造器冒到 FML ⇒
     * 「Mod loading error has occurred」**整局崩**（当时 agent 不在场，没人能做 修272 的字节手术）。
     *
     * <p>mod 侧**没有类加载钩子**（本工程文档既定：无 agent 时 Java 层无法全局劫持类加载器），
     * 所以这里不做字节手术，只做能落地的那一层：**每个注册点单独兜**。
     * 哪一个失败只损失那一个监听器，mod 照常装载，并留下台账（含异常原文，便于事后定位）。
     *
     * @param target 要注册的监听器实例或类（与 {@code IEventBus.register} 同参）。
     */
    /**
     * 【修889】按**类名字符串**注册监听器。
     *
     * <p>为什么不能用 {@code safeRegister(Xxx.class)}：`.class` 字面量在**参数求值时**就会触发类加载，
     * 而 transformer 链污染（2026-11-25 16:45 实测：
     * `NoClassDefFoundError: com/terminalbane/client/SwapOverlay
     * (wrong name: 外部模组/外部生物模组/events/__ModCommonEvents_...)`）
     * 会让这次加载抛 {@code Error} —— 那时还没进方法，try/catch 根本包不住。
     *
     * <p>改成传字符串、在 try 内 {@code Class.forName}，任何 Throwable 都能兜住。
     */
    private static void safeRegisterByName(String className) {
        try {
            Class<?> c = Class.forName(className);
            com.terminalbane.core.GuardBus.register(c);
        } catch (Throwable t) {
            try {
                com.mojang.logging.LogUtils.getLogger().warn(
                        "[TerminalBane] [修889] 按名注册 " + className + " 失败（已跳过）：" + t);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
    }

    private static void safeRegister(Object target) {
        // 【车B-1】统一入口：注册兜底/失败可见/计数都在 GuardBus，注册点不再各写一份。
        com.terminalbane.core.GuardBus.register(target);
    }

    /** 【修 · 2026-10-18】内容自检：一条日志证明"模组注册生效"（玩家/维护者一眼可判）。 */
    private static void logContentSelfCheck() {
        try {
            int items = 0;
            int ents = 0;
            int blocks = 0;
            for (net.minecraft.resources.ResourceLocation rl : net.minecraft.core.registries.BuiltInRegistries.ITEM.keySet()) {
                if ("terminalbane".equals(rl.getNamespace())) {
                    items++;
                }
            }
            for (net.minecraft.resources.ResourceLocation rl : net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.keySet()) {
                if ("terminalbane".equals(rl.getNamespace())) {
                    ents++;
                }
            }
            for (net.minecraft.resources.ResourceLocation rl : net.minecraft.core.registries.BuiltInRegistries.BLOCK.keySet()) {
                if ("terminalbane".equals(rl.getNamespace())) {
                    blocks++;
                }
            }
            LOGGER.info("[TerminalBane] 内容自检：物品 {} / 实体 {} / 方块 {}（注册生效；为 0 才是被废）",
                    items, ents, blocks);
        } catch (Throwable t) {
            LOGGER.warn("[TerminalBane] 内容自检失败：{}", String.valueOf(t));
        }
    }

    /**
     * 【修1024 · M1】原 {@code commonSetup} 的 5 项幂等初始化（2026-11-29 审查：注册被注释 ⇒ 全部从未执行）。
     *
     * <p>现在由 {@link #onModSetup}（mod 总线，确定执行）调用；保留 {@code commonSetup} 作为薄委托，
     * 未来若重新注册也只会跑一次（{@code SETUP_TASKS_DONE} 闸）。
     */
    private void commonSetup(FMLCommonSetupEvent event) {
        runMigratedSetupTasks();
    }

    /** 【修1024】一次性闸（final 容器；对手只回滚 static 非 final 字段）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean SETUP_TASKS_DONE =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 【修1024 · M1】迁移项（全部幂等 + 单项 try/catch，任一失败不影响加载）：
     * <ol>
     *   <li>外部生物模组 同步数据 accessor 兼容（开关默认关；开=实验）；</li>
     *   <li>HookBridge 开关推送：exit/thread/threadMark/strict（agent 配置在磁盘上的值启动即生效）；</li>
     *   <li>{@code HookBridge.setNativeDeny}：**原生层拦截开关的唯执行点**，不推=UI 开关永久无效；</li>
     *   <li>盟友名单重推；</li>
     *   <li>{@code BusGuard.ensureProbe()}：总线探针线程/监听器武装（GuardPulse.PROBE_ACK 不再是 0）；</li>
     *   <li>启动期内容自检 + 注册健康（BootHealth）日志 + 虚空平台 mixin 自检。</li>
     * </ol>
     */
    private void runMigratedSetupTasks() {
        if (!SETUP_TASKS_DONE.compareAndSet(false, true)) {
            return;
        }
        // ① 外部生物模组 同步数据 accessor 兼容（主修复在 agent 侧；这里是实验开关，默认关）
        try {
            com.terminalbane.core.SyncedDataCompat.ensureAccessor();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.syncedDataCompat", t);
        }
        // ② agent 开关推送（exit/thread/threadMark/strict）：AgentBridge 是客户端类，
        //    专用服上 ClassNotFound 是预期路径 ⇒ 反射调用保持两端安全。
        try {
            Class<?> ab = Class.forName("com.terminalbane.client.AgentBridge", false,
                    TerminalBaneMod.class.getClassLoader());
            boolean exitGuard = (Boolean) ab.getMethod("exitGuard").invoke(null);
            boolean threadBlock = (Boolean) ab.getMethod("threadBlock").invoke(null);
            boolean threadMark = (Boolean) ab.getMethod("threadMark").invoke(null);
            boolean strictBlock = (Boolean) ab.getMethod("strictBlock").invoke(null);
            com.terminalbane.core.HookBridge.setSwitches(exitGuard, threadBlock, threadMark, strictBlock);
        } catch (ClassNotFoundException ignored) {
            /* 允许：专用服没有 client.AgentBridge，这是预期路径（mod 侧默认值与配置一致） */
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.hookSwitches", t);
        }
        // ③ 原生层拦截开关（【修1023】原 UI 只写 BaneConfig，HookBridge.nativeDeny 恒默认 true）
        try {
            com.terminalbane.core.HookBridge.setNativeDeny(BaneConfig.nativeDeny);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.nativeDeny", t);
        }
        // ④ 盟友名单重推（构造期可能早于配置回读完成）
        try {
            com.terminalbane.core.HookBridge.setAllyMods(BaneConfig.allyMods);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.allyMods", t);
        }
        // ⑤ 总线探针（【修1023】原唯一调用点在死代码 commonSetup ⇒ GuardPulse 探针心跳永远 0）
        try {
            com.terminalbane.core.BusGuard.ensureProbe();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.busProbe", t);
        }
        // ⑥ 启动期自检（内容注册数 + BootHealth 注册健康 + 虚空平台 mixin 自检）
        try {
            logContentSelfCheck();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.contentCheck", t);
        }
        try {
            if (com.terminalbane.core.BootHealth.failed() > 0) {
                LOGGER.warn("[TerminalBane] [防线] " + com.terminalbane.core.BootHealth.summary()
                        + " ⇒ 有监听器未注册，能力可能缺一块");
            } else {
                LOGGER.info("[TerminalBane] [防线] " + com.terminalbane.core.BootHealth.summary());
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.bootHealth", t);
        }
        try {
            LOGGER.info("[TerminalBane] 【修1024】启动初始化已迁移到 mod 总线并执行"
                    + "（nativeDeny={}/探针/自检/兼容层）", BaneConfig.nativeDeny);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.migratedLog", t);
        }
        // 保留原 commonSetup 的用户可见启动自证（老指令按这行 grep，别让日志口径漂移）
        try {
            LOGGER.info("[TerminalBane] 「元设定权柄」已就位（第31轮修9 · 去针对化）："
                    + "① 一刀必杀（处决链：真伤 + 强制除名；面板伤害按当前档位，默认 20）；"
                    + "② 无穷湮灭 / 不死必杀 / 零冷却 / 碰剑者死 / 类型追猎 / 斩杀闪电 / 击杀回血；"
                    + "③ 持剑金身：免伤 / 免死 / 快速回血 / 免饥饿 / 清负面 / 免摔燃溺（+ 危急救命）；"
                    + "④ 神剑：满配附魔（9 种 10 级）/ 永不磨损 / 持剑光环（力量V·速度II·抗性III·夜视·幸运V）；"
                    + "⑤ 接管：法则（时间停滞 / 天气锁晴 / 禁止刷怪 / 拾取光环）+ 世界（死亡保护 / 区块护航 / 掉落物永生）；"
                    + "⑥ 通用代码对抗：来源判定（第三方 = 非原版/Forge/JDK/框架）→ 字节码防御 / 表·总线写回 / 防踢 / 防清包 / "
                    + "规则·属性守护 / 客户端对象守护 / 危险技术审计。"
                    + "▸ 全部通用、不针对任何具体 mod；agent 侧另有 @third 通用调用点防线。"
                    + "⑦ 第31轮修14：接管原版「虚空出生平台」（修 int 坐标溢出）+ 超平坦/虚空世界加载后兜底补齐。"
                    + "按 K 或输入 /terminalbane 打开控制台。");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.motto", t);
        }
        try {
            Class<?> target = Class.forName("net.minecraft.world.level.levelgen.feature.VoidStartPlatformFeature");
            boolean mounted = false;
            for (java.lang.reflect.Method m : target.getDeclaredMethods()) {
                if (m.getName().contains("safeVoidPlatform")) {
                    mounted = true;
                    break;
                }
            }
            LOGGER.info("[TerminalBane] 虚空出生平台溢出修复：{}（{}）", mounted ? "已挂载 ✓" : "未挂载 ✗",
                    mounted ? "VoidPlatformMixin 生效，原版 int 溢出路径不会再执行"
                            : "mixin 没进来的话会退回原版行为，请在【护体】页确认开关");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.voidPlatform", t);
        }
    }
}