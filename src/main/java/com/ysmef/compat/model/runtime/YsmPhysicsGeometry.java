package com.ysmef.compat.model.runtime;

import com.ysmef.compat.model.YSMMesh;
import org.joml.Vector3f;
import yesman.epicfight.api.client.model.MeshPart;
import yesman.epicfight.api.client.model.VertexBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Bind geometry detached from mesh parts and GL resources before a worker uses it. */
record YsmPhysicsGeometry(float[] positions, List<Part> parts) {
    record Part(String name, int ordinal, int[] vertexIndices) {}

    static YsmPhysicsGeometry capture(YSMMesh mesh) {
        if (mesh == null) {
            return new YsmPhysicsGeometry(new float[0], List.of());
        }
        float[] positions = mesh.positions();
        List<Part> parts = new ArrayList<>();
        int ordinal = 0;
        for (Map.Entry<String, MeshPart> entry : mesh.getPartEntrySetSafe()) {
            if (entry.getKey().startsWith(YSMMesh.BONE_PART_PREFIX)) {
                MeshPart part = entry.getValue();
                List<VertexBuilder> vertices = part == null ? null : part.getVertices();
                int[] indices = new int[vertices == null ? 0 : vertices.size()];
                if (vertices != null) {
                    int i = 0;
                    for (VertexBuilder vertex : vertices) {
                        indices[i++] = vertex.position;
                    }
                }
                parts.add(new Part(entry.getKey(), ordinal, indices));
            }
            ordinal++;
        }
        return new YsmPhysicsGeometry(positions == null ? new float[0] : positions.clone(), List.copyOf(parts));
    }

    void appendVertices(Part part, List<Vector3f> out) {
        int count = positions.length / 3;
        for (int index : part.vertexIndices()) {
            if (index >= 0 && index < count) {
                int i = index * 3;
                out.add(new Vector3f(positions[i], positions[i + 1], positions[i + 2]));
            }
        }
    }
}
