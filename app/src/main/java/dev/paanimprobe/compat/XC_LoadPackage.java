package dev.paanimprobe.compat;

/** 兼容旧 API 的加载回调参数：包名 + 目标进程 classloader。 */
public final class XC_LoadPackage {

    private XC_LoadPackage() {
    }

    public static final class LoadPackageParam {
        public String packageName;
        public ClassLoader classLoader;
        public boolean isFirstApplication = true;
        public String processName;

        public LoadPackageParam(String packageName, ClassLoader classLoader) {
            this.packageName = packageName;
            this.classLoader = classLoader;
            this.processName = packageName;
        }
    }
}
