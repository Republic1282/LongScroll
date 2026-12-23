package com.custom.longscroll;

import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    // Низкое трение как на чистом AOSP / Zenfone 9
    private static final float CUSTOM_FRICTION = 0.0032f;
    // Умеренная прибавка скорости (без рывка на старте)
    private static final float VELOCITY_BOOST = 1.35f;
    // Растяжение времени анимации скролла (убирает резкое торможение OnePlus в конце)
    private static final float DURATION_STRETCH = 1.75f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        XposedBridge.log("LongScroll v4 (Zenfone physics): " + lpparam.packageName);

        // 1. Понижаем базовое трение
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        if ("com.teslacoilsw.launcher".equals(lpparam.packageName)) {
            return;
        }

        // 2. Мягкое увеличение скорости без резкого рывка
        XC_MethodHook velocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;
                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return;
                }
                float vel = (Float) res;
                if (Math.abs(vel) > 500f) {
                    param.setResult(vel * VELOCITY_BOOST);
                }
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", velocityHook);
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", velocityHook);
        } catch (Throwable ignored) {}

        // 3. Растягиваем длительность затухания в OverScroller / SplineOverScroller,
        // чтобы убрать фирменное «вязкое» торможение OxygenOS в конце прокрутки
        try {
            Class<?> splineScroller = XposedHelpers.findClassIfExists(
                "android.widget.OverScroller$SplineOverScroller",
                lpparam.classLoader
            );
            if (splineScroller != null) {
                XposedBridge.hookAllMethods(splineScroller, "fling", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            int duration = XposedHelpers.getIntField(param.thisObject, "mDuration");
                            if (duration > 0) {
                                XposedHelpers.setIntField(param.thisObject, "mDuration", (int) (duration * DURATION_STRETCH));
                            }
                        } catch (Throwable ignored) {}
                    }
                });
            }
        } catch (Throwable ignored) {}
    }
}
