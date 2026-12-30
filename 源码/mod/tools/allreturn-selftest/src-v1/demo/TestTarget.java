package demo;

/** 自测夹具 v1（"jar 资源里"的那份）：两个实例字段 + 一个会留下痕迹的静态初始化。 */
public class TestTarget {
    public static int INIT_RAN;

    static {
        INIT_RAN = 42;
        System.out.println("【自测】原类 TestTarget.<clinit> 初始化（正常；副本类不应再打印这一行）");
    }

    public int intField = 5;
    public String refField;

    public void act() {
        System.out.println("【自测】act() 被执行了（哑火失败）");
    }

    public boolean flag() {
        return true;
    }

    public String name() {
        return "x" + intField;
    }

    public long num() {
        return 7L;
    }

    public int getInt() {
        return intField + 1;
    }
}
