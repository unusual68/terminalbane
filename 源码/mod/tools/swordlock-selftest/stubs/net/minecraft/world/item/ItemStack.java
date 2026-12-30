package net.minecraft.world.item;

/** 自测桩：只保留判空与身份比较；支持注入比较异常。 */
public class ItemStack {

    public static final ItemStack EMPTY = new ItemStack(null, 0);
    public static boolean throwOnIs = false;

    private final Object item;
    private final int count;

    public ItemStack(Object item, int count) {
        this.item = item;
        this.count = count;
    }

    public boolean isEmpty() {
        return item == null || count <= 0;
    }

    public boolean is(Object other) {
        if (throwOnIs) {
            throw new IllegalStateException("stub-is-boom");
        }
        return item == other;
    }

    public Object getItem() {
        return item;
    }

    public int getCount() {
        return count;
    }

    public static void reset() {
        throwOnIs = false;
    }
}
