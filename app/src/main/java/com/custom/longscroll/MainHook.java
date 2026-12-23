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
    private static final int MAX_VELOCITY_THRESHOLD = 6500;

    // Флаг: палец только что оторвался от экрана (ACTION_UP), рывков при ведении пальцем не будет
    private static boolean isFingerReleased = false;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam.packageName.contains("camera") || lpparam.packageName.contains("agc")) {
            return;
        }

        XposedBridge.log("LongScroll v23: активен в " + lpparam.packageName);

        // 1. Базовое трение и потолок скорости в ViewConfiguration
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

        // 2. Прямой хук для Kate Mobile (и всех приложений на базе ListView / AbsListView)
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

        // 3. Отслеживаем момент отрыва пальца (ACTION_UP) для Google Play и зашифрованных RecyclerView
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
                            int action = ev.getActionMasked();
                            isFingerReleased = (action == MotionEvent.ACTION_UP);
                        }
                    }
                }
            );
        } catch (Throwable ignored) {}

        // 4. Усиливаем инерцию в VelocityTracker СТРОГО в момент отрыва пальца (ACTION_UP)
        // Это даёт длинный выкат в Google Play и любых обфусцированных приложениях БЕЗ рывков!
        XC_MethodHook releaseVelocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!isFingerReleased) return; // Пока палец на экране — не трогаем вообще!

                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return; // Только ось Y
                }

                float vel = (Float) res;
                float absVel = Math.abs(vel);
                if (absVel > 600f) {
                    // Мягкое продление выката для RecyclerView (Google Play и др.)
                    float boosted = vel * 1.45f;
                    if (Math.abs(boosted) > 9500f) {
                        boosted = Math.signum(vel) * 9500f;
                    }
                    param.setResult(boosted);
                }
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", releaseVelocityHook);
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", releaseVelocityHook);
        } catch (Throwable ignored) {}

        // 5. Стандартный OverScroller и SplineOverScroller (Nova Launcher, WB, Ozon)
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

        // 6. Собственный скроллер Telegram (org.telegram.ui.Components.Scroller)
        try {
            Class<?> tgScroller = XposedHelpers.findClassIfExists(
                "org.telegram.ui.Components.Scroller",
                lpparam.classLoader
            );
            if (tgScroller != null) {
                hookScrollerClass(tgScroller, 3);
                XposedBridge.hookAllConstructors(tgScroller, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        lowerFrictionField(param.thisObject);
                    }
                });
            }
        } catch (Throwable ignored) {}

        // 7. Фирменные скроллеры OnePlus 12
        try {
            Class<?> oplusOverScroller = XposedHelpers.findClassIfExists(
                "android.widget.OplusOverScroller",
                lpparam.classLoader
            );
            if (oplusOverScroller != null) {
                hookScrollerClass(oplusOverScroller, 3);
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
                    lowerFrictionField(param.thisObject);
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

    private void lowerFrictionField(Object obj) {
        if (obj == null) return;
        try {
            for (Field f : obj.getClass().getDeclaredFields()) {
                if (f.getType() == float.class && f.getName().toLowerCase().contains("friction")) {
                    f.setAccessible(true);
                    float current = f.getFloat(obj);
                    if (current > ZENFONE_FRICTION) {
                        f.setFloat(obj, ZENFONE_FRICTION);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }
}
