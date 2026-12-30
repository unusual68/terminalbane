package demo;

/** 自测夹具：接口默认方法（档 4 应回退到接口 default 实现）。 */
public interface DefaultApi {
    default int apiValue() {
        return 7;
    }
}
