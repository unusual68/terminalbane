package com.terminalbane.core;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 【CR88d · K6】【tbred-20261123 · B1】**datapack tag 哨兵**：只读扫描数据包标签面，
 * 看「底牌的 bypass 面还在不在」。
 *
 * <p>为什么需要补：旧判据是「正文含 {@code bypasses_} 且正文命中 {@code "replace":true}」——
 * 红队 R1（{@code 20-attack/R1-tag-shadow}）实测 9 个样本只有 1 个控制正例报警：
 * {@code bypasses_} 这个词在**文件名**上、不在正文里，所以连 {@code {"replace":true,"values":[]}}
 * 这种“设计目标场景”都漏；而 {@code listResources} 只给生效的那一份，我方原文件被覆盖后不可见。
 *
 * <p>现在的判据分两层（纯逻辑在 {@link TagEvidence}，可真值表测试）：
 * <ol>
 *   <li><b>注册表正向存在性（权威）</b>：{@code registryAccess().registryOrThrow(DAMAGE_TYPE)}
 *       的 {@code getTag(...)} 成员里有没有 {@code terminalbane:tb_death_card}。
 *       拿不到注册表（客户端/未就绪/未知 tag 抛异常）⇒ 标 <b>未核</b>，<b>不许当通过</b>。</li>
 *   <li><b>结构归因（按资源路径）</b>：{@code getResourceStack} 拿同一路径的每包正文 +
 *       {@code getResource} 拿生效正文，判定 {@code replace:true} 全表重写 / {@code remove} 摘我方 /
 *       空 values / 正文还在但注册表没有。</li>
 * </ol>
 * 另加**伤害类型面**：{@code data/terminalbane/damage_type/tb_death_card.json} 是否被删/换
 * ⇒ 台账写「伤害类型缺失」（{@code DeathCard.strike} 读不到类型时会静默 {@code return false}，零台账）。
 *
 * <p>纪律：只读、只记账、只提示（audit-first，**不下刀**）；同一 id 10 秒一条（{@link GuardEvents} 节流），
 * 嫌疑板同 source+root 60 秒一条（{@link SuspectsFile} 节流）。
 * 开关：{@code tagSentinel}（总闸，默认开）、{@code tagSentinelPositive}（正向+结构+伤害类型面，默认开）。
 */
public final class DatapackTagSentinel {

    private static final Pattern REPLACE_TRUE =
            Pattern.compile("\"replace\"\\s*:\\s*true", Pattern.CASE_INSENSITIVE);
    /** 扫描轮数。 */
    private static final AtomicLong SCANS = new AtomicLong();
    /** 旧否定式指纹命中数（保留，不回归）。 */
    private static final AtomicLong SUSPICIOUS = new AtomicLong();
    /** 正向面可疑条目累计（缺/遮蔽归因/替换/摘除/矛盾）。 */
    private static final AtomicLong SURFACE_MISS = new AtomicLong();
    /** 正向面“未核”累计（拿不到注册表）。 */
    private static final AtomicLong SURFACE_UNV = new AtomicLong();
    /** 聊天栏提示节流（10 秒）。 */
    private static final long CHAT_MS = 10_000L;
    private static volatile long lastChat;
    /** 当前扫描的服务端（给 Sink 的聊天通路用；扫描是同步的，不需要锁）。 */
    private static volatile MinecraftServer CURRENT_SERVER;
    /** 最近一轮可疑摘要（界面用）。 */
    private static volatile String lastSummary = "-";
    /** 随包本体（classpath）缓存；读不到 ⇒ null（伤害类型面判“未核”）。 */
    private static volatile String selfCard;
    private static volatile boolean selfCardTried;

    private DatapackTagSentinel() {
    }

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        try {
            if (!BaneConfig.tagSentinel || event == null || event.getServer() == null) {
                return;
            }
            scan(event.getServer());
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.onServerStarted", t);
        }
    }

    /** 【CR88f · M-4】数据包重载（/reload）也会触发 TagsUpdatedEvent ⇒ 重扫，别只在开局扫一次。 */
    @SubscribeEvent
    public static void onTagsUpdated(TagsUpdatedEvent event) {
        try {
            if (!BaneConfig.tagSentinel || event == null) {
                return;
            }
            // TagsUpdatedEvent 不带 server；用当前服务端（客户端侧为 null，自然跳过）。
            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                scan(server);
            }
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.onTagsUpdated", t);
        }
    }

    /** 扫描入口：先跑旧否定式指纹（不回归），再跑正向面。 */
    public static void scan(MinecraftServer server) {
        if (server == null) {
            return;
        }
        SCANS.incrementAndGet();
        scanNegative(server);
        if (BaneConfig.tagSentinelPositive) {
            scanPositive(server);
        }
    }

    /** 旧口径：正文里同时出现 {@code bypasses_} 与 {@code "replace":true}（保留，作为旁证）。 */
    private static void scanNegative(MinecraftServer server) {
        int suspicious = 0;
        try {
            Map<ResourceLocation, Resource> tags =
                    server.getResourceManager().listResources("tags", rl -> true);
            if (tags == null || tags.isEmpty()) {
                return;
            }
            for (Map.Entry<ResourceLocation, Resource> en : tags.entrySet()) {
                if (en == null || en.getValue() == null) {
                    continue;
                }
                try (InputStream in = en.getValue().open()) {
                    String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    if (text.indexOf("bypasses_") < 0 || !REPLACE_TRUE.matcher(text).find()) {
                        continue;
                    }
                    suspicious++;
                    SUSPICIOUS.incrementAndGet();
                    if (suspicious <= 8) {
                        String msg = "[CR88d 标签哨兵] " + en.getKey()
                                + " 同时含 replace:true 与 bypasses_*（关键标签可能被整组替换）";
                        GuardEvents.reportThrottled("tagSentinel:" + en.getKey(), msg);
                        ActionLedger.record("标签面", msg);
                    }
                } catch (Throwable t) {
                    SilentWatch.note("DatapackTagSentinel.read", t);
                }
            }
            if (suspicious > 0) {
                GuardEvents.reportThrottled("tagSentinelSummary",
                        "[CR88d 标签哨兵] 本轮扫描发现 " + suspicious + " 个可疑 tag 文件（共 "
                                + tags.size() + " 个 tags 资源）");
            }
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.scanNegative", t);
        }
    }

    /**
     * 正向面：4 个 {@code bypasses_*} 标签的「注册表成员 + 每包正文 + 生效正文」＋ 伤害类型文件。
     * 全部数据交给 {@link TagEvidence} 判定，这里只负责读数与记账。
     */
    private static void scanPositive(MinecraftServer server) {
        try {
            List<TagEvidence.Obs> obs = new ArrayList<TagEvidence.Obs>();
            List<String> packs = new ArrayList<String>();
            for (String tagId : TagEvidence.PROTECTED_TAGS) {
                ResourceLocation file = locate(TagEvidence.tagFile(tagId));
                if (file == null) {
                    continue;
                }
                List<Resource> stack = stackOf(server, file);
                List<String> texts = new ArrayList<String>(stack.size());
                String pack = "?";
                for (Resource r : stack) {
                    if (r == null) {
                        continue;
                    }
                    pack = r.sourcePackId();
                    texts.add(read(r));
                }
                String effective = effectiveText(server, file, texts);
                obs.add(new TagEvidence.Obs(tagId, registryHasCard(server, tagId), effective, texts));
                packs.add(pack);
            }
            List<TagEvidence.Verdict> verdicts = TagEvidence.judgeAll(obs);

            // 伤害类型面：删/换 tb_death_card.json ⇒ DeathCard.strike 静默 return false（这里补台账）
            ResourceLocation cardFile = locate(TagEvidence.CARD_FILE);
            List<String> cardTexts = new ArrayList<String>();
            String cardPack = "?";
            if (cardFile != null) {
                for (Resource r : stackOf(server, cardFile)) {
                    if (r == null) {
                        continue;
                    }
                    cardPack = r.sourcePackId();
                    cardTexts.add(read(r));
                }
            }
            TagEvidence.Verdict card = TagEvidence.judgeDamageType(
                    TagEvidence.CARD_FILE, cardTexts, selfCardText());
            verdicts.add(card);
            packs.add(cardPack);

            report(server, verdicts, packs);
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.scanPositive", t);
        }
    }

    /** 记账 + 嫌疑板 + 聊天（只提示）：判定与文案在 {@link TagEvidence#report}（可真值表/端到端测试）。 */
    private static void report(MinecraftServer server, List<TagEvidence.Verdict> verdicts, List<String> packs) {
        CURRENT_SERVER = server;
        TagEvidence.Report r = TagEvidence.report(verdicts, packs, SINK);
        SURFACE_MISS.addAndGet(r.missing);
        SURFACE_UNV.addAndGet(r.unverified);
        lastSummary = r.summary;
    }

    /** 真实记账落点：台账 / 嫌疑板 / 事件环 / 聊天（全部经节流，只提示，不下刀）。 */
    private static final TagEvidence.Sink SINK = new TagEvidence.Sink() {
        @Override
        public void ledger(String tag, String detail) {
            try {
                ActionLedger.record(tag, detail);
            } catch (Throwable t) {
                SilentWatch.note("DatapackTagSentinel.sinkLedger", t);
            }
        }

        @Override
        public void suspect(String source, String detail, String root) {
            try {
                SuspectsFile.note(source, detail, root);
            } catch (Throwable t) {
                SilentWatch.note("DatapackTagSentinel.sinkSuspect", t);
            }
        }

        @Override
        public void event(String key, String msg) {
            try {
                GuardEvents.reportThrottled(key, msg);
            } catch (Throwable t) {
                SilentWatch.note("DatapackTagSentinel.sinkEvent", t);
            }
        }

        @Override
        public void chat(String msg) {
            MinecraftServer server = CURRENT_SERVER;
            if (server != null) {
                DatapackTagSentinel.chat(server, msg);
            }
        }
    };

    /** 聊天栏提示（服务端广播；10 秒节流；只提示）。 */
    private static void chat(MinecraftServer server, String msg) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastChat < CHAT_MS) {
                return;
            }
            lastChat = now;
            for (net.minecraft.server.level.ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (p != null) {
                    p.displayClientMessage(net.minecraft.network.chat.Component.literal("§c[数据面]§r " + msg), false);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.chat", t);
        }
    }

    /** {@code namespace:path} ⇒ ResourceLocation；非法返回 null。 */
    private static ResourceLocation locate(String id) {
        try {
            if (id == null) {
                return null;
            }
            int c = id.indexOf(':');
            if (c <= 0 || c + 1 >= id.length()) {
                return null;
            }
            return new ResourceLocation(id.substring(0, c), id.substring(c + 1));
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.locate", t);
            return null;
        }
    }

    /** 同一路径的每包资源（低→高优先级）；读不到给空表。 */
    private static List<Resource> stackOf(MinecraftServer server, ResourceLocation file) {
        try {
            List<Resource> stack = server.getResourceManager().getResourceStack(file);
            return stack == null ? new ArrayList<Resource>() : stack;
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.stackOf", t);
            return new ArrayList<Resource>();
        }
    }

    /** 生效正文：优先 {@code getResource}（运行时真值），拿不到退回栈尾。 */
    private static String effectiveText(MinecraftServer server, ResourceLocation file, List<String> texts) {
        try {
            // 1.20.1：ResourceProvider.getResource(...) 返回 Optional<Resource>（不是 Resource）
            java.util.Optional<Resource> r = server.getResourceManager().getResource(file);
            if (r != null && r.isPresent()) {
                return read(r.get());
            }
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.effective", t);
        }
        return texts.isEmpty() ? null : texts.get(texts.size() - 1);
    }

    private static String read(Resource r) {
        try (InputStream in = r.open()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.readOne", t);
            return "";
        }
    }

    /**
     * 注册表正向存在性：{@code getTag(...)} 的成员里有没有 {@code terminalbane:tb_death_card}。
     *
     * @return TRUE=有；FALSE=没有；null=拿不到（注册表为 null / 未知 tag 抛异常）⇒ 判“未核”
     */
    private static Boolean registryHasCard(MinecraftServer server, String tagId) {
        try {
            ResourceLocation id = locate(tagId);
            if (id == null) {
                return null;
            }
            Registry<DamageType> reg = server.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE);
            if (reg == null) {
                return null;
            }
            Optional<HolderSet.Named<DamageType>> tag =
                    reg.getTag(net.minecraft.tags.TagKey.create(Registries.DAMAGE_TYPE, id));
            if (tag == null) {
                return null;
            }
            if (!tag.isPresent()) {
                return Boolean.FALSE;
            }
            ResourceLocation card = locate(TagEvidence.CARD);
            HolderSet.Named<DamageType> set = tag.get();
            return Boolean.valueOf(set.stream().anyMatch(h -> holderIs(h, card)));
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.registryRead", t);
            return null;
        }
    }

    private static boolean holderIs(Holder<DamageType> h, ResourceLocation card) {
        if (h == null || card == null) {
            return false;
        }
        try {
            Optional<ResourceKey<DamageType>> key = h.unwrapKey();
            return key != null && key.isPresent() && card.equals(key.get().location());
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.holderIs", t);
            return false;
        }
    }

    /** 随包本体（用于“内容是否被换”比对）；只读一次，读不到返回 null。 */
    private static String selfCardText() {
        if (selfCardTried) {
            return selfCard;
        }
        selfCardTried = true;
        try (InputStream in = DatapackTagSentinel.class.getResourceAsStream(
                "/data/terminalbane/damage_type/tb_death_card.json")) {
            if (in != null) {
                selfCard = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (Throwable t) {
            SilentWatch.note("DatapackTagSentinel.selfCard", t);
        }
        return selfCard;
    }

    /** 自证行片段：扫N/疑M/缺K/未核J。 */
    public static String line() {
        return "标签哨兵=扫" + SCANS.get() + "/疑" + SUSPICIOUS.get()
                + "/缺" + SURFACE_MISS.get() + "/未核" + SURFACE_UNV.get();
    }

    /** 最近一轮的正向面摘要（界面一行）。 */
    public static String lastSummary() {
        return lastSummary;
    }

    /** 清空统计（测试隔离用）。 */
    public static void reset() {
        SCANS.set(0L);
        SUSPICIOUS.set(0L);
        SURFACE_MISS.set(0L);
        SURFACE_UNV.set(0L);
        lastSummary = "-";
        lastChat = 0L;
        selfCard = null;
        selfCardTried = false;
        CURRENT_SERVER = null;
    }
}
