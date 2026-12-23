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
    // Точное трение как на видео с Zenfone 9: долгий, ровный выкат без резкой остановки
    private static final float ZENFONE_FRICTION = 0.0022f;

    // Крейсерский потолок скорости броска (пикс/сек):
    // не даёт списку срываться в быстрый полёт при резком свайпе, но и не создаёт рывков при ведении пальцем
    private static final int ZENFONE_MAX_VELOCITY = 4200;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Задаём трение и потолок скорости в ViewConfiguration (как в ZenUI / AOSP)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(ZENFONE_FRICTION)
            );
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant(ZENFONE_MAX_VELOCITY)
            );
        } catch (Throwable ignored) {}

        // 2. Настройка стандартного OverScroller (Nova Launcher, Kate Mobile и классические списки)
        try {
            XposedHelpers.findAndHookMethod(
                OverScroller.class,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = ZENFONE_FRICTION;
                    }
                }
            );

            XC_MethodHook initHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        ((OverScroller) param.thisObject).setFriction(ZENFONE_FRICTION);
                    } catch (Throwable ignored) {}
                }
            };
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, initHook);
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, Interpolator.class, initHook);

            // Ограничиваем пиковую скорость только в момент броска (fling), не трогая ведение пальцем
            XposedBridge.hookAllMethods(OverScroller.class, "fling", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    clampFlingVelocity(param.args);
                }
            });
        } catch (Throwable ignored) {}

        // 3. Настройка фирменных скроллеров OnePlus 12 (из дампа oplus-framework.jar)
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
                                param.args[0] = ZENFONE_FRICTION;
                            }
                        }
                    );
                } catch (Throwable ignored) {}

                XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        clampFlingVelocity(param.args);
                        tuneScrollerDeep(param.thisObject, new HashSet<>(), 0);
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    // Мягко ограничивает пиковую скорость броска в методах fling(startX, startY, velocityX, velocityY, ...)
    private void clampFlingVelocity(Object[] args) {
        if (args == null || args.length < 4) return;
        if (args[3] instanceof Integer) {
            int velY = (Integer) args[3];
            int absVel = Math.abs(velY);
            if (absVel > ZENFONE_MAX_VELOCITY) {
                int sign = velY > 0 ? 1 : -1;
                // Плавное сжатие сверхбыстрых рывков до крейсерской скорости Zenfone 9
                int clamped = ZENFONE_MAX_VELOCITY + (int) (Math.sqrt(absVel - ZENFONE_MAX_VELOCITY) * 15.0);
                args[3] = sign * clamped;
            }
        }
    }

    private void tuneScrollerDeep(Object obj, Set<Integer> visited, int depth) {
        if (obj == null || depth > 4) return;
        int id = System.identityHashCode(obj);
        if (visited.contains(id)) return;
        visited.add(id);

        try {
            XposedHelpers.callMethod(obj, "setFriction", ZENFONE_FRICTION);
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
                        if (name.contains("friction") && val > 0.0022f) {
                            f.setFloat(obj, ZENFONE_FRICTION);
                        } else if ((name.contains("damp") || name.contains("tension")) && val > 0.1f) {
                            f.setFloat(obj, val * 0.45f);
                        }
                    } else if (type == double.class) {
                        double val = f.getDouble(obj);
                        if (name.contains("friction") && val > 0.01) {
                            f.setDouble(obj, val * 0.40);
                        } else if ((name.contains("damp") || name.contains("tension")) && val > 0.1) {
                            f.setDouble(obj, val * 0.45);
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
