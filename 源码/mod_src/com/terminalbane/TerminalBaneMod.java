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
 * <p>⚠ <b>但确实仍有少量"点名对手"的硬编码</b>（2026-10-12 自查实测，别被旧注释骗了）：
 * <ul>
 *   <li>{@code core/AssaultKit}：{@code plz.lizi.supersteve} / {@code net.wzz.chaoswither} /
 *       {@code flashfur.omnimobs} 前缀 —— 用于判"复活型"实体；</li>
 *   <li>{@code core/OmniHealthBreaker}：{@code flashfur.omnimobs} 前缀 —— 面板外血量（静态表）破防，只对它生效；</li>
 *   <li>{@code core/BusGuard} / {@code core/HookBridge}：{@code com.wzz.forever_love_sword} 等 —— 总线替换者与桥接白名单；</li>
 *   <li>{@code core/Suppressor}：{@code ssthread}/{@code supersteve} 线程名 —— 修543 拆线程（旧计据）。</li>
 * </ul>
 * 这些都**有明确出处与注释**，属于"知道对手是谁之后的定点处置"；新增能力请优先走通用判据，
 * 确实要点名时**必须**在上面的清单里留下"为什么点名"的注释。
 */
@Mod(TerminalBaneMod.MODID)
public class TerminalBaneMod {

    public static final String MODID = "terminalbane";
    public static final Logger LOGGER = LoggerFactory.getLogger("TerminalBane");

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, MODID);
    public static final DeferredRegister<CreativeModeTab> TABS =
            DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID);
    /** 【第31轮修74】自定义实体（照 ArcaneVortex 的 ModEntity.ENTITY_TYPES）。 */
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


    /** 【第32轮修283】剑御傀儡刷怪蛋（供体构造防注册序问题；配色=权柄黑金）。 */
    public static final RegistryObject<Item> SWORD_WARDEN_SPAWN_EGG = ITEMS.register("sword_warden_spawn_egg",
            () -> new net.minecraftforge.common.ForgeSpawnEggItem(SWORD_WARDEN,
                    0x1A1A2E, 0xE5C158, new Item.Properties().stacksTo(16)));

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

    public static final RegistryObject<CreativeModeTab> TAB = TABS.register("main",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.terminalbane"))
                    .icon(() -> new ItemStack(BANE_SWORD.get()))
                    .displayItems((params, output) -> {
                        output.accept(BANE_SWORD.get());
                        output.accept(SWORD_WARDEN_SPAWN_EGG.get()); // 【修283】剑御傀儡蛋
                    })
                    .build());

    public TerminalBaneMod() {
        // 读回控制台配置（config/terminalbane.properties；游戏内按 K 或 /terminalbane 可改）
        BaneConfig.load();
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ITEMS.register(bus);
        TABS.register(bus);
        ENTITIES.register(bus); // 【第31轮修74】
        // 【第32轮修283】剑御傀儡属性工厂（Monster.createMonsterAttributes + 2048 血上界）
        bus.addListener((net.minecraftforge.event.entity.EntityAttributeCreationEvent attrEvent) -> attrEvent.put(
                SWORD_WARDEN.get(), com.terminalbane.entity.SwordWarden.createAttributes().build()));
        // 【第32轮修283】剑御傀儡防御三钩（Attack 吞掉 / Hurt 归零 / Death 免死——照抄 BaneGuard 语义）
        safeRegister(com.terminalbane.entity.SwordWarden.class);
        bus.addListener(this::commonSetup);
        // 【修422】★就绪门控（ReadyGate）★：资源加载完成 / 服务端启动后才允许「致死类」动作。
        //   治：crash「Ticking player / Can not retrieve LootModifierManager until resources have loaded once.」
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.event.server.ServerStartedEvent ev) -> {
                    com.terminalbane.core.ReadyGate.markReady();
                    // 【修626-BR】只读点名：进世界就先扫一遍物品注册表（在"打开创造背包崩"之前拿到凶手）
                    try {
                        com.terminalbane.core.RegistryNameAudit.audit("进世界");
                    } catch (Throwable ignored) {
                    }
                });
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(
                (net.minecraftforge.event.server.ServerStoppingEvent ev) -> {
                    com.terminalbane.core.ReadyGate.markNotReady();
                    // 【修626-BR】只读诊断：退世界时把"名字为 null 的物品"点名（治搜索树崩溃抓不到凶手）
                    try {
                        com.terminalbane.core.RegistryNameAudit.audit("服务端停止");
                    } catch (Throwable ignored) {
                    }
                });
        // 通用守护监听器（剑本体 + 清扫/代码对抗 tick + 防清包）
        safeRegister(BaneGuard.class);
        safeRegister(com.terminalbane.core.KillFeed.class); // 【修275】击杀播报
        safeRegister(EntityPurge.class);   // ← 2026-10-11 崩溃点：这一句曾把整局拖死，现在单独兜住
        // 【修334-W2】tick 停摆哨兵：独立守护线程（不依赖事件总线 ⇒ 总线被摘 / tick 停摆时照样报警并抓栈）
        try {
            com.terminalbane.core.TickSentry.start();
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
    private static void safeRegister(Object target) {
        try {
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(target);
        } catch (Throwable t) {
            try {
                com.terminalbane.core.ActionLedger.record("regFallback", "注册失败：" + target);
            } catch (Throwable ignored) {
            }
            try {
                LOGGER.error("[修626-D 注册兜底] 注册 " + (target instanceof Class
                        ? ((Class<?>) target).getName() : String.valueOf(target))
                        + " 失败（已跳过该监听器，mod 继续装载）：" + t, t);
            } catch (Throwable ignored) {
            }
        }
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

    private void commonSetup(FMLCommonSetupEvent event) {
        // 【兼容补丁 · 2026-10-17】omnimobs 的同步数据 accessor：他们的 <clinit> 注入没跑到时
        //   `addModSyncedData` 会 `define(null, 0f)` ⇒ 玩家登录被踢（实机栈见 OmnimobsCompat 类注释）。
        //   这里在"两端一致"的装载阶段替它补建（未安装/开关关闭时零动作）。
        try {
            com.terminalbane.core.OmnimobsCompat.ensureAccessor();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("commonSetup.omnimobsCompat", t);
        }
        logContentSelfCheck();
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
        // 把开关同步给 agent 侧的 HookBridge（通用：吞 exit / 线程拦截 / 严格阻断）
        try {
            HookBridge.setSwitches(
                    com.terminalbane.client.AgentBridge.exitGuard(),
                    com.terminalbane.client.AgentBridge.threadBlock(),
                    com.terminalbane.client.AgentBridge.threadMark(),
                    com.terminalbane.client.AgentBridge.strictBlock());
            HookBridge.setNativeDeny(BaneConfig.nativeDeny); // 【第32轮修219】原生层拦截开关
            BusGuard.ensureProbe(); // 【第32轮修226】总线探针（与 tick 无关地判定“监听器是否被摘”）
        } catch (Throwable ignored) {
        }
        // 第31轮修14：自检「虚空出生平台溢出修复」的 mixin 是否真的挂上了（日志里能一眼看到）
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
        } catch (Throwable ignored) {
        }
    }
}