package com.terminalbane.client.obj;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.FastColor;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * 【第32轮修144】OBJ 面（三角形/四边形）——把顶点数据写进 VertexConsumer。
 * <p>逐行移植自「永爱之刃」体系（同款顶点写法：position → color → uv → overlay → light → normal → endVertex），
 * 名称改用官方映射；去掉它家的 alphaOverride / uvOperator 等我们不需要的扩展。
 */
public class Face {
    public Vertex[] vertices;
    public Vertex[] vertexNormals;
    public Vertex faceNormal;
    public TextureCoordinate[] textureCoordinates;

    public void addFaceForRender(VertexConsumer consumer, PoseStack pose, int light, int color) {
        addFaceForRender(consumer, 5.0E-4f, pose.last().pose(), light, color);
    }

    public void addFaceForRender(VertexConsumer consumer, float textureOffset, Matrix4f transform, int light, int color) {
        if (faceNormal == null) {
            faceNormal = calculateFaceNormal();
        }
        float averageU = 0.0f;
        float averageV = 0.0f;
        if (textureCoordinates != null && textureCoordinates.length > 0) {
            for (TextureCoordinate tc : textureCoordinates) {
                if (tc == null) {
                    continue;
                }
                averageU += tc.u;
                averageV += tc.v;
            }
            averageU /= (float) textureCoordinates.length;
            averageV /= (float) textureCoordinates.length;
        }
        for (int i = 0; i < vertices.length; i++) {
            putVertex(consumer, i, transform, textureOffset, averageU, averageV, light, color);
        }
    }

    private void putVertex(VertexConsumer c, int i, Matrix4f transform, float textureOffset,
                           float averageU, float averageV, int light, int color) {
        c.vertex(transform, vertices[i].x, vertices[i].y, vertices[i].z);
        c.color(FastColor.ARGB32.red(color), FastColor.ARGB32.green(color),
                FastColor.ARGB32.blue(color), FastColor.ARGB32.alpha(color));
        if (textureCoordinates != null && textureCoordinates.length > 0 && textureCoordinates[i] != null) {
            float offsetU = textureOffset;
            float offsetV = textureOffset;
            float u = textureCoordinates[i].u;
            float v = textureCoordinates[i].v;
            if (u > averageU) {
                offsetU = -offsetU;
            }
            if (v > averageV) {
                offsetV = -offsetV;
            }
            c.uv(u + offsetU, v + offsetV);
        } else {
            c.uv(0.0f, 0.0f);
        }
        c.overlayCoords(OverlayTexture.NO_OVERLAY);
        c.uv2(light);
        Vector3f n;
        if (vertexNormals != null && i < vertexNormals.length && vertexNormals[i] != null) {
            n = new Vector3f(vertexNormals[i].x, vertexNormals[i].y, vertexNormals[i].z);
        } else {
            n = new Vector3f(faceNormal.x, faceNormal.y, faceNormal.z);
        }
        n.mul(new Matrix3f(transform));
        n.normalize();
        c.normal(n.x(), n.y(), n.z());
        c.endVertex();
    }

    public Vertex calculateFaceNormal() {
        Vec3 v1 = new Vec3(vertices[1].x - vertices[0].x, vertices[1].y - vertices[0].y, vertices[1].z - vertices[0].z);
        Vec3 v2 = new Vec3(vertices[2].x - vertices[0].x, vertices[2].y - vertices[0].y, vertices[2].z - vertices[0].z);
        Vec3 normal = v1.cross(v2).normalize();
        return new Vertex((float) normal.x, (float) normal.y, (float) normal.z);
    }
}