package com.custom.longscroll;

import android.content.Context;
import android.view.VelocityTracker;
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
    // Низкое трение (0.0020f): плавный, неспешный и долгий выкат как в AOSP / Zenfone 9
    private static final float CUSTOM_FRICTION = 0.0020f;
    // Мягкий потолок скорости (5000f), чтобы при резком рывке список не срывался
    private static final float MAX_VELOCITY_CAP = 5000f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Базовое трение в ViewConfiguration (Nova Launcher, Kate Mobile и классические списки)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        // 2. Стандартный OverScroller
        try {
            XposedHelpers.findAndHookMethod(
                OverScroller.class,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = CUSTOM_FRICTION;
                    }
                }
            );

            XC_MethodHook initHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        ((OverScroller) param.thisObject).setFriction(CUSTOM_FRICTION);
                    } catch (Throwable ignored) {}
                }
            };
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, initHook);
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, Interpolator.class, initHook);
        } catch (Throwable ignored) {}

        // 3. Бесшовный контроллер скорости (1:1 на спокойных свайпах без рывков + мягкий потолок 5000f)
        XC_MethodHook smoothCapHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return;
                }

                float rawVel = (Float) res;
                float absVel = Math.abs(rawVel);
                if (absVel <= 3500f) return;

                float sign = Math.signum(rawVel);
                float cappedVel = 3500f + (float) (Math.sqrt(absVel - 3500f) * 22.0);
                if (cappedVel > MAX_VELOCITY_CAP) {
                    cappedVel = MAX_VELOCITY_CAP;
                }

                param.setResult(sign * cappedVel);
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", smoothCapHook);
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", smoothCapHook);
        } catch (Throwable ignored) {}

        // 4. Точные классы скроллеров OnePlus 12 (из дампа oplus-framework.jar)
        String[] oplusScrollerClasses = {
            "android.widget.OplusSpringOverScroller",
            "android.widget.OplusSpringOverScroller$ReboundOverScroller",
            "android.widget.OplusSpringOverScroller$ReboundOverScroller$ReboundConfig",
            "android.widget.SpringOverScroller",
            "android.widget.SpringOverScroller$ReboundOverScroller",
            "android.widget.SpringOverScroller$ReboundOverScroller$ReboundConfig",
            "android.widget.OplusOverScroller",
            "android.widget.OplusOverScroller$OplusSplineOverScroller"
        };

        for (String className : oplusScrollerClasses) {
            try {
                Class<?> clazz = XposedHelpers.findClassIfExists(className, lpparam.classLoader);
                if (clazz == null) continue;

                XposedBridge.hookAllConstructors(clazz, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        tuneScrollerDeep(param.thisObject, new HashSet<>(), 0);
                    }
                });

                try {
                    XposedHelpers.findAndHookMethod(
                        clazz,
                        "setFriction",
                        float.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                param.args[0] = CUSTOM_FRICTION;
                            }
                        }
                    );
                } catch (Throwable ignored) {}

                XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        tuneScrollerDeep(param.thisObject, new HashSet<>(), 0);
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    private void tuneScrollerDeep(Object obj, Set<Integer> visited, int depth) {
        if (obj == null || depth > 4) return;
        int id = System.identityHashCode(obj);
        if (visited.contains(id)) return;
        visited.add(id);

        try {
            XposedHelpers.callMethod(obj, "setFriction", CUSTOM_FRICTION);
        } catch (Throwable ignored) {}

        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    String name = f.getName().toLowerCase();
                    Class<?> type = f.getType();

                    if (type == float.class) {
                        float val = f.getFloat(obj);
                        if (name.contains("friction") && val > 0.0020f) {
                            f.setFloat(obj, CUSTOM_FRICTION);
                        } else if ((name.contains("damp") || name.contains("tension")) && val > 0.1f) {
                            f.setFloat(obj, val * 0.50f);
                        }
                    } else if (type == double.class) {
                        double val = f.getDouble(obj);
                        if (name.contains("friction") && val > 0.01) {
                            f.setDouble(obj, val * 0.42);
                        } else if ((name.contains("damp") || name.contains("tension")) && val > 0.1) {
                            f.setDouble(obj, val * 0.50);
                        }
                    } else if (!type.isPrimitive() && !type.getName().startsWith("android.content")
                            && !type.getName().startsWith("android.view")) {
                        Object nested = f.get(obj);
                        if (nested != null && (name.contains("scroller") || name.contains("config")
                                || name.contains("spring") || name.contains("rebound") || name.contains("ext"))) {
                            tuneScrollerDeep(nested, visited, depth + 1);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
    }
}
