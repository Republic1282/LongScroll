package com.custom.longscroll;

import android.content.Context;
import android.util.AttributeSet;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.animation.Interpolator;
import android.widget.AbsListView;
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
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class MainHook implements IXposedHookLoadPackage {
    private static final float DEFAULT_FRICTION = 0.0012f;
    private static final float DEFAULT_MAX_VEL = 3800f;

    private static final float CLASSIC_FRICTION = 0.0014f;
    private static final float CLASSIC_MAX_VEL = 3600f;

    private static final String CONFIG_PATH = "/data/system/longscroll.conf";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        String pkg = lpparam.packageName;

        if (isExcludedPackage(pkg)) {
            return;
        }

        float friction = isClassicScrollApp(pkg) ? CLASSIC_FRICTION : DEFAULT_FRICTION;
        float maxVel = isClassicScrollApp(pkg) ? CLASSIC_MAX_VEL : DEFAULT_MAX_VEL;

        Map<String, Float> cfg = loadConfig();
        boolean fromFile = !cfg.isEmpty();
        if (cfg.containsKey("default_friction")) friction = cfg.get("default_friction");
        if (cfg.containsKey("default_max_vel")) maxVel = cfg.get("default_max_vel");
        if (cfg.containsKey(pkg + ".friction")) friction = cfg.get(pkg + ".friction");
        if (cfg.containsKey(pkg + ".max_vel")) maxVel = cfg.get(pkg + ".max_vel");

        final float finalFriction = friction;
        final float finalMaxVel = maxVel;

        XposedBridge.log("LongScroll v24: " + pkg + " [friction=" + finalFriction + ", maxVel=" + finalMaxVel + ", cfg=" + fromFile + "]");

        // 1. ViewConfiguration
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

        // 2. Главный рабочий хук для RecyclerView и современных списков: computeCurrentVelocity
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

        // 3. AbsListView (Kate FLite и классические списки)
        try {
            XposedHelpers.findAndHookMethod(
                AbsListView.class,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = finalFriction;
                    }
                }
            );

            XC_MethodHook listInitHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        ((AbsListView) param.thisObject).setFriction(finalFriction);
                    } catch (Throwable ignored) {}
                }
            };
            XposedHelpers.findAndHookConstructor(AbsListView.class, Context.class, listInitHook);
            XposedHelpers.findAndHookConstructor(AbsListView.class, Context.class, AttributeSet.class, listInitHook);
            XposedHelpers.findAndHookConstructor(AbsListView.class, Context.class, AttributeSet.class, int.class, listInitHook);
        } catch (Throwable ignored) {}

        // 4. OverScroller и SplineOverScroller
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

        // 5. Фирменные скроллеры OnePlus
        hookOplusScrollers(lpparam.classLoader, finalFriction, (int) finalMaxVel);
    }

    private void hookOplusScrollers(ClassLoader classLoader, float friction, int maxVel) {
        String[] oplusScrollerClasses = {
            "android.widget.OplusSpringOverScroller",
            "android.widget.OplusSpringOverScroller$ReboundOverScroller",
            "android.widget.OplusSpringOverScroller$ReboundOverScroller$ReboundConfig",
            "android.widget.SpringOverScroller",
            "android.widget.SpringOverScroller$ReboundOverScroller",
            "android.widget.SpringOverScroller$ReboundOverScroller$ReboundConfig",
            "android.widget.OplusOverScroller",
            "android.widget.OplusOverScroller$OplusSplineOverScroller"
        };

        for (String className : oplusScrollerClasses) {
            try {
                Class<?> clazz = XposedHelpers.findClassIfExists(className, classLoader);
                if (clazz == null) continue;

                final int velIndex = className.contains("SplineOverScroller") ? 1 : 3;

                XposedBridge.hookAllConstructors(clazz, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        tuneScrollerDeep(param.thisObject, friction, new HashSet<>(), 0);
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
                                param.args[0] = friction;
                            }
                        }
                    );
                } catch (Throwable ignored) {}

                XposedBridge.hookAllMethods(clazz, "fling", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        clampIntArg(param.args, velIndex, maxVel);
                        tuneScrollerDeep(param.thisObject, friction, new HashSet<>(), 0);
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    private void tuneScrollerDeep(Object obj, float friction, Set<Integer> visited, int depth) {
        if (obj == null || depth > 4) return;
        int id = System.identityHashCode(obj);
        if (visited.contains(id)) return;
        visited.add(id);

        try {
            XposedHelpers.callMethod(obj, "setFriction", friction);
        } catch (Throwable ignored) {}

        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    String name = f.getName().toLowerCase();
                    Class<?> type = f.getType();

                    if (type == float.class) {
                        float val = f.getFloat(obj);
                        if (name.contains("friction") && val > friction) {
                            f.setFloat(obj, friction);
                        } else if ((name.contains("damp") || name.contains("tension")) && val > 0.1f) {
                            f.setFloat(obj, val * 0.35f);
                        }
                    } else if (type == double.class) {
                        double val = f.getDouble(obj);
                        if (name.contains("friction") && val > 0.01) {
                            f.setDouble(obj, val * 0.35);
                        } else if ((name.contains("damp") || name.contains("tension")) && val > 0.1) {
                            f.setDouble(obj, val * 0.35);
                        }
                    } else if (!type.isPrimitive() && !type.getName().startsWith("android.content")
                            && !type.getName().startsWith("android.view")) {
                        Object nested = f.get(obj);
                        if (nested != null && (name.contains("scroller") || name.contains("config")
                                || name.contains("spring") || name.contains("rebound") || name.contains("ext"))) {
                            tuneScrollerDeep(nested, friction, visited, depth + 1);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
    }

    private void clampIntArg(Object[] args, int index, int maxVal) {
        if (args != null && args.length > index && args[index] instanceof Integer) {
            int vel = (Integer) args[index];
            int absVel = Math.abs(vel);
            if (absVel > maxVal) {
                int sign = vel > 0 ? 1 : -1;
                int clamped = maxVal + (int) (Math.sqrt(absVel - maxVal) * 10.0);
                args[index] = sign * clamped;
            }
        }
    }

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

    private boolean isExcludedPackage(String pkg) {
        return pkg.contains("camera")
            || pkg.contains("agc")
            || pkg.contains("gcam")
            || pkg.contains("webview")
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
