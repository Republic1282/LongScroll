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
    // Низкое трение (0.0022f), чтобы даже при медленной скорости список долго тянулся
    private static final float CUSTOM_FRICTION = 0.0022f;

    // Множитель скорости 0.70f (снижает скорость на 30%, делая прокрутку неспешной и плавной)
    private static final float SLOW_SPEED_MULTIPLIER = 0.70f;
    // Мягкий потолок скорости, чтобы при резком свайпе список не срывался в быстрый полёт
    private static final float MAX_VELOCITY_CAP = 4200f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Понижаем трение в ViewConfiguration (Nova Launcher, Kate Mobile и классические списки)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        // 2. Устанавливаем низкое трение в стандартный OverScroller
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

        // 3. Замедляем скорость свайпа (0.70x) и ограничиваем пик (4200f) для спокойного, читаемого скролла
        XC_MethodHook slowVelocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return; // Только вертикальный скролл
                }

                float rawVel = (Float) res;
                float absVel = Math.abs(rawVel);
                if (absVel < 250f) return;

                float sign = Math.signum(rawVel);
                float slowedVel = absVel * SLOW_SPEED_MULTIPLIER;

                if (slowedVel > MAX_VELOCITY_CAP) {
                    slowedVel = MAX_VELOCITY_CAP;
                }

                param.setResult(sign * slowedVel);
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", slowVelocityHook);
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", slowVelocityHook);
        } catch (Throwable ignored) {}

        // 4. Ослабляем торможение в скроллерах OnePlus (без изменения mFinal, чтобы не было «качелей»)
        String[] scrollerClasses = {
            "android.widget.SpringOverScroller",
            "android.widget.OplusOverScroller",
            "com.oplus.widget.OplusOverScroller",
            "com.coui.appcompat.scroll.SpringOverScroller"
        };

        for (String className : scrollerClasses) {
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
            } catch (Throwable ignored) {}
        }
    }

    private void tuneScrollerDeep(Object obj, Set<Integer> visited, int depth) {
        if (obj == null || depth > 3) return;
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
                        if (name.contains("friction") && val > 0.0022f) {
                            f.setFloat(obj, CUSTOM_FRICTION);
                        } else if (name.contains("damp") && val > 0.1f) {
                            f.setFloat(obj, val * 0.50f);
                        }
                    } else if (type == double.class) {
                        double val = f.getDouble(obj);
                        if (name.contains("friction") && val > 0.01) {
                            f.setDouble(obj, val * 0.40);
                        } else if (name.contains("damp") && val > 0.1) {
                            f.setDouble(obj, val * 0.50);
                        }
                    } else if (!type.isPrimitive() && !type.getName().startsWith("android.content")
                            && !type.getName().startsWith("android.view")) {
                        Object nested = f.get(obj);
                        if (nested != null && (name.contains("scroller") || name.contains("config") || name.contains("spring"))) {
                            tuneScrollerDeep(nested, visited, depth + 1);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
    }
}
