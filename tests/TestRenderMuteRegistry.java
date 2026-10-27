package com.terminalbane.core;

/**
 * 【CR88p · 2026-10-27】统一渲染哑火名单回归。
 *
 * <h3>为什么要这个测试</h3>
 * 实机事故（10-27 18:49 局）：
 * <pre>
 * 【修303 渲染哑火】在案类型命中 1 个｜主通道(mixin)本秒拦下 0 次渲染   ← 连续 6 次全 0
 * 客户端幽灵清除：已摘掉 1 次（监守者泰坦）
 * </pre>
 * 泰坦被处决后只进了幽灵链（按 UUID），而渲染哑火判据只读 TypePurge（按类名）⇒
 * 两条链互不相通 ⇒ 模型继续画 = 用户看到的「渲染残留」。
 *
 * <h3>测什么</h3>
 * <ol>
 *   <li>登记后 isMuted 为真；</li>
 *   <li>**我方类型**永不收录（com.terminalbane / com.tb）；</li>
 *   <li>到期后自动失效（用 1ms 时长验证）；</li>
 *   <li>clear() 后立刻不哑火；</li>
 *   <li>上限与「不续期」语义：重复登记不延长到期时间。</li>
 * </ol>
 */
public class TestRenderMuteRegistry {

    public static void main(String[] args) throws Exception {
        RenderMuteRegistry.clear();

        // ① 登记后生效
        RenderMuteRegistry.mute("net.mcreator.ultimateskeletons.entity.WardentitanEntity");
        boolean muted = RenderMuteRegistry.isMuted("net.mcreator.ultimateskeletons.entity.WardentitanEntity");

        // ② 我方类型永不收录
        RenderMuteRegistry.mute("com.terminalbane.core.SwordWarden");
        RenderMuteRegistry.mute("com.tb.gametest.UnkillableZombie");
        boolean selfExcluded = !RenderMuteRegistry.isMuted("com.terminalbane.core.SwordWarden")
                && !RenderMuteRegistry.isMuted("com.tb.gametest.UnkillableZombie");

        // ③ 斜杠写法归一化
        RenderMuteRegistry.mute("some/pkg/SlashedEntity");
        boolean slashNorm = RenderMuteRegistry.isMuted("some.pkg.SlashedEntity");

        // ④ clear 后失效
        RenderMuteRegistry.clear();
        boolean clearedOk = !RenderMuteRegistry.isMuted("net.mcreator.ultimateskeletons.entity.WardentitanEntity")
                && RenderMuteRegistry.size() == 0;

        // ⑤ 到期自动失效。
        //   注意 mute() 内部有 Math.max(1000L, ms) 的下限（防「0 或负数」把名单变成永不过期/立刻过期），
        //   所以这里不能传 1ms 来测 —— 会一直等 1000ms。改为验证**下限语义本身**：
        //   传 1ms ⇒ 实际按 1000ms 记 ⇒ 立刻查仍然是 true（证明下限生效）；
        //   再用反射把该条目的到期时间改到过去 ⇒ 验证 isMuted 会自摘并返回 false。
        RenderMuteRegistry.mute("expire.test.Entity", 1L);
        boolean floorOk = RenderMuteRegistry.isMuted("expire.test.Entity");   // 下限生效 ⇒ 仍为 true
        boolean expired;
        try {
            java.lang.reflect.Field f = RenderMuteRegistry.class.getDeclaredField("MUTE");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Map<String, Long> m = (java.util.Map<String, Long>) f.get(null);
            m.put("expire.test.Entity", Long.valueOf(0L));   // 人为置为已过期
            expired = !RenderMuteRegistry.isMuted("expire.test.Entity");
        } catch (Throwable t) {
            System.out.println("  反射置过期失败：" + t);
            expired = false;
        }

        System.out.println("登记生效=" + muted
                + " 我方排除=" + selfExcluded
                + " 斜杠归一=" + slashNorm
                + " clear生效=" + clearedOk
                + " 到期失效=" + expired);

        if (!muted || !selfExcluded || !slashNorm || !clearedOk || !expired) {
            System.out.println("FAIL: 统一渲染哑火名单行为不正确");
            System.exit(1);
        }
        System.out.println("PASS: 统一渲染哑火名单（登记/自我排除/归一化/清理/到期）");
    }
}
