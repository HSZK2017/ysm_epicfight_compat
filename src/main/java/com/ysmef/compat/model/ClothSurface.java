package com.ysmef.compat.model;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import yesman.epicfight.api.client.model.Mesh;
import yesman.epicfight.api.client.model.MeshPart;
import yesman.epicfight.api.client.model.VertexBuilder;

/**
 * A posed patch. Every corner on a seam receives one displacement in the same frame,
 * including corners split by UVs and the two faces of a thick panel.
 */
public final class ClothSurface {
    private final SkinProfile skin;
    private final Vector3f[] shifts;
    private final Matrix4f root = new Matrix4f();
    private final Vector3f[] p = {new Vector3f(), new Vector3f(), new Vector3f()};
    private final Vector3f normal = new Vector3f(), edge = new Vector3f(), original = new Vector3f();

    public ClothSurface(SkinProfile skin) {
        this.skin = skin;
        this.shifts = new Vector3f[skin.columns() * skin.rows()];
        for (int i = 0; i < shifts.length; i++) shifts[i] = new Vector3f();
    }

    public void publish(Matrix4f frame, Vector3f[] rest, Vector3f[] solved) {
        root.set(frame);
        for (int i = 0; i < shifts.length; i++) {
            root.transformPosition(rest[i], shifts[i]).negate().add(solved[i]);
        }
    }

    public Vector3f position(float[] xyz, int index, Vector3f out) {
        int i = index * 3;
        return root.transformPosition(xyz[i], xyz[i + 1], xyz[i + 2], out)
                .add(shifts[skin.vertices().get(index).node()]);
    }

    java.util.List<String> panels() {
        return skin.panels();
    }

    /** Same vertex consumer and material as the original pass, including outline and camera capture. */
    void draw(YSMMesh mesh, MeshPart part, PoseStack.Pose pose, VertexConsumer out, Mesh.DrawingFunction draw,
              int light, float red, float green, float blue, float alpha, int overlay) {
        var vertices = part.getVertices();
        var color = part.getColor(red, green, blue, alpha);
        float[] xyz = mesh.positions(), uv = mesh.uvs(), normals = mesh.normals();
        for (int i = 0; i < vertices.size(); i += 3) {
            for (int k = 0; k < 3; k++) {
                position(xyz, vertices.get(i + k).position, p[k]);
            }
            p[1].sub(p[0], normal).cross(p[2].sub(p[0], edge));
            int n = vertices.get(i).normal * 3;
            root.transformDirection(normals[n], normals[n + 1], normals[n + 2], original);
            if (normal.lengthSquared() < 1.0e-14f) normal.set(original);
            if (normal.dot(original) < 0) normal.negate();
            if (normal.lengthSquared() < 1.0e-14f) normal.set(0, 1, 0);
            normal.normalize().mul(pose.normal());
            for (int k = 0; k < 3; k++) {
                VertexBuilder vb = vertices.get(i + k);
                Vector3f v = pose.pose().transformPosition(p[k]);
                draw.draw(out, v.x, v.y, v.z, normal.x, normal.y, normal.z, light,
                        color.x, color.y, color.z, color.w, uv[2 * vb.uv], uv[2 * vb.uv + 1], overlay);
            }
        }
    }
}
