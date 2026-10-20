package com.terminalbane.client.obj;

/** 【第32轮修144】OBJ 纹理坐标（u, v; v 解析时按永爱同款做了 1-v 翻转）。 */
public class TextureCoordinate {
    public float u, v, w;

    public TextureCoordinate(float u, float v) {
        this(u, v, 0.0f);
    }

    public TextureCoordinate(float u, float v, float w) {
        this.u = u;
        this.v = v;
        this.w = w;
    }
}