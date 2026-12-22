package com.custom.longscroll;

import android.content.Context;
import android.view.ViewConfiguration;
import android.view.animation.Interpolator;
import android.widget.OverScroller;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MainHook implements IXposedHookLoadPackage {
    // 0.015f - стандарт Android.
    // 0.0025f - очень длинный, плавный выкат (сразу будет заметна разница).
    private static final float CUSTOM_FRICTION = 0.0025f;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        XposedBridge.log("LongScroll: загружен в " + lpparam.packageName);

        try {
            // 1. Подменяем ViewConfiguration.getScrollFriction()
            XposedHelpers.findAndHookMethod(
                ViewConfiguration.class,
                "getScrollFriction",
                XC_MethodReplacement.returnConstant(CUSTOM_FRICTION)
            );
        } catch (Throwable t) {
            XposedBridge.log("LongScroll error (ViewConfiguration): " + t.getMessage());
        }

        try {
            // 2. Хук на OverScroller.setFriction(float) и конструкторы
            XposedHelpers.findAndHookMethod(
                OverScroller.class,
                "setFriction",
                float.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.args[0] = CUSTOM_FRICTION;
                    }
                }
            );

            XC_MethodHook initHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        ((OverScroller) param.thisObject).setFriction(CUSTOM_FRICTION);
                    } catch (Throwable ignored) {}
                }
            };
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, initHook);
            XposedHelpers.findAndHookConstructor(OverScroller.class, Context.class, Interpolator.class, initHook);
        } catch (Throwable t) {
            XposedBridge.log("LongScroll error (OverScroller): " + t.getMessage());
        }

        try {
            // 3. Хук на фирменный скроллер OnePlus / ColorOS (OplusOverScroller)
            Class<?> oplusScroller = XposedHelpers.findClassIfExists("android.widget.OplusOverScroller", lpparam.classLoader);
            if (oplusScroller != null) {
                XposedBridge.log("LongScroll: найден OplusOverScroller в " + lpparam.packageName);
                XposedHelpers.findAndHookMethod(
                    oplusScroller,
                    "setFriction",
                    float.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            param.args[0] = CUSTOM_FRICTION;
                        }
                    }
                );
            }
        } catch (Throwable t) {
            XposedBridge.log("LongScroll error (OplusOverScroller): " + t.getMessage());
        }
    }
}
