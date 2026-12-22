package com.custom.longscroll;

import android.view.ViewConfiguration;
import de.robv.android.xposed.IXposedHookLoadPackage;
import java.lang.reflect.Method;

public class MainHook implements IXposedHookLoadPackage {
    private static final float CUSTOM_FRICTION = 0.0045f;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        try {
            Class<?> xposedHelpers = Class.forName("de.robv.android.xposed.XposedHelpers", false, lpparam.classLoader);
            Class<?> xcMethodReplacement = Class.forName("de.robv.android.xposed.XC_MethodReplacement", false, lpparam.classLoader);

            Method returnConstant = xcMethodReplacement.getMethod("returnConstant", Object.class);
            Object replacement = returnConstant.invoke(null, CUSTOM_FRICTION);

            Method findAndHook = xposedHelpers.getMethod(
                "findAndHookMethod",
                Class.class, String.class, Object[].class
            );
            findAndHook.invoke(null, ViewConfiguration.class, "getScrollFriction", new Object[]{replacement});
        } catch (Throwable ignored) {}
    }
}
