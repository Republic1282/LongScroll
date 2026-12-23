package com.custom.longscroll;

import android.content.Context;
import android.view.ViewConfiguration;
import android.view.animation.Interpolator;
import android.widget.OverScroller;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Set;

public class MainHook implements IXposedHookLoadPackage {
    // Идеальное трение из v20 (даёт пролёт до самого конца в Nova и длинный выкат в Kate Mobile)
    private static final float ZENFONE_FRICTION = 0.0009f;
    private static final int MAX_VELOCITY_THRESHOLD = 6500;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam.packageName.contains("camera") || lpparam.packageName.contains("agc")) {
            return;
        }

        XposedBridge.log("LongScroll v21: активен в " + lpparam.packageName);

        // 1. ViewConfiguration
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(ZENFONE_FRICTION)
            );
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant(12000)
            );
        } catch (Throwable ignored) {}

        // 2. Стандартный OverScroller и SplineOverScroller (Nova Launcher, Kate Mobile и др.)
        hookScrollerClass(OverScroller.class, 3);

        try {
            Class<?> splineClass = XposedHelpers.findClassIfExists(
                "android.widget.OverScroller$SplineOverScroller",
                lpparam.classLoader
            );
            if (splineClass != null) {
                hookFlingOnly(splineClass, 1);
            }
        } catch (Throwable ignored) {}

        // 3. Фирменные скроллеры OnePlus 12 (включая OplusSpringOverScroller для «Управления приложениями»)
        String[] oplusClasses = {
            "android.widget.OplusOverScroller",
            "android.widget.OplusSpringOverScroller",
            "android.widget.SpringOverScroller"
        };

        for (String clsName : oplusClasses) {
            try {
                Class<?> clazz = XposedHelpers.findClassIfExists(clsName, lpparam.classLoader);
                if (clazz != null) {
                    hookScrollerClass(clazz, 3);
                    // Снижаем вязкость пружины в OplusSpringOverScroller, чтобы «Управление приложениями» летело до конца
                    XposedBridge.hookAllConstructors(clazz, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            tuneSpringDamping(param.thisObject, new HashSet<>(), 0);
                        }
                    });
                    XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            tuneSpringDamping(param.thisObject, new HashSet<>(), 0);
                        }
                    });
                }
            } catch (Throwable ignored) {}
        }

        try {
            Class<?> oplusSpline = XposedHelpers.findClassIfExists(
                "android.widget.OplusOverScroller$OplusSplineOverScroller",
                lpparam.classLoader
            );
            if (oplusSpline != null) {
                hookFlingOnly(oplusSpline, 1);
            }
        } catch (Throwable ignored) {}
    }

    private void hookScrollerClass(Class<?> clazz, final int velIndex) {
        try {
            XposedHelpers.findAndHookMethod(
                clazz,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = ZENFONE_FRICTION;
                    }
                }
            );
        } catch (Throwable ignored) {}

        try {
            XC_MethodHook initHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        XposedHelpers.callMethod(param.thisObject, "setFriction", ZENFONE_FRICTION);
                    } catch (Throwable ignored) {}
                }
            };
            XposedHelpers.findAndHookConstructor(clazz, Context.class, initHook);
            XposedHelpers.findAndHookConstructor(clazz, Context.class, Interpolator.class, initHook);
        } catch (Throwable ignored) {}

        hookFlingOnly(clazz, velIndex);
    }

    private void hookFlingOnly(Class<?> clazz, final int velIndex) {
        try {
            XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || argsHasValidVel(param.args, velIndex)) {
                        int velY = (Integer) param.args[velIndex];
                        int absVel = Math.abs(velY);
                        if (absVel > MAX_VELOCITY_THRESHOLD) {
                            int sign = velY > 0 ? 1 : -1;
                            int clamped = MAX_VELOCITY_THRESHOLD + (int) (Math.sqrt(absVel - MAX_VELOCITY_THRESHOLD) * 28.0);
                            param.args[velIndex] = sign * clamped;
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private boolean argsHasValidVel(Object[] args, int index) {
        return args != null && args.length > index && args[index] instanceof Integer;
    }

    // Безопасно ослабляет только трение/демпфирование в ReboundConfig (без изменения mFinal)
    private void tuneSpringDamping(Object obj, Set<Integer> visited, int depth) {
        if (obj == null || depth > 3) return;
        int id = System.identityHashCode(obj);
        if (visited.contains(id)) return;
        visited.add(id);

        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    String name = f.getName().toLowerCase();
                    Class<?> type = f.getType();

                    if (type == float.class) {
                        float val = f.getFloat(obj);
                        if (name.contains("friction") && val > 0.001f) {
                            f.setFloat(obj, ZENFONE_FRICTION);
                        } else if (name.contains("damp") && val > 0.2f) {
                            f.setFloat(obj, val * 0.42f);
                        }
                    } else if (type == double.class) {
                        double val = f.getDouble(obj);
                        if (name.contains("friction") && val > 0.01) {
                            f.setDouble(obj, val * 0.35);
                        } else if (name.contains("damp") && val > 0.2) {
                            f.setDouble(obj, val * 0.42);
                        }
                    } else if (!type.isPrimitive() && (name.contains("scroller") || name.contains("config") || name.contains("rebound"))) {
                        Object nested = f.get(obj);
                        if (nested != null) {
                            tuneSpringDamping(nested, visited, depth + 1);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
    }
}
