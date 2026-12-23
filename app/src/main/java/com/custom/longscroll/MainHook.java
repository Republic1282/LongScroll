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
    // Низкое трение (0.0014f), чтобы выкат оставался длинным как на Zenfone 9
    private static final float ZENFONE_FRICTION = 0.0014f;

    // Неспешный потолок скорости (1800 пикс/сек)
    private static final float ZENFONE_MAX_VELOCITY = 1800f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam.packageName.contains("camera") || lpparam.packageName.contains("agc")) {
            return;
        }

        XposedBridge.log("LongScroll v17: активен в " + lpparam.packageName);

        // 1. Трение и потолок скорости в ViewConfiguration
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(ZENFONE_FRICTION)
            );
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant((int) ZENFONE_MAX_VELOCITY)
            );
        } catch (Throwable ignored) {}

        // 2. Главный ограничитель: подменяем maxVelocity прямо в computeCurrentVelocity(units, maxVelocity)
        // Этот метод вызывают ВСЕ списки (RecyclerView, ListView, Nova, Kate Mobile) перед броском
        try {
            XposedHelpers.findAndHookMethod(
                VelocityTracker.class,
                "computeCurrentVelocity",
                int.class,
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        float maxVel = (Float) param.args[1];
                        if (maxVel > ZENFONE_MAX_VELOCITY) {
                            param.args[1] = ZENFONE_MAX_VELOCITY;
                        }
                    }
                }
            );
        } catch (Throwable ignored) {}

        // 3. Низкое трение в OverScroller для длинного выката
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
        } catch (Throwable ignored) {}
    }
}
