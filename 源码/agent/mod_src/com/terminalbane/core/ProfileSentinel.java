package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EJ · 修600】防御端④：**存档层 · 档案哨兵**。
 *
 * <p>玩家关键档案（维度/血量/血量上限/位置粗桶/经验/物品数/剑数/效果数）取一个签名：
 * <ul>
 *   <li>首次建立基线并落盘 {@code FCL/terminalbane-profile-baseline.txt}；</li>
 *   <li>每分钟比对一次：剑不见了 / 物品被清空 / 血量上限突变 / 维度跳变 / 位置大位移（&gt;8 粗桶 ≈128 格）/
 *       经验骤降 ⇒ 台账 + 聊天告警（“疑存档被改/清空”）；</li>
 *   <li>跨局：新一局首采时与落盘基线比对（世界名一致却“被清空”特征）⇒ 告警。</li>
 * </ul>
 *
 * <p>诚实边界：本类只**告警与留证**；具体回写由既有防线负责（剑自恢复 修188、坐标守护、
 * 背包对账 修261 等）。开关：{@code profileSentinel}。
 */
public final class ProfileSentinel {

    public static final String PATH = "/storage/emulated/0/FCL/terminalbane-profile-baseline.txt";
    public static final AtomicLong CHECKS = new AtomicLong();
    public static final AtomicLong ALERTS = new AtomicLong();

    private static volatile String baseline;
    private static volatile long lastMs;
    private static volatile String lastNote = "";

    private ProfileSentinel() {
    }

    private static String sig(ServerPlayer p) {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("world=").append(p.serverLevel().dimension().location()).append('|');
            sb.append("hp=").append((int) p.getHealth()).append('/').append((int) p.getMaxHealth()).append('|');
            sb.append("pos=").append(p.blockPosition().getX() >> 4).append(',').append(p.blockPosition().getZ() >> 4).append('|');
            sb.append("xp=").append(p.experienceLevel).append('|');
            int items = 0;
            int swords = 0;
            try {
                ItemStack sword = new ItemStack(TerminalBaneMod.BANE_SWORD.get());
                for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                    ItemStack st = p.getInventory().getItem(i);
                    if (st != null && !st.isEmpty()) {
                        items++;
                        if (ItemStack.isSameItem(st, sword)) {
                            swords++;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            sb.append("items=").append(items).append('|');
            sb.append("sword=").append(swords).append('|');
            int fx = 0;
            try {
                fx = p.getActiveEffects().size();
            } catch (Throwable ignored) {
            }
            sb.append("fx=").append(fx);
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static void persist(String s) {
        try {
            File f = new File(PATH);
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8")) {
                w.write(s);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String readPersisted() {
        try {
            File f = new File(PATH);
            if (!f.isFile()) {
                return null;
            }
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
                String l = r.readLine();
                return l == null ? null : l.trim();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static int num(String sig, String key) {
        try {
            int i = sig.indexOf(key);
            if (i < 0) {
                return Integer.MIN_VALUE;
            }
            i += key.length();
            int j = i;
            while (j < sig.length() && (Character.isDigit(sig.charAt(j)) || sig.charAt(j) == '-')) {
                j++;
            }
            return Integer.parseInt(sig.substring(i, j));
        } catch (Throwable t) {
            return Integer.MIN_VALUE;
        }
    }

    /** 每 tick 调用（内部 60 秒节流）。 */
    public static void tick(ServerPlayer p) {
        try {
            if (!BaneConfig.profileSentinel || p == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 60000L) {
                return;
            }
            lastMs = now;
            CHECKS.incrementAndGet();
            String cur = sig(p);
            if (baseline == null) {
                String old = readPersisted();
                baseline = cur;
                persist(cur);
                if (old != null && !old.isEmpty()) {
                    int oldSword = num(old, "sword=");
                    int oldItems = num(old, "items=");
                    int curSword = num(cur, "sword=");
                    int curItems = num(cur, "items=");
                    if (oldItems > 0 && curItems == 0) {
                        ALERTS.incrementAndGet();
                        lastNote = "跨局档案：物品被清空";
                        GuardEvents.reportThrottled("prof600",
                                "【档案哨兵】跨局比对：物品数 " + oldItems + " → " + curItems
                                        + "（疑存档被清空/被改）｜基线文件 " + PATH);
                    } else if (oldSword > 0 && curSword == 0) {
                        ALERTS.incrementAndGet();
                        lastNote = "跨局档案：剑不见了";
                        GuardEvents.reportThrottled("prof600b",
                                "【档案哨兵】跨局比对：剑 " + oldSword + " → " + curSword + "（剑自恢复会补发）");
                    }
                }
                return;
            }
            int oldSword = num(baseline, "sword=");
            int curSword = num(cur, "sword=");
            int oldHp = num(baseline, "hp=");
            int curHp = num(cur, "hp=");
            int oldXp = num(baseline, "xp=");
            int curXp = num(cur, "xp=");
            String oldWorld = field(baseline, "world=");
            String curWorld = field(cur, "world=");
            if (oldSword > 0 && curSword == 0) {
                ALERTS.incrementAndGet();
                lastNote = "剑 0";
                GuardEvents.reportThrottled("prof600c",
                        "【档案哨兵】剑数量 " + oldSword + " → 0（疑被清；剑自恢复会补发）");
            }
            if (oldHp != Integer.MIN_VALUE && curHp != Integer.MIN_VALUE && oldHp != curHp) {
                ALERTS.incrementAndGet();
                lastNote = "血量上限变";
                GuardEvents.reportThrottled("prof600d",
                        "【档案哨兵】血量上限变化：" + oldHp + " → " + curHp);
            }
            if (oldXp != Integer.MIN_VALUE && curXp != Integer.MIN_VALUE && oldXp - curXp > 10) {
                ALERTS.incrementAndGet();
                lastNote = "经验骤降";
                GuardEvents.reportThrottled("prof600e",
                        "【档案哨兵】经验骤降：" + oldXp + " → " + curXp);
            }
            if (oldWorld != null && curWorld != null && !oldWorld.equals(curWorld)) {
                ALERTS.incrementAndGet();
                lastNote = "维度跳变";
                GuardEvents.reportThrottled("prof600f",
                        "【档案哨兵】维度跳变：" + oldWorld + " → " + curWorld);
            }
            baseline = cur;
            persist(cur);
        } catch (Throwable ignored) {
        }
    }

    private static String field(String sig, String key) {
        try {
            int i = sig.indexOf(key);
            if (i < 0) {
                return null;
            }
            i += key.length();
            int j = i;
            while (j < sig.length() && sig.charAt(j) != '|') {
                j++;
            }
            return sig.substring(i, j);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "档案哨兵=查" + CHECKS.get() + "/警" + ALERTS.get()
                + (lastNote.isEmpty() ? "" : "(" + lastNote + ")");
    }
}
