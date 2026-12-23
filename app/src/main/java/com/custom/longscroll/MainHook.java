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
    private static final float CUSTOM_FRICTION = 0.0025f;
    // Множитель скорости (2.2f — заметно длиннее, сразу почувствуете разницу)
    private static final float VELOCITY_MULTIPLIER = 2.2f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        XposedBridge.log("LongScroll v2: активен в " + lpparam.packageName);

        // 1. Трение для классических списков (Nova Launcher и др.)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        // 2. Перехват всех методов getYVelocity / nativeGetVelocity в VelocityTracker
        XC_MethodHook velocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (res instanceof Float) {
                    // Если вызывается nativeGetVelocity(ptr, axis, id), axis == 1 означает ось Y
                    if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                        int axis = (Integer) param.args[1];
                        if (axis != 1) return; // Не трогаем горизонтальный свайп (ось X = 0)
                    }
                    param.setResult((Float) res * VELOCITY_MULTIPLIER);
                }
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", velocityHook);
        } catch (Throwable t) {
            XposedBridge.log("LongScroll nativeGetVelocity err: " + t.getMessage());
        }

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", velocityHook);
        } catch (Throwable ignored) {}
    }
}
