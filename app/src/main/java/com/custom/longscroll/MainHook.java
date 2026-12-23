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

public class MainHook implements IXposedHookLoadPackage {
    // Пониженное трение (0.0014f), чтобы выкат оставался длинным даже на невысокой скорости
    private static final float ZENFONE_FRICTION = 0.0014f;

    // Неспешный потолок скорости (1800 пикс/сек) — разница с v13 будет видна сразу
    private static final int ZENFONE_MAX_VELOCITY = 1800;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // Защита от запуска в камерах и системных процессах
        if (lpparam.packageName.contains("camera") || lpparam.packageName.contains("agc")) {
            return;
        }

        XposedBridge.log("LongScroll v16: активен в " + lpparam.packageName);

        // 1. Задаём трение и потолок скорости в ViewConfiguration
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

        // 2. Бесшовный ограничитель пика в VelocityTracker (не трогает медленные свайпы ниже 1600)
        XC_MethodHook smoothCapHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return; // Только ось Y
                }

                float rawVel = (Float) res;
                float absVel = Math.abs(rawVel);
                if (absVel <= 1600f) return;

                float sign = Math.signum(rawVel);
                float cappedVel = 1600f + (float) (Math.sqrt(absVel - 1600f) * 4.0);
                if (cappedVel > ZENFONE_MAX_VELOCITY) {
                    cappedVel = ZENFONE_MAX_VELOCITY;
                }

                param.setResult(sign * cappedVel);
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", smoothCapHook);
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", smoothCapHook);
        } catch (Throwable ignored) {}

        // 3. Настройка стандартного OverScroller и его внутреннего SplineOverScroller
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

            XposedBridge.hookAllMethods(OverScroller.class, "fling", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    clampFlingVelocity(param.args, 3);
                }
            });

            Class<?> splineClass = XposedHelpers.findClassIfExists(
                "android.widget.OverScroller$SplineOverScroller",
                lpparam.classLoader
            );
            if (splineClass != null) {
                XposedBridge.hookAllMethods(splineClass, "fling", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        clampFlingVelocity(param.args, 1);
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private void clampFlingVelocity(Object[] args, int index) {
        if (args == null || args.length <= index) return;
        if (args[index] instanceof Integer) {
            int velY = (Integer) args[index];
            int absVel = Math.abs(velY);
            if (absVel > ZENFONE_MAX_VELOCITY) {
                int sign = velY > 0 ? 1 : -1;
                args[index] = sign * ZENFONE_MAX_VELOCITY;
            }
        }
    }
}
