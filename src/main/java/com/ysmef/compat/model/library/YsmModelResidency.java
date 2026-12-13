package com.ysmef.compat.model.library;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Owns in-memory model usage order and the set of instantiated mesh resources.
 * It only selects eviction candidates; the caller releases GL, textures and
 * scripts on the render thread after selection.
 */
final class YsmModelResidency {
    private final LinkedHashMap<String, Boolean> accessOrder = new LinkedHashMap<>(64, 0.75f, true);
    private final java.util.Map<String, Long> baseBytes = new java.util.HashMap<>();
    private final Set<String> loadedMeshes = ConcurrentHashMap.newKeySet();

    synchronized void estimateBaseBytes(String modelId, long bytes) {
        baseBytes.put(modelId, Math.max(0, bytes));
    }

    synchronized long estimatedBytes(java.util.function.ToLongFunction<String> extraBytes) {
        long total = 0;
        for (String id : accessOrder.keySet()) total += baseBytes.getOrDefault(id, 0L) + extraBytes.applyAsLong(id);
        return total;
    }

    synchronized void touch(String modelId) {
        accessOrder.put(modelId, Boolean.TRUE);
    }

    synchronized void markLoaded(String modelId) {
        loadedMeshes.add(modelId);
        touch(modelId);
    }

    boolean isLoaded(String modelId) {
        return loadedMeshes.contains(modelId);
    }

    boolean forgetLoaded(String modelId) {
        return loadedMeshes.remove(modelId);
    }

    synchronized int trackedCount() {
        return accessOrder.size();
    }

    /**
     * Claims one oldest eligible entry immediately before the caller releases
     * its resources. Protected entries stay tracked so a later trim can retry
     * them once their pending or failed state clears.
     */
    synchronized String claimEviction(int cap, Predicate<String> protectedModel) {
        return claimEviction(cap, Long.MAX_VALUE, ignored -> 0L, protectedModel);
    }

    synchronized String claimEviction(int cap, long byteLimit,
            java.util.function.ToLongFunction<String> extraBytes, Predicate<String> protectedModel) {
        if (accessOrder.size() <= cap && (accessOrder.size() <= 1 || estimatedBytes(extraBytes) <= byteLimit)) {
            return null;
        }
        Iterator<String> iterator = accessOrder.keySet().iterator();
        while (iterator.hasNext()) {
            String modelId = iterator.next();
            if (protectedModel.test(modelId)) {
                continue;
            }
            iterator.remove();
            baseBytes.remove(modelId);
            return modelId;
        }
        return null;
    }

    synchronized void forget(String modelId) {
        accessOrder.remove(modelId);
        baseBytes.remove(modelId);
    }

    synchronized void clear() {
        accessOrder.clear();
        baseBytes.clear();
        loadedMeshes.clear();
    }
}
