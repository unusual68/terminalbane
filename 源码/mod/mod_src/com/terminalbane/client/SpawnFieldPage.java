package com.terminalbane.client;

import com.terminalbane.client.ModernOptions.BooleanOption;
import com.terminalbane.client.ModernOptions.ButtonOption;
import com.terminalbane.client.ModernOptions.CategoryOption;
import com.terminalbane.client.ModernOptions.DoubleSliderOption;
import com.terminalbane.client.ModernOptions.LabelOption;
import com.terminalbane.client.ModernOptions.StatusOption;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.NearbyTypeField;
import com.terminalbane.core.SilentWatch;
import com.terminalbane.core.SpawnField;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 【C-F 附近活体类型扫描 · 随身禁生场】界面页。
 *
 * <p>由 Lead 在 {@code BaneConfigScreen.PAGE_TABLE} 注册（{@code SpawnFieldPage::buildSpawnFieldPage}）。
 * 本页只做展示与显式确认：</p>
 * <ul>
 *   <li>开关/半径/按存档落盘；</li>
 *   <li>「扫描附近活体类型」：客户端取单人服务端 {@link MinecraftServer}，在服务端线程调用
 *       {@link NearbyTypeField#scan(ServerPlayer)}，回到客户端线程刷新页面；</li>
 *   <li>预览行：每行一个按钮，标签含 ☑/☐、[原版]/[非原版]、类型 key、×数量；点击在服务端线程切换勾选后刷新；</li>
 *   <li>确认：加入随身场（只在我周围生效）/ 单独加入全局禁生（显式）；清除随身场 / 清除预览；</li>
 *   <li>状态行：随身场摘要、附近扫描摘要、当前已选数。</li>
 * </ul>
 *
 * <p>非单人存档或线程异常一律 fail-safe 提示并计数；页面构建整体 try/catch + {@link SilentWatch}。</p>
 */
public final class SpawnFieldPage {

    /** 最近一次操作回显（刷新页面后仍可见）。 */
    private static volatile String lastNotice = "";

    private SpawnFieldPage() {
    }

    /** 服务端回调（在服务端线程执行，返回给客户端显示的一行提示）。 */
    private interface ServerAction {
        String run(MinecraftServer srv, UUID playerId, Minecraft mc);
    }

    /** 页面入口：供 BaneConfigScreen.PAGE_TABLE 注册。 */
    public static void buildSpawnFieldPage(BaneConfigScreen host) {
        try {
            build(host);
        } catch (Throwable t) {
            SilentWatch.note("SpawnFieldPage.build", t);
            try {
                host.add(new LabelOption("§c[随身禁生场] 页面构建失败：" + t.getClass().getSimpleName()));
            } catch (Throwable fallback) {
                SilentWatch.note("SpawnFieldPage.build.fallback", fallback);
            }
        }
    }

    private static void build(BaneConfigScreen host) {
        host.add(new CategoryOption("随身禁生场 · 附近活体类型扫描（预览确认后生效）"));
        host.add(new LabelOption("§7说明：扫描你周围活体类型 → 预览勾选 → 确认后写入「随身场」（跟随你的位置，只在场半径内对你选中的类型停 tick / 拒绝加入）或「显式全局禁生」。"
                + "非原版类型默认勾选，原版需手动点选；玩家 / 我方 / 盟友 / 已移除 / 已死永不入库。"));
        if (lastNotice != null && !lastNotice.isEmpty()) {
            host.add(new LabelOption(lastNotice));
        }
        host.add(new BooleanOption("随身禁生场总开关", "开：随身场对命中类型停 tick / 拒绝加入；关：效果不生效，但已配置的场数据仍会维护（方便稍后恢复）。默认开。",
                () -> BaneConfig.spawnFieldGuard, v -> BaneConfig.spawnFieldGuard = v));
        host.add(new DoubleSliderOption("附近扫描半径（格）", "「扫描附近活体类型」检查玩家周围多大的范围（16..256，默认 128）。只影响扫描，不影响场半径。",
                () -> {
                    return (double) BaneConfig.nearbyTypeScanRange;
                }, v -> {
                    BaneConfig.nearbyTypeScanRange = (int) Math.round(v);
                }, 16.0D, 256.0D, 16.0D, true));
        host.add(new DoubleSliderOption("随身场半径（格）", "随身场生效范围（8..256，默认 128）；场随玩家位置移动。",
                () -> {
                    return (double) BaneConfig.spawnFieldRadius;
                }, v -> {
                    BaneConfig.spawnFieldRadius = (int) Math.round(v);
                }, 8.0D, 256.0D, 8.0D, true));
        host.add(new BooleanOption("随身场按存档落盘", "开：随身场按「存档路径哈希」写入独立文件，换世界加载对应文件、重启后仍在；关：只在本局内存生效。默认关。",
                () -> BaneConfig.nearbyTypeBanPersist, v -> BaneConfig.nearbyTypeBanPersist = v));

        host.add(new CategoryOption("① 扫描与预览"));
        host.add(new ButtonOption("扫描附近活体类型", "扫描你周围配置半径内的活体类型，按数量列出供勾选。只统计非玩家/非我方/非盟友/未移除未死的实体；单次最多检查 1024 只、显示 64 类。仅单人存档可用。",
                "扫描", b -> withServer(host, b, (srv, id, mc) -> {
                    ServerPlayer sp = srv.getPlayerList().getPlayer(id);
                    if (sp == null) {
                        return "§c拿不到服务端玩家对象";
                    }
                    NearbyTypeField.Preview p = NearbyTypeField.scan(sp);
                    if (p == null) {
                        return "§c扫描失败（详见日志/计数）";
                    }
                    return "§a扫描完成：发现 " + p.totalTypes + " 类（显示 " + p.rows.size() + "）｜检查实体 "
                            + p.scannedEntities + "｜默认勾选 " + p.selectedCount;
                })));

        Minecraft mc = null;
        UUID playerId = null;
        NearbyTypeField.Preview preview = null;
        try {
            mc = Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                playerId = mc.player.getUUID();
                preview = NearbyTypeField.preview(playerId);
            }
        } catch (Throwable t) {
            SilentWatch.note("SpawnFieldPage.preview.read", t);
        }
        if (preview == null) {
            host.add(new LabelOption("§7当前没有扫描预览；点上方「扫描」后在此勾选类型。"));
        } else {
            String when;
            try {
                when = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date(preview.scannedAtMs));
            } catch (Throwable t) {
                SilentWatch.note("SpawnFieldPage.preview.time", t);
                when = "?";
            }
            host.add(new LabelOption("§7最近扫描 §f" + when + "§7｜半径 §f" + preview.radius
                    + "§7｜维度 §f" + preview.dimension + "§7｜检查实体 §f" + preview.scannedEntities
                    + "§7｜类型 §f" + preview.rows.size() + "§7/" + preview.totalTypes
                    + "§7｜已勾选 §f" + preview.selectedCount));
            if (preview.rows.isEmpty()) {
                host.add(new LabelOption("§7（该范围内没有可入库的活体类型）"));
            }
            for (NearbyTypeField.Row row : preview.rows) {
                try {
                    final String key = row.typeKey;
                    String label = (row.selected ? "§a☑ " : "§7☐ ")
                            + (row.vanilla ? "§b[原版] " : "§e[非原版] ")
                            + "§f" + row.typeKey + " §7×" + row.count;
                    String tip = "显示名：" + row.displayName + "｜点击切换勾选（只改本预览，确认前不生效）"
                            + (row.vanilla ? "｜原版类型默认不选，需手动勾选" : "｜非原版类型默认勾选");
                    host.add(new ButtonOption(label, tip, row.selected ? "取消" : "勾选", b ->
                            withServer(host, b, (srv, id, m) -> {
                                boolean nowSelected = NearbyTypeField.toggle(id, key);
                                return nowSelected ? "§a已勾选 " + key : "§7已取消勾选 " + key;
                            })));
                } catch (Throwable t) {
                    SilentWatch.note("SpawnFieldPage.preview.row", t);
                }
            }
        }

        host.add(new CategoryOption("② 确认（显式；确认前不改任何禁生名单）"));
        host.add(new ButtonOption("加入随身禁生场（只在我周围生效）", "把当前勾选的类型写入我的随身场：场跟随我的位置、半径内的这些类型被拒绝加入并停 tick；下线/换维自动清理。仅影响场半径内，不影响别处。",
                "加入随身场", b -> withServer(host, b, (srv, id, m) -> {
                    ServerPlayer sp = srv.getPlayerList().getPlayer(id);
                    if (sp == null) {
                        return "§c拿不到服务端玩家对象";
                    }
                    int selectedNow = NearbyTypeField.selectedKeys(id).size();
                    if (selectedNow <= 0) {
                        return "§e未勾选任何类型（原版类型需手动勾选）";
                    }
                    int added = NearbyTypeField.confirmField(sp);
                    if (added < 0) {
                        return "§c确认失败（线程/玩家异常）";
                    }
                    return "§a已加入随身场：新增 " + added + " 类（共勾选 " + selectedNow + " 类）｜" + SpawnField.line();
                })));
        host.add(new ButtonOption("单独加入全局禁生（显式）", "把当前勾选的类型逐个加入显式全局禁生（ExtinctionStore.markTypeKey，原因=附近扫描确认）：全局拒绝加入（含远处/新生成）。"
                        + "默认只在本局内存生效；开启「灭绝名单落盘（extinctionPersist）」时才落盘。请确认确实要全局禁止。",
                "全局禁生", b -> withServer(host, b, (srv, id, m) -> {
                    ServerPlayer sp = srv.getPlayerList().getPlayer(id);
                    if (sp == null) {
                        return "§c拿不到服务端玩家对象";
                    }
                    int selectedNow = NearbyTypeField.selectedKeys(id).size();
                    if (selectedNow <= 0) {
                        return "§e未勾选任何类型（原版类型需手动勾选）";
                    }
                    int added = NearbyTypeField.confirmGlobal(sp);
                    if (added < 0) {
                        return "§c确认失败（线程/玩家异常）";
                    }
                    return "§a已显式加入全局禁生：新增 " + added + " 类（共勾选 " + selectedNow + " 类）";
                })));
        host.add(new ButtonOption("清除我的随身场", "只清除我自己的随身场（不影响其他玩家/全局禁生名单）；若开了按存档落盘，会同步写回文件。",
                "清场", b -> withServer(host, b, (srv, id, m) -> {
                    boolean removed = SpawnField.clear(id);
                    return removed ? "§a已清除我的随身场｜" + SpawnField.line() : "§7当前没有我的随身场";
                })));
        host.add(new ButtonOption("清除扫描预览", "清掉当前扫描结果与勾选（不动任何已确认的名单/场）。",
                "清预览", b -> withServer(host, b, (srv, id, m) -> {
                    boolean removed = NearbyTypeField.clearPreview(id);
                    return removed ? "§a已清除扫描预览" : "§7当前没有扫描预览";
                })));

        host.add(new CategoryOption("③ 状态"));
        host.add(new StatusOption(() -> SpawnField.line()));
        host.add(new StatusOption(() -> NearbyTypeField.line()));
        final UUID idForSelected = playerId;
        host.add(new StatusOption(() -> {
            try {
                return "当前预览已选类型数：" + NearbyTypeField.selectedKeys(idForSelected).size()
                        + (BaneConfig.nearbyTypeBanPersist ? "｜按存档落盘=开" : "｜按存档落盘=关（仅内存）");
            } catch (Throwable t) {
                SilentWatch.note("SpawnFieldPage.status.selected", t);
                return "当前预览已选类型数：?";
            }
        }));
        host.add(new LabelOption("§8提示：扫描/勾选/确认均通过服务端线程执行；多人服务器暂不支持此页的操作。"
                + "全局禁生与随身场都要显式点确认，未确认前不会改变任何实体行为。"));
    }

    /**
     * 统一按钮流程：客户端线程取单人服务端与玩家 UUID → 服务端线程执行 action →
     * 回到客户端线程 setMessage + 刷新页面；非单人存档/异常 fail-safe 提示并留痕。
     */
    private static void withServer(BaneConfigScreen host, Button button, ServerAction action) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                setMessage(button, "§c未进入游戏");
                return;
            }
            MinecraftServer srv = mc.getSingleplayerServer();
            if (srv == null) {
                SilentWatch.count("SpawnFieldPage.notSingleplayer");
                setMessage(button, "§c仅单人存档可用（多人服务器暂不支持）");
                return;
            }
            UUID id = mc.player.getUUID();
            setMessage(button, "§e已排队（服务端线程）…");
            srv.execute(() -> {
                try {
                    String result = action == null ? null : action.run(srv, id, mc);
                    mc.execute(() -> {
                        try {
                            String msg = result == null ? "§c操作失败" : result;
                            lastNotice = msg;
                            setMessage(button, msg);
                            host.reloadCurrent();
                        } catch (Throwable t) {
                            SilentWatch.note("SpawnFieldPage.refresh", t);
                            setMessage(button, "§c刷新失败");
                        }
                    });
                } catch (Throwable t) {
                    SilentWatch.note("SpawnFieldPage.serverAction", t);
                    try {
                        mc.execute(() -> setMessage(button, "§c服务端执行异常"));
                    } catch (Throwable notify) {
                        SilentWatch.note("SpawnFieldPage.serverAction.notify", notify);
                    }
                }
            });
        } catch (Throwable t) {
            SilentWatch.note("SpawnFieldPage.withServer", t);
            setMessage(button, "§c操作异常");
        }
    }

    private static void setMessage(Button button, String text) {
        try {
            if (button != null) {
                button.setMessage(Component.literal(text == null ? "" : text));
            }
        } catch (Throwable t) {
            SilentWatch.note("SpawnFieldPage.setMessage", t);
        }
    }
}
