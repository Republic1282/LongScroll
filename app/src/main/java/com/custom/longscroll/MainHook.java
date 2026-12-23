package com.custom.longscroll;

import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    // 0.015f - стандарт Android; 0.0025f - пониженное трение для классических списков
    private static final float CUSTOM_FRICTION = 0.0025f;
    // Множитель скорости свайпа (2.0f = инерция в ~2 раза длиннее во всех приложениях)
    private static final float VELOCITY_MULTIPLIER = 2.0f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Понижаем базовое трение (для Nova Launcher и классического View)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        // 2. Универсально увеличиваем вертикальную скорость свайпа в VelocityTracker
        // Работает во всех приложениях, включая Настройки OnePlus, Telegram и AndroidX RecyclerView
        XC_MethodHook velocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (res instanceof Float) {
                    param.setResult((Float) res * VELOCITY_MULTIPLIER);
                }
            }
        };

        try {
            XposedHelpers.findAndHookMethod(VelocityTracker.class, "getYVelocity", velocityHook);
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(VelocityTracker.class, "getYVelocity", int.class, velocityHook);
        } catch (Throwable ignored) {}
    }
}
