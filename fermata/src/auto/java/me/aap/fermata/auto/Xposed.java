package me.aap.fermata.auto;

import static de.robv.android.xposed.XposedBridge.log;
import static de.robv.android.xposed.XposedHelpers.findAndHookMethod;
import static me.aap.fermata.BuildConfig.APPLICATION_ID;

import android.content.pm.InstallSourceInfo;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * @author Andrey Pavlenko
 */
public class Xposed implements IXposedHookLoadPackage {
	private static final String AA_PKG = "com.google.android.projection.gearhead";
	private static final String GPLAY_PKG = "com.android.vending";
	private static final String PKG_MGR_CLASS = "android.content.pm.IPackageManager.Stub.Proxy";

	@Override
	public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
		var pkgName = lpparam.packageName;
		if (!AA_PKG.equals(pkgName) && !APPLICATION_ID.equals(pkgName)) return;

		log("[Fermata] Hooking into package " + pkgName);

		if (VERSION.SDK_INT >= VERSION_CODES.R) {
			findAndHookMethod(InstallSourceInfo.class, "getInitiatingPackageName",
					new XC_MethodHook() {
						@Override
						protected void afterHookedMethod(MethodHookParam param) {
							param.setResult(GPLAY_PKG);
						}
					});
		} else {
			findAndHookMethod(PKG_MGR_CLASS, lpparam.classLoader, "getInstallerPackageName",
					String.class, new XC_MethodHook() {
						@Override
						protected void afterHookedMethod(MethodHookParam param) {
							param.setResult(GPLAY_PKG);
						}
					});
		}
	}
}
