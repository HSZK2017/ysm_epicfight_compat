package com.ysmef.compat.model;

import yesman.epicfight.api.client.model.MeshPart;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** One render-thread store per mesh. Arrays have identity equality and live as long as EF's snapshot. */
final class SnapshotVisibility {
    private final Map<OpenMatrix4f[], Set<String>> hiddenParts = new WeakHashMap<>();

    void capture(OpenMatrix4f[] poses, Set<String> hiddenBones) {
        var names = new java.util.HashSet<String>();
        for (String name : hiddenBones) names.add(YSMMesh.BONE_PART_PREFIX + name);
        // An empty mask is a real capture in which every conditional part was visible.
        hiddenParts.put(poses, Set.copyOf(names));
    }

    boolean restore(OpenMatrix4f[] poses, Set<Map.Entry<String, MeshPart>> parts) {
        Set<String> hidden = hiddenParts.get(poses);
        if (hidden == null) return false;
        for (var entry : parts) {
            if (entry.getKey().startsWith(YSMMesh.BONE_PART_PREFIX)) {
                entry.getValue().setHidden(hidden.contains(entry.getKey()));
            }
        }
        return true;
    }
}
