package com.terminalbane.agent;

import java.lang.reflect.Method;

/**
 * 【修636 · 2026-10-28】渲染回调判据收窄回归 —— 治「命中 237 > 阈值 48 ⇒ 整条防线放弃」。
 *
 * <h3>实机事故</h3>
 * 10-28 11:12 局：`[修302 渲染回调哑火] 命中 237 个 > 阈值 48 ⇒ 判据可能过宽，本轮只记账不改写`。
 * 237 条里：
 * <ul>
 *   <li><b>136 条</b>是 `EntityRendererProvider.create`（SRG `m_174009_`）的注册 lambda
 *       —— 封掉 = 实体渲染器注册不上 = 怪被画成隐形；</li>
 *   <li>约 100 条是正常渲染器（`*Layer#render` / `*armor#render` / `*Model#render`）
 *       —— 封掉 = 画面消失。</li>
 * </ul>
 * 两处根因：
 * <ol>
 *   <li>lambda 合成类名形如 `Host$$Lambda$123/0x00000008011ab050`，`simpleName` 取到的是
 *       **地址哈希** ⇒ `registrationGlue`（init/registry 保护）对所有 lambda 完全失效；</li>
 *   <li>`isRegisteredRendererShape` 只沿父类链看名字，对 lambda / RenderLayer / armor 三类无效。</li>
 * </ol>
 *
 * <h3>测什么</h3>
 * 用**真实形状**的替身类验证判据，不依赖游戏环境：
 * <ol>
 *   <li>`simpleNameForJudgement` 能从 lambda 名还原宿主名；</li>
 *   <li>注册 lambda（宿主在 init/registry）被 glue 护栏挡下；</li>
 *   <li>正常渲染实现（Layer/armor/Model 的 render）被识别为「不是对手回调」；</li>
 *   <li><b>反面对照</b>：真正的事件回调（形参是 *Event）仍必须被判为命中 ——
 *       否则这次"收窄"就是把防线关掉了。</li>
 * </ol>
 */
public final class TestRenderCriteria {

    private static int pass;
    private static int fail;

    private static void check(String what, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("  ✗ " + what);
        }
    }

    // ── 替身类：模拟各类形状（名字/继承/签名，不含游戏依赖）──────────────

    // ⚠️ 替身必须**形状真实**：形参类型名要带 Render 字样。
    //   第一版用的是 Object，结果在"形参含 Render"那道闸就被 return null 了 ——
    //   新判据根本没被执行，变异测试删掉它测试照样全绿（假绿）。
    /** 模拟渲染上下文形参（名字里必须含 Render）。 */
    public static class FakeRenderBufferSource {
    }

    /** 正常 EntityRenderer 形状（render(FakeRenderBufferSource,…) 标准入口）。 */
    public static class MyEntityRenderer {
        public void render(Object poseStack, FakeRenderBufferSource buffer, int light, float partial) {
        }
    }

    /** 正常 RenderLayer 形状。 */
    public static class MyRenderLayer {
        public void render(Object poseStack, FakeRenderBufferSource buffer, int light, Object entity) {
        }
    }

    /** 正常盔甲模型形状（mcreator 生成的那类）。 */
    public static class Titangolemtitanarmor {
        public void render(Object poseStack, FakeRenderBufferSource buffer, int light, Object entity) {
        }
    }

    /** 注册 lambda 的形状：create()，宿主在 init/registry 里。 */
    public static class ModEntities {
        public static Object create(Object ctx) {
            return null;
        }
    }

    /** 真正的事件回调：形参是 *Event。 */
    public static class FakeRenderEvent {
    }

    /** 对手用来画假模型的事件回调（必须仍被判为命中）。 */
    public static class MetaBeamRender {
        public void render(FakeRenderEvent event) {
        }
    }

    public static void main(String[] args) throws Exception {
        // ① lambda 名还原宿主
        String lam = "committee/nova/mods/avaritia/init/registry/ModEntities"
                + "$$Lambda$7488/0x00000008011ab050";
        check("lambda 名还原到宿主 ModEntities",
                "ModEntities".equals(RenderSilence.simpleNameForJudgement(lam)));
        check("普通类名不受影响",
                "MyEntityRenderer".equals(RenderSilence.simpleNameForJudgement("a/b/MyEntityRenderer")));

        // ② 注册 lambda 的宿主在 init/registry ⇒ glue 护栏必须生效
        //   注意：宿主简单名是 ModEntities（不含 init/registry），必须靠**包路径**判出来
        check("宿主简单名本身不含 init/registry（所以光看简单名必漏）",
                !RenderSilence.registrationGlue(
                        RenderSilence.simpleNameForJudgement(lam).toLowerCase(java.util.Locale.ROOT)));
        check("★靠包路径认出这是注册类（committee/nova/mods/avaritia/init/registry/…）",
                RenderSilence.registrationGluePath(lam.toLowerCase(java.util.Locale.ROOT)));
        check("（对照）正常渲染器路径不被误判成注册类",
                !RenderSilence.registrationGluePath(
                        "net/mcreator/ultimateskeletons/entity/layer/titanusgolemtitanlayer"));
        // 回归：旧实现（直接 simpleName）在同一个名字上取到 0x 哈希 ⇒ 护栏失效
        check("（对照）旧 simpleName 取到的是 0x 哈希，护栏会失效",
                RenderSilence.simpleName(lam).startsWith("0x"));

        // ③ 正常渲染实现 ⇒ 不哑火
        Method r1 = MyEntityRenderer.class.getMethod("render",
                Object.class, FakeRenderBufferSource.class, int.class, float.class);
        check("EntityRenderer.render 是正常渲染实现",
                RenderSilence.isNormalRenderImplementation(MyEntityRenderer.class, r1));

        Method r2 = MyRenderLayer.class.getMethod("render",
                Object.class, FakeRenderBufferSource.class, int.class, Object.class);
        check("RenderLayer.render 是正常渲染实现",
                RenderSilence.isNormalRenderImplementation(MyRenderLayer.class, r2));

        Method r3 = Titangolemtitanarmor.class.getMethod("render",
                Object.class, FakeRenderBufferSource.class, int.class, Object.class);
        check("armor#render 是正常渲染实现",
                RenderSilence.isNormalRenderImplementation(Titangolemtitanarmor.class, r3));

        Method c1 = ModEntities.class.getMethod("create", Object.class);
        check("注册 lambda 的 create 是正常渲染实现",
                RenderSilence.isNormalRenderImplementation(ModEntities.class, c1));

        // ④ 反面对照：真正的事件回调不得被放过
        Method ev = MetaBeamRender.class.getMethod("render", FakeRenderEvent.class);
        check("★反面对照：形参含 *Event 的回调**不是**正常渲染实现（仍要处理）",
                !RenderSilence.isNormalRenderImplementation(MetaBeamRender.class, ev));

        // ⑤ ★端到端：判据必须真的接在 renderCallbackReason 主路径上★
        //   教训（本测试第一版就踩了）：只断言辅助方法本身正确，等于没测「它有没有被调用」。
        //   变异测试时把 renderCallbackReason 里的调用点删掉，上面 ①②③ 全绿 —— 假绿。
        //   这里直接走主入口：正常渲染器必须返回 null（不哑火）。
        AgentConfig cfg = new AgentConfig();
        cfg.renderSilenceAll = false;
        check("★端到端：EntityRenderer.render 走主入口不被判为命中",
                RenderSilence.renderCallbackReason(MyEntityRenderer.class, r1, cfg) == null);
        check("★端到端：armor#render 走主入口不被判为命中",
                RenderSilence.renderCallbackReason(Titangolemtitanarmor.class, r3, cfg) == null);
        // 反面对照：真正的事件回调走主入口**必须**仍被判为命中（否则这次收窄就是把防线关了）
        check("★端到端反面对照：带 *Event 形参的渲染回调仍被判为命中",
                RenderSilence.renderCallbackReason(MetaBeamRender.class, ev, cfg) != null);

        System.out.println("== 渲染回调判据：" + (fail == 0 ? "通过" : "失败") + " "
                + pass + " / 失败 " + fail + " ==");
        if (fail != 0) {
            System.exit(1);
        }
    }
}
