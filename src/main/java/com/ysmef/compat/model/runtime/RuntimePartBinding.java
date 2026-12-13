package com.ysmef.compat.model.runtime;

import com.ysmef.compat.model.YSMMesh;
import yesman.epicfight.api.client.model.MeshPart;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Render-thread binding of one concrete mesh to the compiled bone-name table. */
record RuntimePartBinding(YSMMesh mesh, List<MeshPart> parts, List<String> names, int[] boneIndices) {
    static RuntimePartBinding bind(YSMMesh mesh, Map<String, Integer> boneIndex) {
        List<MeshPart> parts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        for (var entry : mesh.getPartEntrySetSafe()) {
            String name = entry.getKey();
            if (!name.startsWith(YSMMesh.BONE_PART_PREFIX)) continue;
            parts.add(entry.getValue());
            names.add(name);
            indices.add(boneIndex.getOrDefault(name.substring(YSMMesh.BONE_PART_PREFIX.length()), -1));
        }
        return new RuntimePartBinding(mesh, List.copyOf(parts), List.copyOf(names),
                indices.stream().mapToInt(Integer::intValue).toArray());
    }
}
