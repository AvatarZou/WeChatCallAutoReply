package com.autoreceieve.wxreply;

import android.content.pm.ApplicationInfo;
import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * 现代 libxposed API 102 模块入口（LSPosed 2.x / Android 16+）。
 *
 * 声明方式（不再使用旧式 assets/xposed_init 与 xposed* meta-data）：
 *   META-INF/xposed/java_init.list  -> 本类全限定名
 *   META-INF/xposed/module.prop     -> minApiVersion / targetApiVersion / staticScope
 *   META-INF/xposed/scope.list      -> com.tencent.mm
 *
 * 生命周期：onModuleLoaded（模块载入进程）-> onPackageReady（微信类加载器就绪）-> 安装 Hook。
 */
public class XposedInit extends XposedModule {

    public static final String TAG = "[WxCallReply] ";
    public static final String WECHAT_PKG = "com.tencent.mm";

    private boolean installed = false;
    private String processName = "";

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        processName = param.getProcessName();
        WeChatHook.setModule(this);
        WeChatHook.log("module loaded proc=" + processName
                + " api=" + getApiVersion()
                + " framework=" + getFrameworkName() + " " + getFrameworkVersion());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        String pkg = param.getPackageName();
        String proc = processName;
        WeChatHook.log("packageReady pkg=" + pkg + " proc=" + proc
                + " first=" + param.isFirstPackage());
        if (!WECHAT_PKG.equals(pkg)) {
            return;
        }
        if (!WECHAT_PKG.equals(proc) && !proc.startsWith(WECHAT_PKG + ":")) {
            return;
        }
        if (installed) {
            return;
        }
        installed = true;
        try {
            ClassLoader cl = param.getClassLoader();
            ApplicationInfo ai = param.getApplicationInfo();
            WeChatHook.install(this, cl, ai);
        } catch (Throwable t) {
            WeChatHook.log("install failed: " + t + "\n" + Log.getStackTraceString(t));
        }
    }
}
