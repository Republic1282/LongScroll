package com.custom.longscroll;

import android.content.Context;
import android.view.ViewConfiguration;
import android.view.animation.Interpolator;
import android.widget.OverScroller;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import java.lang.reflect.Method;

public class MainHook implements IXposedHookLoadPackage {
    private static final float CUSTOM_FRICTION = 0.0035f;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        try {
            ClassLoader xposedLoader = MainHook.class.getClassLoader();
            Class<?> xposedHelpers = Class.forName("de.robv.android.xposed.XposedHelpers", false, xposedLoader);

            Method findAndHookMethod = xposedHelpers.getMethod(
                "findAndHookMethod",
                Class.class, String.class, Object[].class
            );
            Method findAndHookConstructor = xposedHelpers.getMethod(
                "findAndHookConstructor",
                Class.class, Object[].class
            );

            XC_MethodHook frictionHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    param.setResult(CUSTOM_FRICTION);
                }
            };
            findAndHookMethod.invoke(null, ViewConfiguration.class, "getScrollFriction", new Object[]{frictionHook});

            XC_MethodHook setFrictionHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.args[0] = CUSTOM_FRICTION;
                }
            };
            findAndHookMethod.invoke(null, OverScroller.class, "setFriction", new Object[]{float.class, setFrictionHook});

            XC_MethodHook afterInitHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        ((OverScroller) param.thisObject).setFriction(CUSTOM_FRICTION);
                    } catch (Throwable ignored) {}
                }
            };
            findAndHookConstructor.invoke(null, OverScroller.class, new Object[]{Context.class, afterInitHook});
            findAndHookConstructor.invoke(null, OverScroller.class, new Object[]{Context.class, Interpolator.class, afterInitHook});

            try {
                Class<?> oplusScroller = Class.forName("android.widget.OplusOverScroller", false, lpparam.classLoader);
                findAndHookMethod.invoke(null, oplusScroller, "setFriction", new Object[]{float.class, setFrictionHook});
                findAndHookConstructor.invoke(null, oplusScroller, new Object[]{Context.class, afterInitHook});
                findAndHookConstructor.invoke(null, oplusScroller, new Object[]{Context.class, Interpolator.class, afterInitHook});
            } catch (Throwable ignored) {}

        } catch (Throwable t) {
            try {
                Class<?> xposedBridge = Class.forName("de.robv.android.xposed.XposedBridge", false, MainHook.class.getClassLoader());
                Method log = xposedBridge.getMethod("log", Throwable.class);
                log.invoke(null, t);
            } catch (Throwable ignored) {}
        }
    }
}
