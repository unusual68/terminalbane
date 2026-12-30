package net.minecraft.world.entity;

/**
 * 自测用**空壳**（只有类型身份，没有行为）。
 *
 * <p>为什么需要它：{@code Class.getMethod()} 会一次性解析 {@code AllReturn} 全部方法签名，
 * 而 {@code trySilence(Entity, Player)} 引用了 MC 类型。离线自测不装 Forge，用这两个空壳
 * 把"类型解析"这一步糊过去即可 —— 自测**不执行**任何 MC 代码路径。
 */
public class Entity {
}
