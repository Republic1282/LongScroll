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
    // Сбалансированное низкое трение (0.0018f): плавный долгий выкат без резкой остановки и без улёта в бесконечность
    private static final float ZENFONE_FRICTION = 0.0018f;

    // Высокий потолок скорости (24000): резкий взмах пальцем на 120 Гц не обрезается
    private static final int MAX_VELOCITY_THRESHOLD = 24000;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam.packageName.contains("camera") || lpparam.packageName.contains("agc")) {
            return;
        }

        XposedBridge.log("LongScroll v21: активен в " + lpparam.packageName);

        // 1. Задаём низкое трение и снимаем искусственный потолок скорости в ViewConfiguration
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(ZENFONE_FRICTION)
            );
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant(24000)
            );
        } catch (Throwable ignored) {}

        // 2. Настройка стандартного OverScroller и SplineOverScroller
        hookScrollerClass(OverScroller.class, 3);

        try {
            Class<?> splineClass = XposedHelpers.findClassIfExists(
                "android.widget.OverScroller$SplineOverScroller",
                lpparam.classLoader
            );
            if (splineClass != null) {
                hookScrollerClass(splineClass, 1);
            }
        } catch (Throwable ignored) {}

        // 3. Полная поддержка фирменного скроллера OnePlus (OplusOverScroller и OplusSplineOverScroller)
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
                hookScrollerClass(oplusSpline, 1);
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
                    if (param.args == null || param.args.length <= velIndex) return;
                    if (param.args[velIndex] instanceof Integer) {
                        int velY = (Integer) param.args[velIndex];
                        int absVel = Math.abs(velY);
                        if (absVel > MAX_VELOCITY_THRESHOLD) {
                            int sign = velY > 0 ? 1 : -1;
                            int clamped = MAX_VELOCITY_THRESHOLD + (int) (Math.sqrt(absVel - MAX_VELOCITY_THRESHOLD) * 35);
                            param.args[velIndex] = sign * clamped;
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }
}
