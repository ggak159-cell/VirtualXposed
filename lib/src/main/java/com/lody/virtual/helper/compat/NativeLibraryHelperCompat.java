package com.lody.virtual.helper.compat;

import android.annotation.TargetApi;
import android.os.Build;

import com.lody.virtual.helper.utils.Reflect;
import com.lody.virtual.helper.utils.VLog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import mirror.com.android.internal.content.NativeLibraryHelper;
import mirror.dalvik.system.VMRuntime;

public class NativeLibraryHelperCompat {

	private static String TAG = NativeLibraryHelperCompat.class.getSimpleName();

	public static int copyNativeBinaries(File apkFile, File sharedLibraryDir) {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
			return copyNativeBinariesAfterL(apkFile, sharedLibraryDir);
		} else {
			return copyNativeBinariesBeforeL(apkFile, sharedLibraryDir);
		}
	}

	private static int copyNativeBinariesBeforeL(File apkFile, File sharedLibraryDir) {
		try {
			return Reflect.on(NativeLibraryHelper.TYPE).call("copyNativeBinariesIfNeededLI", apkFile, sharedLibraryDir)
					.get();
		} catch (Throwable e) {
			e.printStackTrace();
		}
		return copyNativeBinariesWithZip(apkFile, sharedLibraryDir, Build.CPU_ABI);
	}

	@TargetApi(Build.VERSION_CODES.LOLLIPOP)
	private static int copyNativeBinariesAfterL(File apkFile, File sharedLibraryDir) {
		Set<String> abiSet = getABIsFromApk(apkFile.getAbsolutePath());
		if (abiSet == null || abiSet.isEmpty()) {
			return 0;
		}
		boolean is64Bit = true;
		try {
			if (VMRuntime.getRuntime != null && VMRuntime.is64Bit != null) {
				Object runtime = VMRuntime.getRuntime.call();
				Boolean res = runtime != null ? VMRuntime.is64Bit.call(runtime) : null;
				if (res != null) {
					is64Bit = res;
				}
			} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
				is64Bit = android.os.Process.is64Bit();
			}
		} catch (Throwable ignored) {
		}

		String selectedAbi = selectBestAbi(abiSet, is64Bit);
		if (selectedAbi == null) {
			VLog.e(TAG, "Not match any abi [%s].", apkFile.getPath());
			return -1;
		}

		try {
			if (NativeLibraryHelper.Handle.create != null
					&& NativeLibraryHelper.findSupportedAbi != null
					&& NativeLibraryHelper.copyNativeBinaries != null) {
				Object handle = NativeLibraryHelper.Handle.create.call(apkFile);
				if (handle != null) {
					String abi = null;
					if (is64Bit && isVM64(abiSet)) {
						if (Build.SUPPORTED_64_BIT_ABIS.length > 0) {
							Integer abiIndex = NativeLibraryHelper.findSupportedAbi.call(handle, Build.SUPPORTED_64_BIT_ABIS);
							if (abiIndex != null && abiIndex >= 0) {
								abi = Build.SUPPORTED_64_BIT_ABIS[abiIndex];
							}
						}
					} else {
						if (Build.SUPPORTED_32_BIT_ABIS.length > 0) {
							Integer abiIndex = NativeLibraryHelper.findSupportedAbi.call(handle, Build.SUPPORTED_32_BIT_ABIS);
							if (abiIndex != null && abiIndex >= 0) {
								abi = Build.SUPPORTED_32_BIT_ABIS[abiIndex];
							}
						}
					}
					if (abi != null) {
						Integer res = NativeLibraryHelper.copyNativeBinaries.call(handle, sharedLibraryDir, abi);
						if (res != null && res >= 0) {
							return res;
						}
					}
				}
			}
		} catch (Throwable e) {
			VLog.d(TAG, "copyNativeBinaries fallback to ZipFile: %s", e.getLocalizedMessage());
		}

		return copyNativeBinariesWithZip(apkFile, sharedLibraryDir, selectedAbi);
	}

	@TargetApi(Build.VERSION_CODES.LOLLIPOP)
	private static String selectBestAbi(Set<String> abiSet, boolean is64Bit) {
		String[] candidates = (is64Bit && isVM64(abiSet))
				? Build.SUPPORTED_64_BIT_ABIS
				: Build.SUPPORTED_32_BIT_ABIS;
		for (String candidate : candidates) {
			if (abiSet.contains(candidate)) {
				return candidate;
			}
		}
		for (String candidate : Build.SUPPORTED_ABIS) {
			if (abiSet.contains(candidate)) {
				return candidate;
			}
		}
		return null;
	}

	private static int copyNativeBinariesWithZip(File apkFile, File sharedLibraryDir, String abi) {
		if (apkFile == null || sharedLibraryDir == null || abi == null) {
			return -1;
		}
		if (!sharedLibraryDir.exists() && !sharedLibraryDir.mkdirs()) {
			return -1;
		}
		String prefix = "lib/" + abi + "/";
		ZipFile zipFile = null;
		try {
			zipFile = new ZipFile(apkFile);
			Enumeration<? extends ZipEntry> entries = zipFile.entries();
			byte[] buffer = new byte[8192];
			while (entries.hasMoreElements()) {
				ZipEntry entry = entries.nextElement();
				String name = entry.getName();
				if (entry.isDirectory() || name.contains("../") || !name.startsWith(prefix) || !name.endsWith(".so")) {
					continue;
				}
				String fileName = name.substring(prefix.length());
				if (fileName.contains("/")) {
					continue;
				}
				File outFile = new File(sharedLibraryDir, fileName);
				try (InputStream is = zipFile.getInputStream(entry);
					 FileOutputStream fos = new FileOutputStream(outFile)) {
					int read;
					while ((read = is.read(buffer)) != -1) {
						fos.write(buffer, 0, read);
					}
				}
				outFile.setReadable(true, false);
				outFile.setExecutable(true, false);
			}
			return 0;
		} catch (Throwable e) {
			e.printStackTrace();
			return -1;
		} finally {
			if (zipFile != null) {
				try {
					zipFile.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	@TargetApi(Build.VERSION_CODES.LOLLIPOP)
	private static boolean isVM64(Set<String> supportedABIs) {
		if (Build.SUPPORTED_64_BIT_ABIS.length == 0) {
			return false;
		}

		if (supportedABIs == null || supportedABIs.isEmpty()) {
			return true;
		}

		for (String supportedAbi : supportedABIs) {
			if ("arm64-v8a".endsWith(supportedAbi) || "x86_64".equals(supportedAbi) || "mips64".equals(supportedAbi)) {
				return true;
			}
		}

		return false;
	}

	private static Set<String> getABIsFromApk(String apk) {
		ZipFile apkFile = null;
		try {
			apkFile = new ZipFile(apk);
			Enumeration<? extends ZipEntry> entries = apkFile.entries();
			Set<String> supportedABIs = new HashSet<String>();
			while (entries.hasMoreElements()) {
				ZipEntry entry = entries.nextElement();
				String name = entry.getName();
				if (name.contains("../")) {
					continue;
				}
				if (name.startsWith("lib/") && !entry.isDirectory() && name.endsWith(".so")) {
					String supportedAbi = name.substring(name.indexOf("/") + 1, name.lastIndexOf("/"));
					supportedABIs.add(supportedAbi);
				}
			}
			return supportedABIs;
		} catch (Exception e) {
			e.printStackTrace();
		} finally {
			if (apkFile != null) {
				try {
					apkFile.close();
				} catch (Throwable ignored) {
				}
			}
		}

		return null;
	}

}
