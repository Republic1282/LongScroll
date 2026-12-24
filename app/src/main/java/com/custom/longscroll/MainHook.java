package com.custom.longscroll;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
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
    private static final float NOVA_FRICTION = 0.0007f;
    private static final int MAX_VELOCITY_THRESHOLD = 6500;

    private static boolean isNovaFingerReleased = false;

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
                XC_MethodReplacement.returnConstant(12000)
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

        // 2. ИЗОЛИРОВАННО ТОЛЬКО ДЛЯ NOVA LAUNCHER (com.teslacoilsw.launcher)
        if (isNova) {
            try {
                XposedHelpers.findAndHookMethod(
                    ViewGroup.class,
                    "dispatchTouchEvent",
                    MotionEvent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            MotionEvent ev = (MotionEvent) param.args[0];
                            if (ev != null) {
                                isNovaFingerReleased = (ev.getActionMasked() == MotionEvent.ACTION_UP);
                            }
                        }
                    }
                );

                XC_MethodHook novaVelocityHook = new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!isNovaFingerReleased) return;

                        Object res = param.getResult();
                        if (!(res instanceof Float)) return;

                        if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                            if ((Integer) param.args[1] != 1) return;
                        }

                        float vel = (Float) res;
                        float absVel = Math.abs(vel);
                        if (absVel > 500f) {
                            float boosted = vel * 1.45f;
                            if (Math.abs(boosted) > 10500f) {
                                boosted = Math.signum(vel) * 10500f;
                            }
                            param.setResult(boosted);
                        }
                    }
                };

                XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", novaVelocityHook);
                XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", novaVelocityHook);
            } catch (Throwable ignored) {}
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
            hookAndroidXFling("androidx.recyclerview.widget.RecyclerView", 1, 1.55f, lpparam.classLoader);
            hookAndroidXFling("androidx.core.widget.NestedScrollView", 0, 1.55f, lpparam.classLoader);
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

    private void hookAndroidXFling(String className, final int velIndex, final float multiplier, ClassLoader cl) {
        try {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, cl);
            if (clazz == null) return;

            XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > velIndex && param.args[velIndex] instanceof Integer) {
                        int vel = (Integer) param.args[velIndex];
                        int boosted = (int) (vel * multiplier);
                        if (Math.abs(boosted) > 10500) {
                            boosted = (vel > 0 ? 1 : -1) * 10500;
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
