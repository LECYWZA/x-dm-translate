package de.robv.android.xposed.callbacks;

/** Compile-only stub of the real Xposed API (provided at runtime by LSPosed). */
public class XC_LoadPackage {

    public static final class LoadPackageParam {
        public String packageName;
        public String processName;
        public ClassLoader classLoader;
        public boolean isFirstApplication;
    }
}
