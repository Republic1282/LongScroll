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
    // Низкое трение как в чистом AOSP / ZenUI (убирает резкое торможение в конце)
    private static final float CUSTOM_FRICTION = 0.0030f;

    // Порог начала инерции (пикс/сек)
    private static final float MIN_VELOCITY = 400f;
    // Мягкий потолок скорости (пикс/сек): не даёт списку «выстреливать», даже если сильно дёрнуть палец
    private static final float MAX_VELOCITY_CAP = 6500f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. Понижаем трение для стандартных списков (Nova Launcher и др.)
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable ignored) {}

        // Ограничиваем пиковую скорость свайпа в ViewConfiguration, чтобы не было резких рывков
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant((int) MAX_VELOCITY_CAP)
            );
        } catch (Throwable ignored) {}

        if ("com.teslacoilsw.launcher".equals(lpparam.packageName)) {
            return;
        }

        // 2. Сглаживание кривой скорости (убирает рывок при резком дёргании пальца)
        XC_MethodHook smoothVelocityHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object res = param.getResult();
                if (!(res instanceof Float)) return;

                if (param.args != null && param.args.length == 3 && param.args[1] instanceof Integer) {
                    if ((Integer) param.args[1] != 1) return; // Только ось Y
                }

                float rawVel = (Float) res;
                float absVel = Math.abs(rawVel);
                if (absVel < MIN_VELOCITY) return;

                float sign = Math.signum(rawVel);
                float smoothedVel;

                if (absVel <= 3000f) {
                    // Спокойные свайпы: лёгкая поддержка, чтобы список не вязнул на старте
                    smoothedVel = absVel * 1.25f;
                } else {
                    // Сильные рывки: плавное компрессионное сглаживание (чем сильнее дёрнул, тем мягче гасится пик)
                    float excess = absVel - 3000f;
                    smoothedVel = 3750f + (float) (Math.sqrt(excess) * 42.0);
                }

                // Жёсткий мягкий потолок: даже при самом резком рывке скорость не превысит MAX_VELOCITY_CAP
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

        // 3. Снижаем вязкое торможение в фирменных скроллерах OnePlus / ColorOS (Настройки и системные меню)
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

                XposedBridge.hookAllConstructors(clazz, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            XposedHelpers.callMethod(param.thisObject, "setFriction", CUSTOM_FRICTION);
                        } catch (Throwable ignored) {}
                        lowerInternalFrictionFields(param.thisObject);
                    }
                });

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
