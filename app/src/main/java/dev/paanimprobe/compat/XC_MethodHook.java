package dev.paanimprobe.compat;

import io.github.libxposed.api.XposedInterface;

import java.lang.reflect.Member;
import java.util.List;

/**
 * 旧 Xposed API 的 MethodHookParam 等价物，桥接 libxposed 的 Chain。
 * 目的：让原有 hook 代码（param.args / getResult() / thisObject / method）不需要重写。
 */
public abstract class XC_MethodHook {

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    public static final class MethodHookParam {
        public Object[] args;
        public Object thisObject;
        public Member method;

        private final XposedInterface.Chain chain;
        private Object result;
        private boolean resultSet;

        MethodHookParam(XposedInterface.Chain chain) {
            this.chain = chain;
            List<Object> list = chain.getArgs();
            this.args = list == null ? null : list.toArray();
            this.thisObject = chain.getThisObject();
            this.method = chain.getExecutable();
        }

        public XposedInterface.Chain chain() {
            return chain;
        }

        public Object getResult() {
            return result;
        }

        public void setResult(Object value) {
            this.result = value;
            this.resultSet = true;
        }

        /** true 表示 before 里已经 setResult，不再调用原方法。 */
        public boolean isResultSet() {
            return resultSet;
        }

        void applyProceedResult(Object value) {
            if (!resultSet) result = value;
        }

        public Throwable getThrowable() {
            return null;
        }

        public boolean hasThrowable() {
            return false;
        }
    }
}
