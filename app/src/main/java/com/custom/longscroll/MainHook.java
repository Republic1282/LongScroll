package com.custom.longscroll;

import android.content.Context;
import android.view.ViewConfiguration;
import android.view.animation.Interpolator;
import android.widget.AbsListView;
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
    private static final float ZENFONE_FRICTION = 0.0009f;
    private static final float NOVA_FRICTION = 0.00065f;
    private static final int MAX_VELOCITY_THRESHOLD = 6500;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        String pkg = lpparam.packageName;

        if (pkg.contains("camera") || pkg.contains("agc")) {
            return;
        }

        XposedBridge.log("LongScroll: активен в " + pkg);

        final boolean isNova = pkg.equals("com.teslacoilsw.launcher");
        final float targetFriction = isNova ? NOVA_FRICTION : ZENFONE_FRICTION;

        // 1. Базовый слой (работает в Telegram, Kate, Ozon, WB, Nova)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(targetFriction)
            );
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant(isNova ? 8500 : 12000)
            );
        } catch (Throwable ignored) {}

        hookScrollerClass(OverScroller.class, 3, targetFriction);
        try {
            Class<?> splineClass = XposedHelpers.findClassIfExists(
                "android.widget.OverScroller$SplineOverScroller",
                lpparam.classLoader
            );
            if (splineClass != null) {
                hookFlingOnly(splineClass, 1);
            }
        } catch (Throwable ignored) {}

        // 2. ИЗОЛИРОВАННО ДЛЯ NOVA LAUNCHER:
        // Спокойный старт (1.15f) + прямое снижение трения во внутреннем ViewFlinger (как в Telegram)
        if (isNova) {
            hookNovaRecyclerView("com.android.launcher3.allapps.AllAppsRecyclerView", lpparam.classLoader);
            hookNovaRecyclerView("androidx.recyclerview.widget.RecyclerView", lpparam.classLoader);
            return;
        }

        // 3. Telegram (org.telegram.ui.Components.Scroller)
        try {
            Class<?> tgScroller = XposedHelpers.findClassIfExists(
                "org.telegram.ui.Components.Scroller",
                lpparam.classLoader
            );
            if (tgScroller != null) {
                hookScrollerClass(tgScroller, 3, ZENFONE_FRICTION);
                XposedBridge.hookAllConstructors(tgScroller, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        lowerFrictionField(param.thisObject, ZENFONE_FRICTION);
                    }
                });
            }
        } catch (Throwable ignored) {}

        // 4. Kate Mobile / Kate FLite (AbsListView)
        if (pkg.contains("kate")) {
            try {
                XposedHelpers.findAndHookMethod(
                    AbsListView.class,
                    "setFriction",
                    float.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.args[0] = ZENFONE_FRICTION;
                        }
                    }
                );
                XposedBridge.hookAllConstructors(AbsListView.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            ((AbsListView) param.thisObject).setFriction(ZENFONE_FRICTION);
                        } catch (Throwable ignored) {}
                    }
                });
            } catch (Throwable ignored) {}
        }

        // 5. ЮMoney (ru.yoo.money)
        if (pkg.equals("ru.yoo.money")) {
            hookAndroidXFling("androidx.recyclerview.widget.RecyclerView", 1, 1.55f, 10500, lpparam.classLoader);
            hookAndroidXFling("androidx.core.widget.NestedScrollView", 0, 1.55f, 10500, lpparam.classLoader);
        }

        // 6. Фирменные скроллеры OnePlus 12
        try {
            Class<?> oplusOverScroller = XposedHelpers.findClassIfExists(
                "android.widget.OplusOverScroller",
                lpparam.classLoader
            );
            if (oplusOverScroller != null) {
                hookScrollerClass(oplusOverScroller, 3, targetFriction);
            }

            Class<?> oplusSpline = XposedHelpers.findClassIfExists(
                "android.widget.OplusOverScroller$OplusSplineOverScroller",
                lpparam.classLoader
            );
            if (oplusSpline != null) {
                hookFlingOnly(oplusSpline, 1);
            }
        } catch (Throwable ignored) {}
    }

    private void hookNovaRecyclerView(String className, ClassLoader cl) {
        try {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, cl);
            if (clazz == null) return;

            XposedBridge.hookAllConstructors(clazz, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    patchNovaInternalScroller(param.thisObject, new HashSet<>(), 0);
                }
            });

            XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // Обновляем трение во внутреннем скроллере перед каждым броском
                    patchNovaInternalScroller(param.thisObject, new HashSet<>(), 0);

                    if (param.args != null && param.args.length > 1 && param.args[1] instanceof Integer) {
                        int vel = (Integer) param.args[1];
                        int absVel = Math.abs(vel);
                        if (absVel < 350) return;

                        int sign = vel > 0 ? 1 : -1;
                        // Спокойная скорость как в Telegram (без резкого старта)
                        int finalVel = (int) (absVel * 1.15f);
                        if (finalVel > 8500) {
                            finalVel = 8500;
                        }
                        param.args[1] = sign * finalVel;
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    // Находит внутренний OverScroller / SplineOverScroller внутри AllAppsRecyclerView и снижает его трение
    private void patchNovaInternalScroller(Object obj, Set<Integer> visited, int depth) {
        if (obj == null || depth > 3) return;
        int id = System.identityHashCode(obj);
        if (visited.contains(id)) return;
        visited.add(id);

        if (obj instanceof OverScroller) {
            try {
                ((OverScroller) obj).setFriction(NOVA_FRICTION);
            } catch (Throwable ignored) {}
        }

        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Class<?> type = f.getType();
                    String name = f.getName().toLowerCase();

                    if (type == float.class && name.contains("friction")) {
                        float val = f.getFloat(obj);
                        if (val > NOVA_FRICTION && val <= 0.05f) {
                            f.setFloat(obj, NOVA_FRICTION);
                        }
                    } else if (!type.isPrimitive() && !type.getName().startsWith("android.content")
                            && !type.getName().startsWith("android.graphics")
                            && !type.getName().startsWith("java.")) {
                        Object nested = f.get(obj);
                        if (nested != null && (nested instanceof OverScroller
                                || name.contains("flinger") || name.contains("scroller"))) {
                            patchNovaInternalScroller(nested, visited, depth + 1);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
    }

    private void hookAndroidXFling(String className, final int velIndex, final float multiplier, final int maxCap, ClassLoader cl) {
        try {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, cl);
            if (clazz == null) return;

            XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > velIndex && param.args[velIndex] instanceof Integer) {
                        int vel = (Integer) param.args[velIndex];
                        int boosted = (int) (vel * multiplier);
                        if (Math.abs(boosted) > maxCap) {
                            boosted = (vel > 0 ? 1 : -1) * maxCap;
                        }
                        param.args[velIndex] = boosted;
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private void hookScrollerClass(Class<?> clazz, final int velIndex, final float friction) {
        try {
            XposedHelpers.findAndHookMethod(
                clazz,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = friction;
                    }
                }
            );
        } catch (Throwable ignored) {}

        try {
            XC_MethodHook initHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        XposedHelpers.callMethod(param.thisObject, "setFriction", friction);
                    } catch (Throwable ignored) {}
                    lowerFrictionField(param.thisObject, friction);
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
                    if (param.args != null && param.args.length > velIndex && param.args[velIndex] instanceof Integer) {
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

    private void lowerFrictionField(Object obj, float friction) {
        if (obj == null) return;
        try {
            for (Field f : obj.getClass().getDeclaredFields()) {
                if (f.getType() == float.class && f.getName().toLowerCase().contains("friction")) {
                    f.setAccessible(true);
                    float current = f.getFloat(obj);
                    if (current > friction) {
                        f.setFloat(obj, friction);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }
}
