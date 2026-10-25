package com.terminalbane.core;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraftforge.server.ServerLifecycleHooks;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 【CR88d · K6】**datapack tag 哨兵**：只读扫描数据包标签，发现
 * {@code replace:true} 把 {@code bypasses_*} 之类关键标签整组替换掉。
 *
 * <p>为什么需要它：{@code DeathCard} 只是**读** {@code bypasses_armor/invulnerability/resistance}
 * 这三个标签；如果对手用一个 datapack 的 {@code "replace": true} 把整组标签清空/改小，
 * 我们的“真伤/破甲”就会静默降级，而日志里不会有任何一行。这里在服务端启动后扫一遍
 * {@code data/<namespace>/tags/**} 资源：同时出现 {@code bypasses_} 与 {@code "replace": true}
 * 就记一条（文件名 + 计数）。纯读，不写任何资源。
 *
 * <p>边界：只扫服务端资源管理器能看到的 tags；不解析 JSON 语义（只看“replace:true + bypasses_”这个
 * 结构性指纹），所以宁可多报一条，也不假装能证明“哪个标签被改成了什么”。
 */
public final class DatapackTagSentinel {

    private static final Pattern REPLACE_TRUE =
            Pattern.compile("\"replace\"\\s*:\\s*true", Pattern.CASE_INSENSITIVE);
    private static final AtomicLong SCANS = new AtomicLong();
    private static final AtomicLong SUSPICIOUS = new AtomicLong();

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

    /** 只读扫描：统计 tags 资源里“replace:true 且提到 bypasses_”的文件。 */
    public static void scan(MinecraftServer server) {
        if (server == null) {
            return;
        }
        SCANS.incrementAndGet();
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
                        ActionLedger.record("tagSentinel", msg);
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
            SilentWatch.note("DatapackTagSentinel.scan", t);
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "标签哨兵=扫" + SCANS.get() + "/疑" + SUSPICIOUS.get();
    }

    /** 清空统计（测试隔离用）。 */
    public static void reset() {
        SCANS.set(0L);
        SUSPICIOUS.set(0L);
    }
}
