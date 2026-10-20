package com.terminalbane.client.obj;

/** 【第32轮修144】Wavefront OBJ 顶点（解剖自「永爱之刃」渲染体系，同款数据结构）。 */
public class Vertex {
    public float x, y, z;

    public Vertex(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public Vertex(float x, float y) {
        this(x, y, 0.0f);
    }
}