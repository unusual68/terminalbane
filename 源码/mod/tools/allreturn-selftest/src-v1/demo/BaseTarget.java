package demo;

/** 自测夹具：父类实现（档 4 合法全返回时，子类重写的方法应回退到这里）。 */
public class BaseTarget {
    public int baseValue() {
        return 10;
    }

    public String baseName() {
        return "base";
    }

    public long baseNum() {
        return 20L;
    }

    public void baseAct() {
    }
}
