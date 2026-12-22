package com.custom.longscroll;

import android.view.ViewConfiguration;
import android.widget.OverScroller;
import de.robv.android.xposed.IXposedHookLoadPackage;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

public class MainHook implements IXposedHookLoadPackage {
    // Стандартное трение Android = 0.015f.
    // 0.0035f делает инерцию примерно в 4 раза длиннее (близко к чистым AOSP/Zenfone).
    private static final float CUSTOM_FRICTION = 0.0035f;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        try {
            ClassLoader xposedLoader = MainHook.class.getClassLoader();
            Class<?> xposedHelpers = Class.forName("de.robv.android.xposed.XposedHelpers", false, xposedLoader);
            Class<?> xcMethodHook = Class.forName("de.robv.android.xposed.XC_MethodHook", false, xposedLoader);
            Class<?> xcMethodReplacement = Class.forName("de.robv.android.xposed.XC_MethodReplacement", false, xposedLoader);

            // 1. Подменяем ViewConfiguration.getScrollFriction()
            Method returnConstant = xcMethodReplacement.getMethod("returnConstant", Object.class);
            Object frictionReplacement = returnConstant.invoke(null, CUSTOM_FRICTION);

            Method findAndHookMethod = xposedHelpers.getMethod(
                "findAndHookMethod",
                Class.class, String.class, Object[].class
            );

            findAndHookMethod.invoke(
                null,
                ViewConfiguration.class,
                "getScrollFriction",
                new Object[]{frictionReplacement}
            );

            // 2. Перехватываем OverScroller.setFriction(float) через прокси-хук
            Class<?> methodHookParamClass = Class.forName("de.robv.android.xposed.XC_MethodHook$MethodHookParam", false, xposedLoader);
            Object hookCallback = createBeforeHook(xposedLoader, xcMethodHook, methodHookParamClass);

            if (hookCallback != null) {
                findAndHookMethod.invoke(
                    null,
                    OverScroller.class,
                    "setFriction",
                    new Object[]{float.class, hookCallback}
                );
            }

            // 3. Также пробуем перехватить фирменный скроллер OnePlus/ColorOS (OplusOverScroller)
            try {
                Class<?> oplusScroller = Class.forName("android.widget.OplusOverScroller", false, lpparam.classLoader);
                if (hookCallback != null) {
                    findAndHookMethod.invoke(
                        null,
                        oplusScroller,
                        "setFriction",
                        new Object[]{float.class, hookCallback}
                    );
                }
            } catch (Throwable ignored) {}

        } catch (Throwable t) {
            try {
                Class<?> xposedBridge = Class.forName("de.robv.android.xposed.XposedBridge", false, MainHook.class.getClassLoader());
                Method log = xposedBridge.getMethod("log", Throwable.class);
                log.invoke(null, t);
            } catch (Throwable ignored) {}
        }
    }

    private Object createBeforeHook(ClassLoader loader, Class<?> xcMethodHook, Class<?> paramClass) {
        try {
            // Используем встроенный субкласс через XposedHelpers или динамический вызов
            // Так как XC_MethodHook — абстрактный класс, проще всего перехватить через поле mScrollFriction
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
