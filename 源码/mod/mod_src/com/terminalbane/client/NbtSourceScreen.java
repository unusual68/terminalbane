package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 【修662 · 2026-11-04】**无限 NBT 获取器**的输入界面。
 *
 * <h3>为什么是一个独立小界面，而不是塞进 K 菜单</h3>
 * K 菜单是"开关表"（一行一个布尔/数值），而这里要的是**两行自由文本 + 一个按钮**。
 * 硬塞进页表会让 {@code audit-pages} 的"选项行"语义变形（它统计的是配置项），
 * 而且手机键盘弹起时整页重排很别扭。独立界面只有三个控件，键盘弹起也不会挤坏布局。
 *
 * <h3>线程纪律</h3>
 * 客户端线程只做"取文本 + 切线程"；真正的发放在**服务端线程**（{@code server.execute}），
 * 并在完成后把回执投回客户端线程显示 —— 与服务端世界表并发写是这类功能最常见的崩点。
 *
 * <h3>失败必须说出来</h3>
 * 解析失败（找不到物品 / SNBT 语法错 / 背包满）都会显示**具体原因**，不静默。
 * 静默失败是本工程最贵的故障模式（见 经验与教训 L-1 系列）。
 */
public final class NbtSourceScreen extends Screen {

    /** 上次用过的注册名（会话内记忆：连续试同一个物品的 NBT 时不用重打）。 */
    private static String lastId = "";
    /** 上次用过的 SNBT。 */
    private static String lastSnbt = "";

    private final Screen parent;
    private EditBox idBox;
    private EditBox snbtBox;
    private EditBox countBox;
    private final List<ResourceLocation> filteredIds = new ArrayList<ResourceLocation>();
    private final List<Button> suggestionButtons = new ArrayList<Button>();
    private Button previousPage;
    private Button nextPage;
    private int suggestionPage;
    private int maxSuggestionPage;
    private int suggestionRows = 4;
    private int pagerY;
    private int statusColor = 0xFFE0E6F0;
    private String status = "搜索注册名或物品 ID；点候选项后可附加 SNBT 再获取。";

    private NbtSourceScreen(Screen parent) {
        super(Component.literal("§b§l元设定权柄 · NBT 获取器"));
        this.parent = parent;
    }

    /** 打开界面（parent 可为 null ⇒ 关闭时回到游戏）。 */
    public static void open() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            mc.setScreen(new NbtSourceScreen(mc.screen));
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("NbtSourceScreen.open", t);
        }
    }

    @Override
    protected void init() {
        clearWidgets();
        this.suggestionButtons.clear();
        this.filteredIds.clear();
        int cx = this.width / 2;
        int w = Math.max(160, Math.min(360, this.width - 24));
        // 小屏（手机横屏常见 240 高）只能放 3 行候选；否则状态行与翻页按钮会压在一起。
        this.suggestionRows = this.height >= 280 ? 4 : 3;
        int contentHeight = 96 + this.suggestionRows * 21 + 44;
        int top = Math.max(30, (this.height - contentHeight) / 2);
        int left = cx - w / 2;

        this.idBox = new EditBox(this.font, left, top, w, 20, Component.literal("注册名 / 搜索"));
        this.idBox.setMaxLength(256);
        this.idBox.setValue(lastId);
        this.idBox.setHint(Component.literal("搜索注册名，例如 examplemod:"));
        this.idBox.setResponder(value -> refreshSuggestions());
        addRenderableWidget(this.idBox);

        this.snbtBox = new EditBox(this.font, left, top + 26, w, 20, Component.literal("SNBT"));
        this.snbtBox.setMaxLength(32767);   // NBT 可能很长；EditBox 默认 32 会把内容静默截断
        this.snbtBox.setValue(lastSnbt);
        this.snbtBox.setHint(Component.literal("可选；例：{Damage:0,Unbreakable:1b}"));
        this.snbtBox.setResponder(value -> lastSnbt = value);
        addRenderableWidget(this.snbtBox);

        this.countBox = new EditBox(this.font, left, top + 52, 48, 20, Component.literal("数量"));
        this.countBox.setMaxLength(3);
        this.countBox.setValue("1");
        addRenderableWidget(this.countBox);

        int buttonW = Math.max(48, (w - 56) / 2);
        addRenderableWidget(new Button.Builder(Component.literal("§a获取"), b -> submit())
                .bounds(left + 52, top + 52, buttonW, 20).build());
        addRenderableWidget(new Button.Builder(Component.literal("§b复制"), b -> duplicateHeld())
                .bounds(left + 56 + buttonW, top + 52, buttonW, 20).build());
        addRenderableWidget(new Button.Builder(Component.literal("§7关闭"), b -> close())
                .bounds(left, top + 78, w, 20).build());

        int cellW = (w - 4) / 2;
        int rowsTop = top + 106;
        int pagerTop = rowsTop + (this.suggestionRows - 1) * 21 + 23;
        this.pagerY = pagerTop;
        int perPage = this.suggestionRows * 2;
        for (int i = 0; i < perPage; i++) {
            final int slot = i;
            int x = left + (i % 2) * (cellW + 4);
            int y = rowsTop + (i / 2) * 21;
            Button button = new Button.Builder(Component.empty(), b -> takeSuggestion(slot))
                    .bounds(x, y, cellW, 19).build();
            button.visible = false;
            button.active = false;
            this.suggestionButtons.add(button);
            addRenderableWidget(button);
        }
        this.previousPage = new Button.Builder(Component.literal("‹"), b -> {
            if (suggestionPage > 0) { suggestionPage--; refreshSuggestions(); }
        }).bounds(left, pagerTop, 32, 18).build();
        this.nextPage = new Button.Builder(Component.literal("›"), b -> {
            if (suggestionPage < maxSuggestionPage) { suggestionPage++; refreshSuggestions(); }
        }).bounds(left + w - 32, pagerTop, 32, 18).build();
        addRenderableWidget(this.previousPage);
        addRenderableWidget(this.nextPage);
        refreshSuggestions();
    }

    private static volatile List<ResourceLocation> allItemIds;
    private static List<ResourceLocation> registryIds() {
        List<ResourceLocation> hit = allItemIds;
        if (hit != null) return hit;
        List<ResourceLocation> ids = new ArrayList<ResourceLocation>(BuiltInRegistries.ITEM.keySet());
        ids.sort(Comparator.comparing(ResourceLocation::toString));
        allItemIds = ids;
        return ids;
    }

    private void refreshSuggestions() {
        try {
            if (this.idBox == null || this.suggestionButtons.isEmpty()) return;
            String query = this.idBox.getValue() == null ? "" : this.idBox.getValue().trim().toLowerCase(java.util.Locale.ROOT);
            List<ResourceLocation> matches = new ArrayList<ResourceLocation>();
            for (ResourceLocation id : registryIds()) {
                if ("minecraft:air".equals(id.toString())) {
                    continue;
                }
                if (query.isEmpty() || id.toString().toLowerCase(java.util.Locale.ROOT).contains(query)
                        || displayName(id).toLowerCase(java.util.Locale.ROOT).contains(query)) {
                    matches.add(id);
                }
            }
            this.filteredIds.clear();
            this.filteredIds.addAll(matches);
            int perPage = Math.max(1, this.suggestionRows * 2);
            this.maxSuggestionPage = Math.max(0, (matches.size() - 1) / perPage);
            this.suggestionPage = Math.min(this.suggestionPage, this.maxSuggestionPage);
            int start = this.suggestionPage * perPage;
            for (int i = 0; i < this.suggestionButtons.size(); i++) {
                Button button = this.suggestionButtons.get(i);
                int index = start + i;
                boolean visible = index < matches.size();
                button.visible = visible;
                button.active = visible;
                // 【修662 · 2026-11-04】候选行显示**物品显示名**（中文名），注册名进 tooltip。
                //   用户原话：我不知道具体物品的注册名，鼠标停上去时显示物品的名称。
                //   所以：行名 = 显示名（可搜索中文），悬停 = 注册名 + 所属命名空间。
                if (visible) {
                    ResourceLocation id = matches.get(index);
                    String name = displayName(id);
                    String shortName = name.length() > 18 ? name.substring(0, 17) + "…" : name;
                    button.setMessage(Component.literal("§f" + shortName + " §8" + id.getNamespace()));
                    button.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                            Component.literal("§e" + name + "§r\n§7注册名：§f" + id + "\n§8（点一下直接获取）")));
                } else {
                    button.setMessage(Component.empty());
                }
            }
            if (this.previousPage != null) this.previousPage.active = this.suggestionPage > 0;
            if (this.nextPage != null) this.nextPage.active = this.suggestionPage < this.maxSuggestionPage;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("NbtSourceScreen.refreshSuggestions", t);
        }
    }

    /** 【修662】物品的中文显示名（取不到就退回注册名，绝不显示空白）。 */
    private static String displayName(ResourceLocation id) {
        try {
            net.minecraft.world.item.Item item = BuiltInRegistries.ITEM.get(id);
            if (item == null || item == net.minecraft.world.item.Items.AIR) {
                return id.toString();
            }
            String name = new net.minecraft.world.item.ItemStack(item).getHoverName().getString();
            return name == null || name.isEmpty() ? id.toString() : name;
        } catch (Throwable t) {
            return id.toString();
        }
    }

    private void takeSuggestion(int slot) {
        int index = this.suggestionPage * (suggestionRows * 2) + slot;
        if (index < 0 || index >= this.filteredIds.size()) return;
        this.idBox.setValue(this.filteredIds.get(index).toString());
        submit();
    }

    private void close() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.setScreen(parent);
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("NbtSourceScreen.close", t);
        }
    }

    /** 提交：取文本 → 切到服务端线程发放 → 回执投回客户端。 */
    private void submit() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                status = "§c不在游戏里";
                return;
            }
            String id = idBox == null ? "" : idBox.getValue().trim();
            String snbt = snbtBox == null ? "" : snbtBox.getValue().trim();
            int count;
            try {
                count = Integer.parseInt(countBox == null ? "1" : countBox.getValue().trim());
            } catch (Throwable t) {
                count = 1;
            }
            if (id.isEmpty()) {
                status = "注册名不能为空";
                statusColor = 0xFFFF5555;
                return;
            }
            lastId = id;
            lastSnbt = snbt;
            final int n = count;
            net.minecraft.server.MinecraftServer server = mc.getSingleplayerServer();
            if (server == null) {
                // 多人退路：服务端命令要求 OP/允许作弊。SNBT 作为 greedyString 发完整余串。
                String command = "tbk nbt " + id + " " + Math.max(1, Math.min(BaneConfig.nbtSourceMaxCount, n));
                if (!snbt.isEmpty()) command += " " + snbt;
                if (command.length() > 240) {
                    status = "§c多人命令长度超限；请在单人存档使用或缩短 SNBT";
                    return;
                }
                mc.player.connection.sendCommand(command);
                status = "§e已发送 /" + command + "（多人需要 OP/允许作弊）";
                return;
            }
            final java.util.UUID who = mc.player.getUUID();
            status = "§7发放中…";
            server.execute(() -> {
                String msg;
                try {
                    net.minecraft.server.level.ServerPlayer sp = server.getPlayerList().getPlayer(who);
                    if (sp == null) {
                        msg = "§c拿不到服务端玩家对象（请重进世界）";
                    } else {
                        com.terminalbane.core.NbtSource.Result result =
                                com.terminalbane.core.NbtSource.grant(sp, id, snbt, n);
                        msg = (result.ok ? "§a" : "§c") + result.message;
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("NbtSourceScreen.submit", t);
                    msg = "§c发放异常：" + t;
                }
                final String m = msg;
                mc.execute(() -> {
                    status = (m != null && m.startsWith("§")) ? strip(m) : ("已完成：" + strip(m));
                    statusColor = (m != null && m.startsWith("§c")) ? 0xFFFF5555 : 0xFF55FF55;
                    if (mc.player != null) {
                        mc.player.displayClientMessage(Component.literal("§5[元设定权柄] §f" + strip(m)), true);
                    }
                });
            });
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("NbtSourceScreen.submit.outer", t);
            status = "§c异常：" + t;
        }
    }

    /** 潜行右键入口：复制主手那件（含全部 NBT）。 */
    public static void duplicateHeld() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            net.minecraft.world.item.ItemStack clientSource =
                    mc.player.getMainHandItem().getItem() instanceof com.terminalbane.item.NbtSourceItem
                            ? mc.player.getOffhandItem() : mc.player.getMainHandItem();
            if (clientSource.isEmpty() || clientSource.getItem() instanceof com.terminalbane.item.NbtSourceItem) {
                mc.player.displayClientMessage(Component.literal("§5[元设定权柄] §c另一只手没有可复制的物品"), true);
                return;
            }
            net.minecraft.server.MinecraftServer server = mc.getSingleplayerServer();
            if (server == null) {
                net.minecraft.world.item.ItemStack held = clientSource;
                if (held.isEmpty()) {
                    mc.player.displayClientMessage(Component.literal("§5[元设定权柄] §c主手没有物品"), true);
                    return;
                }
                net.minecraft.resources.ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(held.getItem());
                String tag = held.getTag() == null ? "" : held.getTag().toString();
                String command = "tbk nbt " + itemId + " " + Math.min(held.getCount(), BaneConfig.nbtSourceMaxCount)
                        + (tag.isEmpty() ? "" : " " + tag);
                if (command.length() > 240) {
                    mc.player.displayClientMessage(Component.literal("§5[元设定权柄] §c主手 NBT 超过多人命令长度限制；请在单人存档使用"), true);
                } else {
                    mc.player.connection.sendCommand(command);
                    mc.player.displayClientMessage(Component.literal("§5[元设定权柄] §e已发送复制命令（多人需要 OP/允许作弊）"), true);
                }
                return;
            }
            final java.util.UUID who = mc.player.getUUID();
            server.execute(() -> {
                String msg;
                try {
                    net.minecraft.server.level.ServerPlayer sp = server.getPlayerList().getPlayer(who);
                    if (sp == null) {
                        msg = "拿不到服务端玩家对象（请重进世界）";
                    } else {
                        net.minecraft.world.item.ItemStack source =
                                sp.getMainHandItem().getItem() instanceof com.terminalbane.item.NbtSourceItem
                                        ? sp.getOffhandItem() : sp.getMainHandItem();
                        msg = com.terminalbane.core.NbtSource.duplicate(sp, source).message;
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("NbtSourceScreen.duplicate", t);
                    msg = "复制异常：" + t;
                }
                final String m = msg;
                mc.execute(() -> {
                    if (mc.player != null) {
                        mc.player.displayClientMessage(Component.literal("§5[元设定权柄] §f" + strip(m)), true);
                    }
                });
            });
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("NbtSourceScreen.duplicateHeld", t);
        }
    }

    /** 去掉 § 颜色标记（聊天栏那行用 §f 统一色，避免半截颜色串进正文）。 */
    private static String strip(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' && i + 1 < s.length()) {
                i++;
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        int cx = this.width / 2;
        int contentHeight = 96 + this.suggestionRows * 21 + 44;
        int top = Math.max(30, (this.height - contentHeight) / 2);
        int headerY = Math.max(2, top - 30);
        graphics.drawCenteredString(this.font, this.title, cx, headerY, 0xFFFFFF);
        graphics.drawCenteredString(this.font,
                Component.literal("§7任意注册名 + 任意 SNBT ⇒ 直接进背包（研究用）"),
                cx, headerY + 12, 0xAAAAAA);
        graphics.drawCenteredString(this.font, Component.literal(this.status),
                cx, this.height - 14, statusColor);
        graphics.drawCenteredString(this.font,
                Component.literal("第 " + (suggestionPage + 1) + " / " + (maxSuggestionPage + 1)
                        + " 页 · 共 " + filteredIds.size() + " 个物品 · 点候选直接获取"),
                cx, pagerY + 4, 0xFFAAAAAA);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
