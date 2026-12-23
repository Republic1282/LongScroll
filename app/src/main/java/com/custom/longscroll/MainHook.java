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
    // 0.015f - стандарт; 0.0040f - ровный длинный выкат для Nova Launcher
    private static final float CUSTOM_FRICTION = 0.0040f;

    // Минимальный порог скорости (600 px/s): отсекает только случайные микродвижения,
    // но подхватывает все обычные свайпы
    private static final float MIN_FLING_THRESHOLD = 600f;
    // Базовый множитель для обычных свайпов (сразу убирает вязкость OnePlus)
    private static final float BASE_BOOST = 1.45f;
    // Максимальный множитель для сильных свайпов (меньше прежних 2.2f, чтобы не было рывка)
    private static final float MAX_BOOST = 1.80f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        XposedBridge.log("LongScroll v3: активен в " + lpparam.packageName);

        // 1. Трение для классических списков (Nova Launcher и др.)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        // Для Nova Launcher оставляем только трение, чтобы не было двойного ускорения
        if ("com.teslacoilsw.launcher".equals(lpparam.packageName)) {
            return;
        }

        // 2. Плавный перехват скорости (компенсация торможения OxygenOS без резкого скачка)
        XC_MethodHook velocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    int axis = (Integer) param.args[1];
                    if (axis != 1) return; // Только вертикальный скролл
                }

                float velocity = (Float) res;
                float absVel = Math.abs(velocity);

                if (absVel <= MIN_FLING_THRESHOLD) {
                    return;
                }

                // Плавный переход от BASE_BOOST (1.45) до MAX_BOOST (1.80)
                float ratio = Math.min((absVel - MIN_FLING_THRESHOLD) / 4000f, 1.0f);
                float smoothMultiplier = BASE_BOOST + (MAX_BOOST - BASE_BOOST) * ratio;

                param.setResult(velocity * smoothMultiplier);
            }
        };

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "nativeGetVelocity", velocityHook);
        } catch (Throwable ignored) {}

        try {
            XposedBridge.hookAllMethods(VelocityTracker.class, "getYVelocity", velocityHook);
        } catch (Throwable ignored) {}
    }
}
