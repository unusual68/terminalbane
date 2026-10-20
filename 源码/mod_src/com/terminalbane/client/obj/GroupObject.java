package com.terminalbane.client.obj;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import java.util.ArrayList;
import java.util.List;

/** 【第32轮修144】OBJ 组（按 g/o 分组，如 blade / sheath / item_blade）。 */
public class GroupObject {
    public String name;
    public List<Face> faces = new ArrayList<>();
    public int glDrawingMode;

    public GroupObject(String name) {
        this(name, -1);
    }

    public GroupObject(String name, int glDrawingMode) {
        this.name = name;
        this.glDrawingMode = glDrawingMode;
    }

    public void render(VertexConsumer consumer, PoseStack pose, int light, int color) {
        if (!faces.isEmpty()) {
            for (Face face : faces) {
                face.addFaceForRender(consumer, pose, light, color);
            }
        }
    }
}