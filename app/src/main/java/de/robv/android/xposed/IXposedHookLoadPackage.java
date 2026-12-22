package de.robv.android.xposed;

public interface IXposedHookLoadPackage {
    class LoadPackageParam {
        public String packageName;
        public ClassLoader classLoader;
    }
    void handleLoadPackage(LoadPackageParam lpparam) throws Throwable;
}
