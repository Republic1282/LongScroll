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
    // 0.0024f — золотая середина: тянется долго (не обрывается как 0.0038f),
    // но не летит слишком быстро (как 0.0016f)
    private static final float CUSTOM_FRICTION = 0.0024f;

    // Порог начала инерции (пикс/сек)
    private static final float MIN_VELOCITY = 300f;
    // Нормальный потолок для QHD+ 120 Гц экрана OnePlus 12 (чтобы свайпы не «обрезались»)
    private static final float MAX_VELOCITY_CAP = 12000f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Низкое трение в ViewConfiguration (Nova Launcher, Kate Mobile и классические списки)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        // 2. Устанавливаем тягучее трение 0.0024f в стандартный OverScroller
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

        // 3. Мягкая поддержка скорости (убирает обрывистость, но без «качелей» и без резкого рывка)
        XC_MethodHook velocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return; // Только вертикальный скролл
                }

                float rawVel = (Float) res;
                float absVel = Math.abs(rawVel);
                if (absVel < MIN_VELOCITY) return;

                float sign = Math.signum(rawVel);
                float adjustedVel;

                if (absVel <= 6500f) {
                    // Обычные и средние свайпы: добавляем +28% плавной инерции, чтобы движение не обрывалось
                    adjustedVel = absVel * 1.28f;
                } else {
                    // Очень резкие рывки: мягко сглаживаем пик, чтобы не было «выстрела»
                    float excess = absVel - 6500f;
                    adjustedVel = 8320f + (float) (Math.sqrt(excess) * 45.0);
                }

                if (adjustedVel > MAX_VELOCITY_CAP) {
                    adjustedVel = MAX_VELOCITY_CAP;
                }

                param.setResult(sign * adjustedVel);
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", velocityHook);
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", velocityHook);
        } catch (Throwable ignored) {}

        // 4. Возвращаем снижение вязкости для скроллеров OnePlus (БЕЗ изменения mFinal, чтобы не было «качелей»)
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
                        if (name.contains("friction") && val > 0.0025f) {
                            f.setFloat(obj, CUSTOM_FRICTION);
                        } else if (name.contains("damp") && val > 0.1f) {
                            // Умеренно ослабляем демпфирование (на 45%), чтобы не было ни обрыва, ни «качелей»
                            f.setFloat(obj, val * 0.55f);
                        }
                    } else if (type == double.class) {
                        double val = f.getDouble(obj);
                        if (name.contains("friction") && val > 0.01) {
                            f.setDouble(obj, val * 0.45);
                        } else if (name.contains("damp") && val > 0.1) {
                            f.setDouble(obj, val * 0.55);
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
