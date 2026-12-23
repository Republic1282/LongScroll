package com.custom.longscroll;

import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Field;

public class MainHook implements IXposedHookLoadPackage {
    // 0.015f - стандарт; 0.0030f - долгий плавный выкат без резкой остановки
    private static final float CUSTOM_FRICTION = 0.0030f;
    // Небольшая прибавка скорости (1.25f) без рывка на старте
    private static final float VELOCITY_BOOST = 1.25f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Базовое трение (для Nova Launcher и стандартных списков)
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

        // 2. Плавное усиление скорости свайпа без резкого толчка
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

        // 3. Снижаем трение/демпфирование внутри фирменных скроллеров OnePlus / OPPO (SpringOverScroller / OplusOverScroller)
        String[] scrollerClasses = {
            "android.widget.SpringOverScroller",
            "android.widget.OplusOverScroller",
            "com.oplus.widget.OplusOverScroller",
            "com.coui.appcompat.scroll.SpringOverScroller"
        };

        for (String className : scrollerClasses) {
            try {
                Class<?> clazz = XposedHelpers.findClassIfExists(className, lpparam.classLoader);
                if (clazz == null) continue;

                // Вызываем setFriction(CUSTOM_FRICTION) после создания объекта скроллера
                XposedBridge.hookAllConstructors(clazz, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            XposedHelpers.callMethod(param.thisObject, "setFriction", CUSTOM_FRICTION);
                        } catch (Throwable ignored) {}
                        lowerInternalFrictionFields(param.thisObject);
                    }
                });

                // Блокируем попытки оболочки вернуть высокое трение обратно
                try {
                    XposedHelpers.findAndHookMethod(
                        clazz,
                        "setFriction",
                        float.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                param.args[0] = CUSTOM_FRICTION;
                            }
                        }
                    );
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
        }
    }

    // Находим внутренние поля трения/демпфирования в SpringOverScroller и снижаем их
    private void lowerInternalFrictionFields(Object scroller) {
        try {
            for (Field f : scroller.getClass().getDeclaredFields()) {
                String name = f.getName().toLowerCase();
                if (f.getType() == float.class && (name.contains("friction") || name.contains("damp"))) {
                    f.setAccessible(true);
                    float current = f.getFloat(scroller);
                    if (current > 0.005f) {
                        f.setFloat(scroller, CUSTOM_FRICTION);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }
}
