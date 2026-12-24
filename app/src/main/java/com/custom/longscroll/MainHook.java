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

public class MainHook implements IXposedHookLoadPackage {
    private static final float ZENFONE_FRICTION = 0.0009f;
    // Минимальное трение для Nova (0.00035f), чтобы перебить встроенное торможение лаунчера
    private static final float NOVA_FRICTION = 0.00035f;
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

        // 1. Базовый слой
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(targetFriction)
            );
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant(12000)
            );
        } catch (Throwable ignored) {}

        // 2. ИЗОЛИРОВАННО ДЛЯ NOVA LAUNCHER (включая фирменные скроллеры OnePlus 12)
        if (isNova) {
            hookNovaScroller(OverScroller.class, lpparam.classLoader);

            try {
                Class<?> splineClass = XposedHelpers.findClassIfExists(
                    "android.widget.OverScroller$SplineOverScroller",
                    lpparam.classLoader
                );
                if (splineClass != null) {
                    XposedBridge.hookAllConstructors(splineClass, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            lowerFrictionField(param.thisObject, NOVA_FRICTION);
                        }
                    });
                }

                // Фирменные скроллеры OnePlus, которые в прошлой версии не доходили до Nova из-за раннего return
                Class<?> oplusOverScroller = XposedHelpers.findClassIfExists(
                    "android.widget.OplusOverScroller",
                    lpparam.classLoader
                );
                if (oplusOverScroller != null) {
                    hookNovaScroller(oplusOverScroller, lpparam.classLoader);
                }

                Class<?> oplusSpline = XposedHelpers.findClassIfExists(
                    "android.widget.OplusOverScroller$OplusSplineOverScroller",
                    lpparam.classLoader
                );
                if (oplusSpline != null) {
                    XposedBridge.hookAllConstructors(oplusSpline, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            lowerFrictionField(param.thisObject, NOVA_FRICTION);
                        }
                    });
                }

                // Сбалансированный импульс для AllAppsRecyclerView (1.42x)
                Class<?> allAppsRv = XposedHelpers.findClassIfExists(
                    "com.android.launcher3.allapps.AllAppsRecyclerView",
                    lpparam.classLoader
                );
                if (allAppsRv != null) {
                    XposedBridge.hookAllMethods(allAppsRv, "fling", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length > 1 && param.args[1] instanceof Integer) {
                                int vel = (Integer) param.args[1];
                                int absVel = Math.abs(vel);
                                if (absVel >= 350) {
                                    int sign = vel > 0 ? 1 : -1;
                                    int boosted = (int) (absVel * 1.42f);
                                    if (boosted > 10500) boosted = 10500;
                                    param.args[1] = sign * boosted;
                                }
                            }
                        }
                    });
                }
            } catch (Throwable ignored) {}
            return;
        }

        // 3. Стандартный слой для всех остальных приложений (Telegram, Kate, Ozon, WB, ЮMoney)
        hookScrollerClass(OverScroller.class, 3, ZENFONE_FRICTION);
        try {
            Class<?> splineClass = XposedHelpers.findClassIfExists(
                "android.widget.OverScroller$SplineOverScroller",
                lpparam.classLoader
            );
            if (splineClass != null) {
                hookFlingOnly(splineClass, 1);
            }
        } catch (Throwable ignored) {}

        // 4. Telegram (org.telegram.ui.Components.Scroller)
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

        // 5. Kate Mobile / Kate FLite (AbsListView)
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

        // 6. ЮMoney (ru.yoo.money)
        if (pkg.equals("ru.yoo.money")) {
            hookAndroidXFling("androidx.recyclerview.widget.RecyclerView", 1, 1.55f, 10500, lpparam.classLoader);
            hookAndroidXFling("androidx.core.widget.NestedScrollView", 0, 1.55f, 10500, lpparam.classLoader);
        }

        // 7. Фирменные скроллеры OnePlus 12
        try {
            Class<?> oplusOverScroller = XposedHelpers.findClassIfExists(
                "android.widget.OplusOverScroller",
                lpparam.classLoader
            );
            if (oplusOverScroller != null) {
                hookScrollerClass(oplusOverScroller, 3, ZENFONE_FRICTION);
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

    private void hookNovaScroller(Class<?> clazz, ClassLoader cl) {
        try {
            XposedBridge.hookAllConstructors(clazz, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length >= 2 && param.args[1] instanceof Interpolator) {
                        param.args[1] = null;
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        XposedHelpers.callMethod(param.thisObject, "setFriction", NOVA_FRICTION);
                    } catch (Throwable ignored) {}
                    lowerFrictionField(param.thisObject, NOVA_FRICTION);
                }
            });

            XposedHelpers.findAndHookMethod(
                clazz,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = NOVA_FRICTION;
                    }
                }
            );
        } catch (Throwable ignored) {}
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
