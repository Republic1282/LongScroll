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
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.HashMap;
import java.util.Map;

public class MainHook implements IXposedHookLoadPackage {
    // Профиль по умолчанию (для современных RecyclerView: Telegram, Ozon, WB, Avito, YouTube)
    private static final float DEFAULT_FRICTION = 0.0015f;
    private static final float DEFAULT_MAX_VEL = 2500f;

    // Профиль для классического OverScroller (Nova Launcher, Kate Mobile, MT Manager, 4PDA)
    private static final float CLASSIC_FRICTION = 0.0018f;
    private static final float CLASSIC_MAX_VEL = 2200f;

    private static final String CONFIG_PATH = "/data/local/tmp/longscroll.conf";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        String pkg = lpparam.packageName;

        // 1. Жёсткий чёрный список: камеры, банки, браузеры и игры (защита от крашей и лишней нагрузки)
        if (isExcludedPackage(pkg)) {
            return;
        }

        // 2. Определяем базовый профиль под тип приложения
        float friction = isClassicScrollApp(pkg) ? CLASSIC_FRICTION : DEFAULT_FRICTION;
        float maxVel = isClassicScrollApp(pkg) ? CLASSIC_MAX_VEL : DEFAULT_MAX_VEL;

        // 3. Проверяем ручные переопределения из /data/local/tmp/longscroll.conf (если файл создан)
        Map<String, Float> cfg = loadConfig();
        if (cfg.containsKey("default_friction")) friction = cfg.get("default_friction");
        if (cfg.containsKey("default_max_vel")) maxVel = cfg.get("default_max_vel");
        if (cfg.containsKey(pkg + ".friction")) friction = cfg.get(pkg + ".friction");
        if (cfg.containsKey(pkg + ".max_vel")) maxVel = cfg.get(pkg + ".max_vel");

        final float finalFriction = friction;
        final float finalMaxVel = maxVel;

        XposedBridge.log("LongScroll v18: " + pkg + " [friction=" + finalFriction + ", maxVel=" + finalMaxVel + "]");

        // 4. Подменяем ViewConfiguration
        try {
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(finalFriction)
            );
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScaledMaximumFlingVelocity",
                XC_MethodReplacement.returnConstant((int) finalMaxVel)
            );
        } catch (Throwable ignored) {}

        // 5. Бесшовное ограничение максимальной скорости в computeCurrentVelocity (без рывков!)
        try {
            XposedHelpers.findAndHookMethod(
                VelocityTracker.class,
                "computeCurrentVelocity",
                int.class,
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        float currentMax = (Float) param.args[1];
                        if (currentMax > finalMaxVel) {
                            param.args[1] = finalMaxVel;
                        }
                    }
                }
            );
        } catch (Throwable ignored) {}

        // 6. Настройка OverScroller и внутреннего SplineOverScroller
        try {
            XposedHelpers.findAndHookMethod(
                OverScroller.class,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = finalFriction;
                    }
                }
            );

            XC_MethodHook initHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        ((OverScroller) param.thisObject).setFriction(finalFriction);
                    } catch (Throwable ignored) {}
                }
            };
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, initHook);
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, Interpolator.class, initHook);

            XposedBridge.hookAllMethods(OverScroller.class, "fling", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    clampIntArg(param.args, 3, (int) finalMaxVel);
                }
            });

            Class<?> splineClass = XposedHelpers.findClassIfExists(
                "android.widget.OverScroller$SplineOverScroller",
                lpparam.classLoader
            );
            if (splineClass != null) {
                XposedBridge.hookAllMethods(splineClass, "fling", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        clampIntArg(param.args, 1, (int) finalMaxVel);
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private void clampIntArg(Object[] args, int index, int maxVal) {
        if (args != null && args.length > index && args[index] instanceof Integer) {
            int vel = (Integer) args[index];
            if (Math.abs(vel) > maxVal) {
                args[index] = (vel > 0 ? 1 : -1) * maxVal;
            }
        }
    }

    // Приложения на классическом Android SDK (ListView / стандартный OverScroller)
    private boolean isClassicScrollApp(String pkg) {
        return pkg.contains("teslacoilsw.launcher")
            || pkg.contains("lawnchair")
            || pkg.contains("perm.kate")
            || pkg.contains("fenrir_kate")
            || pkg.contains("katextra")
            || pkg.contains("bin.mt.plus")
            || pkg.contains("forpda")
            || pkg.contains("fourpda")
            || pkg.contains("mixplorer")
            || pkg.contains("xplore")
            || pkg.contains("rootexplorer")
            || pkg.contains("moonreader");
    }

    // Исключаем камеры, банки, нативные браузеры и игры
    private boolean isExcludedPackage(String pkg) {
        return pkg.contains("camera")
            || pkg.contains("agc")
            || pkg.contains("gcam")
            || pkg.contains("sberbank")
            || pkg.contains("gazprombank")
            || pkg.contains("bspb")
            || pkg.contains("yandex.bank")
            || pkg.contains("sbpay")
            || pkg.contains("gosuslugi")
            || pkg.contains("binance")
            || pkg.contains("chrome")
            || pkg.contains("yandex.browser")
            || pkg.contains("brave")
            || pkg.contains("emmx")
            || pkg.contains("opera")
            || pkg.contains("firefox")
            || pkg.contains("torbrowser")
            || pkg.contains("ucmobile")
            || pkg.contains("uc.browser")
            || pkg.contains("kiwibrowser")
            || pkg.contains("sbrowser")
            || pkg.contains("ea.game")
            || pkg.contains("geometryjump")
            || pkg.contains("smashhit")
            || pkg.contains("zeptolab");
    }

    private Map<String, Float> loadConfig() {
        Map<String, Float> map = new HashMap<>();
        File file = new File(CONFIG_PATH);
        if (!file.exists() || !file.canRead()) {
            return map;
        }
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#") || !line.contains("=")) continue;
                String[] parts = line.split("=", 2);
                try {
                    map.put(parts[0].trim(), Float.parseFloat(parts[1].trim()));
                } catch (NumberFormatException ignored) {}
            }
        } catch (Throwable ignored) {}
        return map;
    }
}
