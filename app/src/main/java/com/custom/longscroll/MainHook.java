package com.custom.longscroll;

import android.view.VelocityTracker;
import android.view.ViewConfiguration;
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
    // Ещё более низкое трение (0.0016f вместо 0.0030f), чтобы список долго «тянулся» до конца
    private static final float CUSTOM_FRICTION = 0.0016f;

    // Порог начала инерции (пикс/сек)
    private static final float MIN_VELOCITY = 350f;
    // Мягкий потолок скорости (оставляем удачный ограничитель из v6, чтобы не было рывка)
    private static final float MAX_VELOCITY_CAP = 6500f;
    // Множитель растяжения времени и дистанции выката (убирает резкую остановку в конце)
    private static final float GLIDE_STRETCH = 2.4f;

    private static boolean loggedStructure = false;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Трение и потолок скорости в стандартном ViewConfiguration
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant((int) MAX_VELOCITY_CAP)
            );
        } catch (Throwable ignored) {}

        if ("com.teslacoilsw.launcher".equals(lpparam.packageName)) {
            return;
        }

        // 2. Плавное сглаживание скорости свайпа (без рывка на старте, как в v6)
        XC_MethodHook smoothVelocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return;
                }

                float rawVel = (Float) res;
                float absVel = Math.abs(rawVel);
                if (absVel < MIN_VELOCITY) return;

                float sign = Math.signum(rawVel);
                float smoothedVel;

                if (absVel <= 3000f) {
                    smoothedVel = absVel * 1.25f;
                } else {
                    float excess = absVel - 3000f;
                    smoothedVel = 3750f + (float) (Math.sqrt(excess) * 42.0);
                }

                if (smoothedVel > MAX_VELOCITY_CAP) {
                    smoothedVel = MAX_VELOCITY_CAP;
                }

                param.setResult(sign * smoothedVel);
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", smoothVelocityHook);
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", smoothVelocityHook);
        } catch (Throwable ignored) {}

        // 3. Глубокая настройка фирменных скроллеров OnePlus / OxygenOS 14 (включая вложенные mScrollerX/Y)
        String[] scrollerClasses = {
            "android.widget.SpringOverScroller",
            "android.widget.OplusOverScroller",
            "com.oplus.widget.OplusOverScroller",
            "com.coui.appcompat.scroll.SpringOverScroller",
            "android.widget.OverScroller"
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

                // Перехватываем сам момент броска (fling), чтобы растянуть хвост анимации и ослабить демпфирование
                XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        tuneScrollerDeep(param.thisObject, new HashSet<>(), 0);
                        stretchFlingTail(param.thisObject, new HashSet<>(), 0);
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    // Рекурсивно проходит по самому скроллеру и его вложенным осям (mScrollerY, mFlingConfig и т.д.)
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
                        if (name.contains("friction") && val > 0.002f) {
                            f.setFloat(obj, CUSTOM_FRICTION);
                        } else if (name.contains("damp") && val > 0.1f) {
                            // Ослабляем вязкое сопротивление пружины OnePlus в 3 раза
                            f.setFloat(obj, val * 0.32f);
                        }
                    } else if (type == double.class) {
                        double val = f.getDouble(obj);
                        if (name.contains("friction") && val > 0.01) {
                            f.setDouble(obj, val * 0.30);
                        } else if (name.contains("damp") && val > 0.1) {
                            f.setDouble(obj, val * 0.32);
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

    // Растягиваем длительность (mDuration) и дистанцию (mFinal) пропорционально,
    // чтобы стартовая скорость не менялась, а список долго тянулся до остановки
    private void stretchFlingTail(Object obj, Set<Integer> visited, int depth) {
        if (obj == null || depth > 2) return;
        int id = System.identityHashCode(obj);
        if (visited.contains(id)) return;
        visited.add(id);

        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            try {
                Field durField = null;
                Field splineDurField = null;
                Field startField = null;
                Field finalField = null;
                Field distField = null;

                for (Field f : cls.getDeclaredFields()) {
                    f.setAccessible(true);
                    String n = f.getName();
                    if ("mDuration".equals(n) && f.getType() == int.class) durField = f;
                    else if ("mSplineDuration".equals(n) && f.getType() == int.class) splineDurField = f;
                    else if ("mStart".equals(n) && f.getType() == int.class) startField = f;
                    else if ("mFinal".equals(n) && f.getType() == int.class) finalField = f;
                    else if ("mSplineDistance".equals(n) && f.getType() == int.class) distField = f;
                    else if (!f.getType().isPrimitive() && n.toLowerCase().contains("scroller")) {
                        stretchFlingTail(f.get(obj), visited, depth + 1);
                    }
                }

                if (durField != null && startField != null && finalField != null) {
                    int dur = durField.getInt(obj);
                    int start = startField.getInt(obj);
                    int fin = finalField.getInt(obj);
                    int delta = fin - start;

                    if (dur > 0 && Math.abs(delta) > 50) {
                        durField.setInt(obj, (int) (dur * GLIDE_STRETCH));
                        if (splineDurField != null) {
                            int sDur = splineDurField.getInt(obj);
                            if (sDur > 0) splineDurField.setInt(obj, (int) (sDur * GLIDE_STRETCH));
                        }
                        finalField.setInt(obj, start + (int) (delta * GLIDE_STRETCH));
                        if (distField != null) {
                            int sDist = distField.getInt(obj);
                            distField.setInt(obj, (int) (sDist * GLIDE_STRETCH));
                        }
                    }
                }
            } catch (Throwable ignored) {}
            cls = cls.getSuperclass();
        }
    }
}
