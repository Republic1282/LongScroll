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
    // 0.015f - стандарт; 0.0045f - мягкое трение для Nova Launcher (без избыточного разгона)
    private static final float CUSTOM_FRICTION = 0.0045f;

    // Порог скорости (пикс/сек): медленные свайпы ниже этого значения не усиливаются (убирает рывок)
    private static final float MIN_FLING_THRESHOLD = 1500f;
    // Максимальный плавный множитель для уверенных свайпов (вместо резких 2.2f)
    private static final float MAX_BOOST = 1.40f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Трение для классических списков (Nova Launcher и др.)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        // В Nova Launcher уже идеально работает трение — не добавляем туда множитель скорости
        if ("com.teslacoilsw.launcher".equals(lpparam.packageName)) {
            return;
        }

        // 2. Прогрессивный перехват скорости (плавный выкат без резкого старта на слабых свайпах)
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

                // Медленные свайпы (до 1500 px/s) оставляем 1:1 для точного контроля
                if (absVel <= MIN_FLING_THRESHOLD) {
                    return;
                }

                // Плавное нарастание множителя от 1.0 до MAX_BOOST (1.40) в зависимости от силы свайпа
                float ratio = Math.min((absVel - MIN_FLING_THRESHOLD) / 4500f, 1.0f);
                float smoothMultiplier = 1.0f + (MAX_BOOST - 1.0f) * ratio;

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
