package com.ysmef.compat.model.runtime;

/** Immutable identity captured on the render thread, sufficient for YSM's item predicates. */
record ItemQuery(String id, String namespace, String path, boolean isEmpty) {
    static final ItemQuery EMPTY = new ItemQuery(null, "", "", true);

    boolean matches(String pattern, boolean loose) {
        if (isEmpty) return loose && (pattern.equals("empty") || pattern.equals(":empty"));
        if (id == null) return false;
        if (pattern.startsWith("$")) return id.equals(pattern.substring(1));
        String tag = pattern.startsWith(":") ? pattern.substring(1) : pattern;
        return path.contains(tag) || (loose ? namespace.equals(tag) : id.equals(tag));
    }
}
