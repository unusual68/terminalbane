package net.minecraft.world.entity;

/** 去重不能依赖 UUID、equals 或实体自己的 hashCode。 */
public class Entity {
    @Override public boolean equals(Object other) { throw new AssertionError("entity.equals"); }
    @Override public int hashCode() { throw new AssertionError("entity.hashCode"); }
}
