package com.terminalbane.item;

import com.terminalbane.core.AllReturn;
import com.terminalbane.core.KillContext; // 【修1131】出手来源标注
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneCore;
import com.terminalbane.core.SilentWatch;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.List;

/**
 * 【修710】**全返回控制器**（{@code terminalbane:allreturn_controller}）。
 *
 * <h3>它解决什么</h3>
 * 全返回（{@link AllReturn}）原来只有两个键盘入口：G 切开关、H 循环档位（见
 * {@link BaneSwordItem#toggleAllReturn} / {@link BaneSwordItem#cycleAllReturnLevel}）。
 * 手机上键盘入口要么被对手的输入层吞掉、要么在切换背包/忍术/视角时误触；而且“对某个目标施放”
 * 只能靠拿剑左键（附带处决链，不能只做全返回）。
 *
 * <p>本物品把三件事收进一件可放快捷栏的道具：
 * <ol>
 *   <li><b>右键</b> ⇒ <b>一键全局全返回开/关</b>（与 G 键同语义）：开＝对所有已加载外部模组类（含隐藏类）
 *       自动结构全返回立即生效；再按一次关闭并恢复（清空显式结构目标）。<b>不再只对单个目标生效</b>；</li>
 *   <li><b>潜行 + 右键</b> ⇒ 循环档位（与 H 同语义）；</li>
 *   <li><b>左键实体</b> ⇒ 只对目标施放/登记全返回（全局开关开时），**不**走处决链、不写血、不除名；
 *       潜行+左键＝撤销该类的显式结构登记（隐藏类按归一化基类名）。</li>
 * </ol>
 *
 * <p><b>【20261225 · 护栏】</b>全局开关只推送 {@code allReturnAuto/allReturnStructural}，<b>不会</b>把全部第三方类写进
 * agent 的 {@code structuralTargets}（该名单只放用户显式点名的目标）；agent 对“纯自动目标”不剥
 * getHealth/setHealth/isDeadOrDying/isAlive 读血/判死覆写。若发现某模组异常（如生物 0 血），再按一次右键
 * 关闭即恢复（无需重启）。本开关也不通过 {@code echoSoftShell} 做全局：软空壳只能在 K 界面【高级→回响】
 * 单独开，关闭控制器会无条件把它清掉。
 *
 * <h3>为什么 {@code use()} 只在服务端动手</h3>
 * 单人内置服务端与客户端同 JVM，若两端都改 {@link BaneConfig#allReturnEnabled} 会切两次（等于没切）；
 * 专用服只有服务端的状态才会被左键施放读到。所以状态切换统一在服务端执行，客户端 {@code use()} 直接 pass，
 * 反馈通过 {@code ServerPlayer.displayClientMessage} 回到聊天栏。
 *
 * <h3>边界</h3>
 * <ul>
 *   <li>真玩家（{@link BaneCore#isRealPlayer}）拒绝施放——与全返回的既有保护一致；</li>
 *   <li>开关由 {@link BaneConfig#allReturnControllerEnabled} 控制（默认开）；关掉后物品只剩提示；</li>
 *   <li>左键施放成功才消费这次攻击；失败（目标不适用/被拒）返回 false，让原版攻击继续。</li>
 * </ul>
 */
public class AllReturnControllerItem extends Item {

    public AllReturnControllerItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        // 客户端只做预测：不在客户端改状态（否则单人同 JVM 会切两次）。
        if (level.isClientSide()) {
            return InteractionResultHolder.pass(stack);
        }
        try {
            if (!BaneConfig.allReturnControllerEnabled) {
                player.displayClientMessage(Component.literal(
                        "§5[元设定权柄] §c全返回控制器已被配置关闭（allReturnControllerEnabled=false）"), false);
                return InteractionResultHolder.pass(stack);
            }
            if (player.isShiftKeyDown()) {
                int lv = AllReturn.cycleLevel();
                BaneConfig.save();
                player.displayClientMessage(Component.literal(
                        "§b[终端禁令]§r 全返回档位 → §e" + AllReturn.levelLabel()
                                + "§r（全局开关：§" + (BaneConfig.allReturnEnabled ? "a开" : "c关")
                                + "§r；右键控制器一键开/关）"), false);
                com.terminalbane.core.GuardEvents.reportThrottled("allreturn710lv",
                        "[修710 全返回控制器] 右键（潜行）循环档位 ⇒ " + lv
                                + "（" + AllReturn.levelLabel() + "）");
            } else {
                boolean want = !BaneConfig.allReturnEnabled;
                boolean synced = com.terminalbane.core.AllReturnActions.setEnabled(want, "控制器右键");
                boolean on = BaneConfig.allReturnEnabled;
                String tail;
                if (on) {
                    tail = "｜" + (synced
                            ? "§a一键对所有外部模组类（含隐藏类）生效；再按一次关闭并恢复"
                            : "§e已请求开启，但 agent 未连接/未就绪，暂未生效（稍后自动重试；仍无效请重启）");
                } else {
                    tail = "｜" + (synced
                            ? "已关闭并恢复被改写的类（清空显式结构目标）；再按一次开启"
                            : "§e本地已关闭；agent 未连接/未就绪，恢复尚未确认（稍后自动重试；仍无效请重启）");
                }
                player.displayClientMessage(Component.literal(
                        "§b[终端禁令]§r 全局全返回：" + com.terminalbane.core.AllReturnActions.stateLabel()
                                + "§r（档=" + BaneConfig.allReturnLevel + "）" + tail), false);
                if (on) {
                    player.displayClientMessage(Component.literal(
                            "§7全返回会压制第三方模组（含隐藏类）的非关键逻辑；若发现某模组异常（如生物 0 血），按同一键关闭即恢复（无需重启）"), false);
                }
                com.terminalbane.core.GuardEvents.reportThrottled("allreturn710",
                        "[修710 全返回控制器] 右键全局开关 ⇒ "
                                + (on ? "开（全局自动，含隐藏类）" : "关（恢复）")
                                + "（档=" + BaneConfig.allReturnLevel + "，agent同步=" + synced + "）");
            }
            return InteractionResultHolder.success(stack);
        } catch (Throwable t) {
            SilentWatch.note("AllReturnControllerItem.use", t);
            return InteractionResultHolder.pass(stack);
        }
    }

    @Override
    public boolean onLeftClickEntity(ItemStack stack, Player player, Entity entity) {
        try {
            if (player == null || entity == null || entity == player) {
                return false;
            }
            if (player.level().isClientSide()) {
                return false; // 施放只在服务端；客户端不消费攻击，保留原版反馈
            }
            if (!BaneConfig.allReturnControllerEnabled) {
                return false;
            }
            if (!BaneConfig.allReturnEnabled) {
                player.displayClientMessage(Component.literal(
                        "§5[元设定权柄] §7全局全返回未开启（右键控制器或按 G 开启）"), true);
                return false;
            }
            if (BaneCore.isRealPlayer(entity)) {
                player.displayClientMessage(Component.literal(
                        "§c[终端禁令] 目标是真玩家，拒绝施放全返回"), true);
                return false;
            }
            // 【本局修复】统一委托 AllReturnActions：结构全返回（潜行左键=撤销登记）、
            //   实体实验放行、实例 Twin、修426 回落处决，与剑左键/右键全维度清除共用同一套。
            return com.terminalbane.core.AllReturnActions.apply(
                    player, entity, com.terminalbane.core.AllReturnActions.SOURCE_CONTROLLER);
        } catch (Throwable t) {
            SilentWatch.note("AllReturnControllerItem.onLeftClickEntity", t);
            return false;
        }
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        try {
            tooltip.add(Component.literal("§7全局全返回：把外部模组类（含隐藏类）的非关键方法体压成默认返回（结构改写，不换类）"));
            tooltip.add(Component.literal("§7右键：§a一键全局开/关§7（对所有已加载外部模组类含隐藏类立即生效；再按一次关闭并恢复）"));
            tooltip.add(Component.literal("§7潜行右键：循环档位｜左键实体：只对目标施放/登记（全局开启时可用；不处决、不写血、不除名）"));
            tooltip.add(Component.literal("§7关闭会恢复所有被自动改写的类；若发现某模组异常（如生物 0 血），按同一键关闭即恢复（无需重启）"));
            tooltip.add(Component.literal("§8全局开关不经过软空壳（echoSoftShell 在回响页单独开）；关闭控制器会同时清掉软空壳"));
            if (BaneConfig.allReturnStructuralTargeting) {
                tooltip.add(Component.literal("§7实体目标：左键＝登记 agent「结构全返回」§8（类级：同类一起哑火，不改类、不崩；隐藏类按基类名登记）"));
                tooltip.add(Component.literal("§7潜行左键＝撤销该类登记§8（剑左键始终登记，不撤销；全局自动目标不写此名单）"));
            }
            if (BaneConfig.allReturnEntityExperiment) {
                tooltip.add(Component.literal("§c⚠ 实体全返回实验已开：左键实体（结构路线关闭时）会真换类（会崩客户端）"));
            } else {
                tooltip.add(Component.literal("§7实体目标：修426 禁换类 ⇒ "
                        + (BaneConfig.allReturnControllerEntityFallback
                        ? "§e回落常规处决链" : "§c只提示（回落已关）")));
            }
            tooltip.add(Component.literal("§7当前：" + com.terminalbane.core.AllReturnActions.stateLabel()
                    + "§7 / " + AllReturn.levelLabel()));
            if (!BaneConfig.allReturnControllerEnabled) {
                tooltip.add(Component.literal("§c已被配置关闭（allReturnControllerEnabled=false）"));
            }
        } catch (Throwable t) {
            SilentWatch.note("AllReturnControllerItem.tooltip", t);
        }
    }
}
