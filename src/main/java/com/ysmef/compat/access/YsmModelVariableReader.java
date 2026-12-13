package com.ysmef.compat.access;

import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.ysm.YsmFork;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Reads model variables from the selected YSM fork without linking to its classes.
 *
 * <p>This is called once per drawn battle-mode player per frame (see
 * {@code YSMRuntimeModel#applyEntityVisibility}), so the reflective lookups are cached:
 * {@link Class#getMethod} walks the class hierarchy and runs a member search on every call,
 * and the concrete YSM classes never change within a process. Each accessor is therefore
 * resolved once per concrete class and the result (including "this fork has no such method")
 * is kept in a {@link ConcurrentHashMap}; a fork mismatch costs one failed lookup instead of
 * one per player per frame.
 */
public final class YsmModelVariableReader {
    private static final String OBF_POOL =
            "com.elfmcys.yesstevemodel.oOO0OO0oO0oooo00OooooO0O";
    private static final String SOURCE_POOL =
            "com.elfmcys.yesstevemodel.geckolib3.core.molang.util.StringPool";
    private static final String OBF_GETTER = "oOO0O0o0ooO0O0o0oo0oOooO";
    private static final String OBF_CONTAINER = "o0OOooo0o0OO00OoOOOo0o0O";
    private static final String OBF_GET_PROPERTY = "Oo0Oo0o00O00Oo0OOoOOoooo";
    private static final String OBF_GET_NAME = "o0OOooo0o0OO00OoOOOo0o0O";

    private static volatile Method poolGetName;
    private static volatile boolean poolLookupDone;
    private static volatile boolean failureLogged;

    // Per-concrete-class method caches. Four different objects are involved (the animatable,
    // its public-variable storage and its roaming container, plus the StringPool class), and
    // two of those share a method name, so each lookup site gets its own cache.
    private static final Map<Class<?>, Method> ANIMATABLE_GETTERS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> STORAGE_GET_PUBLIC = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> ROAMING_CONTAINERS = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> ROAMING_FOREACH = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Method> ROAMING_GET_PROPERTY = new ConcurrentHashMap<>();
    /** Cached result for "the fork does not expose this accessor"; never returned by getMethod. */
    private static final Method ABSENT = absentMarker();

    private YsmModelVariableReader() {}

    /**
     * Read only names actually referenced by the converted model. Ordinary v.*
     * variables live in YSM's public variable storage; v.roaming.* is a separate
     * synchronized struct and must be read by its leaf name.
     */
    public static Map<String, Float> read(Player player, Set<String> names) {
        if (player == null || names == null || names.isEmpty()) {
            return Map.of();
        }
        Object animatable = YsmAnimatableAccess.resolve(player);
        if (animatable == null) {
            return Map.of();
        }
        Method getName = poolGetName();
        if (getName == null) {
            return Map.of();
        }
        // Lazily allocated: the overwhelmingly common answer is "YSM's storage does not hold
        // any of the variables this model's scripts read", and an empty TreeMap per player per
        // frame was one of the measured allocations (performance review F3).
        java.util.TreeMap<String, Float> values = null;
        Method getter = accessor(ANIMATABLE_GETTERS, animatable.getClass(),
                "public model variables", OBF_GETTER, "getPropertyGetter");
        if (getter != null) {
            try {
                Object storage = getter.invoke(animatable);
                if (storage != null) {
                    Method getPublic = accessor(STORAGE_GET_PUBLIC, storage.getClass(),
                            "public model variables", OBF_GET_PROPERTY, "getPublic", int.class);
                    if (getPublic != null) {
                        for (String name : names) {
                            if (roamingLeaf(name) != null) {
                                continue;
                            }
                            Float value = numericProperty(storage, getPublic, getName, name);
                            if (value != null) {
                                if (values == null) values = new TreeMap<>();
                                values.put(name, value);
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                logFailureOnce("public model variables", e);
            }
        }
        // The roaming container is optional: some forks expose only the ordinary public
        // variables, and the original code treated a missing container as "no roaming values"
        // rather than as an error. That is preserved here (a null stage means "do not log").
        Method containerGetter = accessor(ROAMING_CONTAINERS, animatable.getClass(),
                null, OBF_CONTAINER, "getServerVarContainer");
        if (containerGetter != null) {
            try {
                Object roaming = containerGetter.invoke(animatable);
                if (roaming != null) {
                    // Only the local player's container can enumerate its names. Another
                    // player's synced copy (YSM 2.6.5) is a bare map whose missing entries
                    // read as 0, the value YSM's own scripts see for them as well.
                    Set<String> present = null;
                    Method forEach = accessor(ROAMING_FOREACH, roaming.getClass(),
                            null, OBF_GET_PROPERTY, "forEachVar", Consumer.class);
                    if (forEach != null) {
                        present = new HashSet<>();
                        forEach.invoke(roaming, (Consumer<String>) present::add);
                    }
                    Method getProperty = accessor(ROAMING_GET_PROPERTY, roaming.getClass(),
                            null, OBF_GET_PROPERTY, "getProperty", int.class);
                    if (getProperty != null) {
                        for (String name : names) {
                            String leaf = roamingLeaf(name);
                            if (leaf == null) continue;
                            if (present == null || present.contains(leaf)) {
                                Float value = numericProperty(roaming, getProperty, getName, leaf);
                                if (value != null) {
                                    if (values == null) values = new TreeMap<>();
                                    values.put(name, value);
                                }
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                logFailureOnce("roaming model variables", e);
            }
        }
        return values == null ? Map.of() : values;
    }

    /**
     * The cached accessor for {@code type}, resolved on first use.
     *
     * @param stage the log stage to report an absence under, or null when a missing method is
     *              an expected fork difference rather than a failure
     * @return the method, or null when the class does not expose it
     */
    private static Method accessor(Map<Class<?>, Method> cache, Class<?> type, String stage,
                                   String obfuscatedName, String sourceName, Class<?>... parameterTypes) {
        Method cached = cache.get(type);
        if (cached == null) {
            cached = cache.computeIfAbsent(type, key -> resolve(key, obfuscatedName, sourceName, parameterTypes));
        }
        if (cached == ABSENT) {
            if (stage != null) {
                String wanted = YsmFork.info().obfuscated() ? obfuscatedName : sourceName;
                logFailureOnce(stage, new NoSuchMethodException(type.getName() + "." + wanted));
            }
            return null;
        }
        return cached;
    }

    private static Method resolve(Class<?> type, String obfuscatedName, String sourceName,
                                  Class<?>... parameterTypes) {
        try {
            boolean obfuscated = YsmFork.info().obfuscated();
            return type.getMethod(obfuscated ? obfuscatedName : sourceName, parameterTypes);
        } catch (NoSuchMethodException | RuntimeException e) {
            // Cached, not re-thrown: this is a property of the class, and a fork without the
            // accessor would otherwise repeat the failed member search on every frame.
            return ABSENT;
        }
    }

    private static Method absentMarker() {
        try {
            return YsmModelVariableReader.class.getDeclaredMethod("noSuchMethodMarker");
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unused")
    private static void noSuchMethodMarker() {}

    private static Float numericProperty(Object owner, Method getter, Method getName, String name)
            throws ReflectiveOperationException {
        Object id = getName.invoke(null, name);
        if (!(id instanceof Integer key) || key == Integer.MIN_VALUE) {
            return null;
        }
        Object value = getter.invoke(owner, key);
        return value instanceof Number number && Float.isFinite(number.floatValue())
                ? number.floatValue() : null;
    }

    private static String roamingLeaf(String name) {
        if (name.startsWith("v.roaming.")) return name.substring("v.roaming.".length());
        if (name.startsWith("variable.roaming.")) return name.substring("variable.roaming.".length());
        return null;
    }

    private static synchronized Method poolGetName() {
        if (!poolLookupDone) {
            poolLookupDone = true;
            try {
                boolean obfuscated = YsmFork.info().obfuscated();
                Class<?> pool = Class.forName(obfuscated ? OBF_POOL : SOURCE_POOL);
                poolGetName = pool.getMethod(obfuscated ? OBF_GET_NAME : "getName", String.class);
            } catch (ReflectiveOperationException | RuntimeException e) {
                logFailureOnce("YSM StringPool", e);
            }
        }
        return poolGetName;
    }

    private static void logFailureOnce(String stage, Throwable error) {
        if (!failureLogged) {
            failureLogged = true;
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: cannot read {}: {}", stage, error.toString());
        }
    }
}
