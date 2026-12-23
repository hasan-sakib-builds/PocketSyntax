package com.pockide.environment;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Tiny reflection helpers. ECJ, D8 and apksig are called through reflection so PocketSyntax
 * still compiles in Sketchware before you add those jars. Add the jars as local libraries
 * and the on-device build starts working; nothing else has to change.
 */
final class PcRef {
    private PcRef() {}

    static Class<?> cls(String name, String jarHint) throws PcException {
        try {
            return Class.forName(name);
        } catch (Throwable t) {
            throw new PcException("Library missing: " + jarHint + ". Add it as a local library in Sketchware.");
        }
    }

    static Object call(Object target, String method, Class<?>[] types, Object... args) throws PcException {
        try {
            Method m = target.getClass().getMethod(method, types);
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw new PcException(describe(root(e)), root(e));
        } catch (Throwable t) {
            throw new PcException("Reflection failed: " + target.getClass().getName() + "." + method + " (" + t + ")", t);
        }
    }

    static Object callStatic(Class<?> c, String method, Class<?>[] types, Object... args) throws PcException {
        try {
            Method m = c.getMethod(method, types);
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            throw new PcException(describe(root(e)), root(e));
        } catch (Throwable t) {
            throw new PcException("Reflection failed: " + c.getName() + "." + method + " (" + t + ")", t);
        }
    }

    static Throwable root(Throwable t) {
        while (t instanceof InvocationTargetException && t.getCause() != null) t = t.getCause();
        return t;
    }

    static String describe(Throwable t) {
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }
}
