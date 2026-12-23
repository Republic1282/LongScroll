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

public class MainHook implements IXposedHookLoadPackage {
    // Сверхнизкое трение (0.0011f): тянет список на 1.5–2 экрана даже при невысокой скорости
    private static final float ZENFONE_FRICTION = 0.0011f;

    // Сбалансированный потолок скорости для QHD+ экрана OnePlus 12 (середина между 1800 и 4200)
    private static final int ZENFONE_MAX_VELOCITY = 3200;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam.packageName.contains("camera") || lpparam.packageName.contains("agc")) {
            return;
        }

        XposedBridge.log("LongScroll v19: активен в " + lpparam.packageName);

        // 1. Задаём низкое трение и потолок скорости в ViewConfiguration
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(ZENFONE_FRICTION)
            );
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant(ZENFONE_MAX_VELOCITY)
            );
        } catch (Throwable ignored) {}

        // 2. Низкое трение и мягкий ограничитель скорости в OverScroller и SplineOverScroller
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
                    clampIntArg(param.args, 3);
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
                        clampIntArg(param.args, 1);
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private void clampIntArg(Object[] args, int index) {
        if (args == null || args.length <= index) return;
        if (args[index] instanceof Integer) {
            int velY = (Integer) args[index];
            int absVel = Math.abs(velY);
            if (absVel > ZENFONE_MAX_VELOCITY) {
                int sign = velY > 0 ? 1 : -1;
                // Мягкое сжатие вместо жёсткого обрубания, чтобы дистанция выката не терялась
                int clamped = ZENFONE_MAX_VELOCITY + (int) (Math.sqrt(absVel - ZENFONE_MAX_VELOCITY) * 10.0);
                args[index] = sign * clamped;
            }
        }
    }
}
