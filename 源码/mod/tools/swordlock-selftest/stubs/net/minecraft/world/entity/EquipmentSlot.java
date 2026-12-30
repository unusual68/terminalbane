package net.minecraft.world.entity;

/** 自测桩：装备槽枚举与手部/护甲分类。 */
public enum EquipmentSlot {
    MAINHAND(Type.HAND),
    OFFHAND(Type.HAND),
    FEET(Type.ARMOR),
    LEGS(Type.ARMOR),
    CHEST(Type.ARMOR),
    HEAD(Type.ARMOR);

    public enum Type {
        HAND,
        ARMOR
    }

    private final Type type;

    EquipmentSlot(Type type) {
        this.type = type;
    }

    public Type getType() {
        return type;
    }
}
