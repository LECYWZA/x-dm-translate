package de.robv.android.xposed;

/** Compile-only stub of the real Xposed API (provided at runtime by LSPosed). */
public abstract class XC_MethodHook {

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    public static class MethodHookParam {
        /** The hooked method / constructor (real API exposes java.lang.reflect.Member). */
        public java.lang.reflect.Member method;
        public Object thisObject;
        public Object[] args;

        public Object getResult() {
            return null;
        }

        public void setResult(Object result) {
        }

        public Throwable getThrowable() {
            return null;
        }

        public void setThrowable(Throwable throwable) {
        }
    }

    public class Unhook {
        public java.lang.reflect.Member getHookedMethod() {
            return null;
        }

        public void unhook() {
        }
    }
}
