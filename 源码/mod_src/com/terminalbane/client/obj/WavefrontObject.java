package com.terminalbane.client.obj;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * 【第32轮修144】Wavefront OBJ 解析 + 按组渲染（移植自「永爱之刃」体系，官方映射改写）。
 * <p>支持 v / vn / vt / f(v、v/vt、v/vt/vn、v//vn 四种) / g / o；
 * 渲染走 {@link #tessellateOnly}（只画指定组，如 blade / sheath / item_blade），与永爱同款用法。
 */
public class WavefrontObject {
    public final List<Vertex> vertices = new ArrayList<>();
    public final List<Vertex> vertexNormals = new ArrayList<>();
    public final List<TextureCoordinate> textureCoordinates = new ArrayList<>();
    public final List<GroupObject> groupObjects = new ArrayList<>();
    private GroupObject currentGroupObject;
    private final String fileName;

    public WavefrontObject(ResourceLocation resource) {
        this.fileName = resource.toString();
        try {
            java.util.Optional<Resource> opt = Minecraft.getInstance().getResourceManager().getResource(resource);
            if (opt.isEmpty()) {
                throw new ModelFormatException("model not found: " + this.fileName);
            }
            loadObjModel(opt.get().open());
        } catch (IOException e) {
            throw new ModelFormatException("IO Exception reading model format: " + this.fileName, e);
        }
    }

    private void loadObjModel(InputStream inputStream) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream))) {
            String line;
            int lineCount = 0;
            while ((line = reader.readLine()) != null) {
                lineCount++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                if (trimmed.startsWith("v ")) {
                    vertices.add(parseVertex(trimmed));
                    continue;
                }
                if (trimmed.startsWith("vn ")) {
                    vertexNormals.add(parseVertex(trimmed));
                    continue;
                }
                if (trimmed.startsWith("vt ")) {
                    textureCoordinates.add(parseTextureCoordinate(trimmed));
                    continue;
                }
                if (trimmed.startsWith("f ")) {
                    if (currentGroupObject == null) {
                        currentGroupObject = new GroupObject("Default");
                    }
                    try {
                        Face face = parseFace(trimmed);
                        if (face != null) {
                            currentGroupObject.faces.add(face);
                        }
                    } catch (Throwable ignored) {
                        // 单个面解析失败不拖垮整个模型
                    }
                    continue;
                }
                if (trimmed.startsWith("g ") || trimmed.startsWith("o ")) {
                    GroupObject group = new GroupObject(trimmed.substring(2).trim());
                    if (currentGroupObject != null) {
                        groupObjects.add(currentGroupObject);
                    }
                    currentGroupObject = group;
                }
            }
            if (currentGroupObject != null) {
                groupObjects.add(currentGroupObject);
            }
        } catch (IOException e) {
            throw new ModelFormatException("IO Exception reading model format: " + this.fileName, e);
        }
    }

    private Vertex parseVertex(String line) {
        String[] tokens = line.substring(2).trim().split("\\s+");
        float x = Float.parseFloat(tokens[0]);
        float y = Float.parseFloat(tokens[1]);
        float z = Float.parseFloat(tokens[2]);
        return new Vertex(x, y, z);
    }

    private TextureCoordinate parseTextureCoordinate(String line) {
        String[] tokens = line.substring(2).trim().split("\\s+");
        float u = Float.parseFloat(tokens[0]);
        float v = 1.0f - Float.parseFloat(tokens[1]); // 与永爱同款翻转
        return new TextureCoordinate(u, v);
    }

    private Face parseFace(String line) {
        String[] tokens = line.substring(2).trim().split("\\s+");
        if (tokens.length < 3) {
            return null;
        }
        Face face = new Face();
        face.vertices = new Vertex[tokens.length];
        face.textureCoordinates = new TextureCoordinate[tokens.length];
        face.vertexNormals = new Vertex[tokens.length];
        for (int i = 0; i < tokens.length; i++) {
            String[] sub = tokens[i].split("/");
            int vi = Integer.parseInt(sub[0]);
            face.vertices[i] = vi > 0 ? vertices.get(vi - 1) : vertices.get(vertices.size() + vi);
            if (sub.length > 1 && !sub[1].isEmpty()) {
                int ti = Integer.parseInt(sub[1]);
                face.textureCoordinates[i] = ti > 0 ? textureCoordinates.get(ti - 1) : textureCoordinates.get(textureCoordinates.size() + ti);
            }
            if (sub.length > 2 && !sub[2].isEmpty()) {
                int ni = Integer.parseInt(sub[2]);
                face.vertexNormals[i] = ni > 0 ? vertexNormals.get(ni - 1) : vertexNormals.get(vertexNormals.size() + ni);
            }
        }
        face.faceNormal = face.calculateFaceNormal();
        return face;
    }

    public void tessellateAll(VertexConsumer consumer, PoseStack pose, int light, int color) {
        for (GroupObject group : groupObjects) {
            group.render(consumer, pose, light, color);
        }
    }

    public void tessellateOnly(VertexConsumer consumer, PoseStack pose, int light, int color, String... groupNames) {
        for (GroupObject group : groupObjects) {
            for (String name : groupNames) {
                if (name.equalsIgnoreCase(group.name)) {
                    group.render(consumer, pose, light, color);
                }
            }
        }
    }

    public String getType() {
        return "obj";
    }
}