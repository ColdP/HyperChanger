package dev.paanimprobe.compat;

/** 保留旧入口接口形状，让既有 Hook 类不需要改写。 */
public interface IXposedHookLoadPackage {
    void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp);
}
