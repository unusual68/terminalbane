package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.MixinGate;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 【20261224 渲染类型闸】EntityRenderDispatcher.shouldRender(m_114397_) 的实体/渲染器匹配保护。
 *
 * <p>实机事故（12-24 22:42）：某实体模组 的渲染器槽位被第三方 Unsafe 改成 某渲染实体Renderer，
 * 渲染 某实体模组实体 时 {@code 某渲染实体Renderer.m_5523_} 直接 {@code (某渲染实体) mob} 强转 ⇒
 * Render thread 抛 ClassCastException（Unreported exception thrown!）⇒ 客户端退出。
 *
 * <p>本闸不改注册表、不认 mod 名字，只做两件事：
 * <ol>
 *   <li>从渲染器泛型父类解析它期望的实体基类（如 某渲染实体Renderer → 某渲染实体）；当前实体不是该类型
 *       ⇒ 跳过本次渲染并留证，而不是让 {@code shouldRender} 里的强转炸掉 Render thread；</li>
 *   <li>即使泛型解析不出来（泛型父类/TypeVariable），仍用 try/catch 兜住 shouldRender 抛出的任何
 *       Throwable，返回 false。</li>
 * </ol>
 * 这是安全网；根因（第三方对象头 klass 指针改写）由 agent 的 Unsafe 头写闸处理。
 */
@Mixin(value = EntityRenderDispatcher.class, remap = false)
public class SafeRendererDispatchMixin {

    private static final ClassValue<Class<?>> EXPECTED = new ClassValue<Class<?>>() {
        @Override
        protected Class<?> computeValue(Class<?> type) {
            return findExpected(type);
        }
    };

    @Redirect(
            method = "m_114397_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;m_5523_(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z"
            ),
            remap = false, require = 0)
    private boolean terminalbane$safeShouldRender(EntityRenderer<?> renderer, Entity entity, Frustum frustum,
                                                  double camX, double camY, double camZ) {
        AppliedMark.hit("SafeRendererDispatchMixin#terminalbane$safeShouldRender");
        @SuppressWarnings("unchecked")
        EntityRenderer<Entity> r = (EntityRenderer<Entity>) renderer;
        if (!MixinGate.allow("SafeRendererDispatchMixin#terminalbane$safeShouldRender")) {
            return r.shouldRender(entity, frustum, camX, camY, camZ);
        }
        try {
            if (r == null || entity == null || frustum == null) {
                return false;
            }
            Class<?> expected = EXPECTED.get(r.getClass());
            if (expected != null && !expected.isInstance(entity)) {
                GuardEvents.reportThrottled("safeRendererMismatch",
                        "【修1245 渲染类型闸】渲染器不接受当前实体 ⇒ 跳过本次 shouldRender（不崩客户端）｜实体="
                                + entity.getClass().getName() + "｜渲染器=" + r.getClass().getName()
                                + "｜期望=" + expected.getName());
                return false;
            }
            boolean show = r.shouldRender(entity, frustum, camX, camY, camZ);
            // 【20261225】可见性白名单：在视野内、持剑、64 格内的第三方生物，若被渲染器 shouldRender 隐藏则强制放行。
            if (!show) {
                try {
                    if (com.terminalbane.client.ClientVisibilityGuard.forceVisible(entity, frustum)) {
                        show = true;
                    }
                } catch (Throwable ignored) {
                    /* 允许：白名单异常不影响原渲染判定 */
                }
            }
            return show;
        } catch (Throwable t) {
            GuardEvents.reportThrottled("safeRendererThrow",
                    "【修1245 渲染类型闸】shouldRender 抛出异常 ⇒ 跳过本次渲染（不崩客户端）｜实体="
                            + (entity == null ? "null" : entity.getClass().getName())
                            + "｜渲染器=" + (r == null ? "null" : r.getClass().getName())
                            + "｜异常=" + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 取渲染器声明的实体泛型（EntityRenderer&lt;T&gt; 子类的 T）；解析不出返回 null（走 try/catch 兜底）。 */
    private static Class<?> findExpected(Class<?> rendererClass) {
        try {
            Class<?> c = rendererClass;
            for (int depth = 0; c != null && c != Object.class && depth < 12; depth++) {
                Type g = c.getGenericSuperclass();
                if (g instanceof ParameterizedType pt) {
                    Type[] args = pt.getActualTypeArguments();
                    if (args.length > 0) {
                        Type a = args[0];
                        if (a instanceof Class<?> k && Entity.class.isAssignableFrom(k)) {
                            return k;
                        }
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {
            /* 允许：解析不出 ⇒ 返回 null，由 try/catch 兜底 */
        }
        return null;
    }
}
