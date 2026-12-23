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
    // 0.015f - стандарт; 0.0038f - золотая середина (длинный выкат как в Zenfone 9, но не слишком быстро как в Kate)
    private static final float CUSTOM_FRICTION = 0.0038f;

    // Порог начала инерции (пикс/сек)
    private static final float MIN_VELOCITY = 350f;
    // Сниженный потолок скорости (5200 вместо 6500), чтобы в Kate Mobile не летело слишком быстро
    private static final float MAX_VELOCITY_CAP = 5200f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Понижаем трение в ViewConfiguration (работает в Nova Launcher, Kate Mobile и др.)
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

        // 2. Явно ставим трение 0.0038f в OverScroller (возвращает длинный плавный скролл в Nova Launcher)
        try {
            XposedHelpers.findAndHookMethod(
                OverScroller.class,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = CUSTOM_FRICTION;
                    }
                }
            );

            XC_MethodHook initHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        ((OverScroller) param.thisObject).setFriction(CUSTOM_FRICTION);
                    } catch (Throwable ignored) {}
                }
            };
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, initHook);
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, Interpolator.class, initHook);
        } catch (Throwable ignored) {}

        // 3. Мягкое сглаживание скорости без изменения mFinal (полностью убирает «качели» в Настройках)
        XC_MethodHook smoothVelocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return; // Только вертикальный скролл
                }

                float rawVel = (Float) res;
                float absVel = Math.abs(rawVel);
                if (absVel < MIN_VELOCITY) return;

                float sign = Math.signum(rawVel);
                float smoothedVel;

                if (absVel <= 2500f) {
                    // Спокойные свайпы: лёгкая поддержка (1.15x) для плавного хода
                    smoothedVel = absVel * 1.15f;
                } else {
                    // Сильные свайпы: мягкое ограничение пика, чтобы не было «качелей» и лишней скорости
                    float excess = absVel - 2500f;
                    smoothedVel = 2875f + (float) (Math.sqrt(excess) * 32.0);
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
    }
}
