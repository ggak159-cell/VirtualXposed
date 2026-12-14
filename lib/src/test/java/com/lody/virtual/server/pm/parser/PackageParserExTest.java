package com.lody.virtual.server.pm.parser;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.os.Parcel;

import com.lody.virtual.server.pm.PackageSetting;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.StringReader;
import java.util.ArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public class PackageParserExTest {

    @Test
    public void parseManifestXmlExtractsLauncherFiltersAliasAndMetadata() throws Exception {
        VPackage pkg = new VPackage();
        pkg.packageName = "com.example.cloned";
        pkg.activities = new ArrayList<>();
        pkg.receivers = new ArrayList<>();
        pkg.services = new ArrayList<>();
        pkg.providers = new ArrayList<>();
        pkg.requestedPermissions = new ArrayList<>();
        pkg.protectedBroadcasts = new ArrayList<>();

        ActivityInfo mainInfo = new ActivityInfo();
        mainInfo.packageName = pkg.packageName;
        mainInfo.name = "com.example.cloned.MainActivity";
        pkg.activities.add(new VPackage.ActivityComponent(mainInfo));

        ActivityInfo aliasInfo = new ActivityInfo();
        aliasInfo.packageName = pkg.packageName;
        aliasInfo.name = "com.example.cloned.LauncherAlias";
        pkg.activities.add(new VPackage.ActivityComponent(aliasInfo));

        ActivityInfo recvInfo = new ActivityInfo();
        recvInfo.packageName = pkg.packageName;
        recvInfo.name = "com.example.cloned.BootReceiver";
        pkg.receivers.add(new VPackage.ActivityComponent(recvInfo));

        ServiceInfo svcInfo = new ServiceInfo();
        svcInfo.packageName = pkg.packageName;
        svcInfo.name = "com.example.cloned.SyncService";
        pkg.services.add(new VPackage.ServiceComponent(svcInfo));

        ProviderInfo provInfo = new ProviderInfo();
        provInfo.packageName = pkg.packageName;
        provInfo.name = "com.example.cloned.DataProvider";
        pkg.providers.add(new VPackage.ProviderComponent(provInfo));

        String manifest = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
                + "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" "
                + "package=\"com.example.cloned\">\n"
                + "  <application>\n"
                + "    <meta-data android:name=\"xposedmodule\" android:value=\"true\" />\n"
                + "    <activity android:name=\".MainActivity\">\n"
                + "      <intent-filter>\n"
                + "        <action android:name=\"android.intent.action.MAIN\" />\n"
                + "        <category android:name=\"android.intent.category.LAUNCHER\" />\n"
                + "      </intent-filter>\n"
                + "      <intent-filter>\n"
                + "        <action android:name=\"android.intent.action.VIEW\" />\n"
                + "        <category android:name=\"android.intent.category.DEFAULT\" />\n"
                + "        <data android:scheme=\"https\" android:host=\"example.com\" android:pathPrefix=\"/app\" />\n"
                + "      </intent-filter>\n"
                + "    </activity>\n"
                + "    <activity-alias android:name=\".LauncherAlias\" android:targetActivity=\".MainActivity\">\n"
                + "      <intent-filter>\n"
                + "        <action android:name=\"android.intent.action.MAIN\" />\n"
                + "        <category android:name=\"android.intent.category.INFO\" />\n"
                + "      </intent-filter>\n"
                + "    </activity-alias>\n"
                + "    <receiver android:name=\".BootReceiver\">\n"
                + "      <intent-filter>\n"
                + "        <action android:name=\"android.intent.action.BOOT_COMPLETED\" />\n"
                + "      </intent-filter>\n"
                + "    </receiver>\n"
                + "    <service android:name=\".SyncService\">\n"
                + "      <intent-filter>\n"
                + "        <action android:name=\"com.example.cloned.SYNC\" />\n"
                + "      </intent-filter>\n"
                + "    </service>\n"
                + "  </application>\n"
                + "</manifest>\n";

        XmlPullParserFactory factory = XmlPullParserFactory.newInstance();
        factory.setNamespaceAware(true);
        XmlPullParser parser = factory.newPullParser();
        parser.setInput(new StringReader(manifest));

        PackageParserEx.parseManifestXml(pkg, parser);

        assertNotNull(pkg.mAppMetaData);
        assertEquals("true", pkg.mAppMetaData.getString("xposedmodule"));

        VPackage.ActivityComponent mainComp = pkg.activities.get(0);
        assertEquals(2, mainComp.intents.size());
        assertTrue(mainComp.intents.get(0).filter.hasAction(Intent.ACTION_MAIN));
        assertTrue(mainComp.intents.get(0).filter.hasCategory(Intent.CATEGORY_LAUNCHER));
        assertFalse(mainComp.intents.get(0).hasDefault);
        assertTrue(mainComp.intents.get(1).hasDefault);
        assertTrue(mainComp.intents.get(1).filter.hasDataScheme("https"));

        VPackage.ActivityComponent aliasComp = pkg.activities.get(1);
        assertEquals("com.example.cloned.MainActivity", aliasComp.info.targetActivity);
        assertEquals(1, aliasComp.intents.size());
        assertTrue(aliasComp.intents.get(0).filter.hasCategory(Intent.CATEGORY_INFO));

        assertEquals(1, pkg.receivers.get(0).intents.size());
        assertTrue(pkg.receivers.get(0).intents.get(0).filter.hasAction(Intent.ACTION_BOOT_COMPLETED));

        assertEquals(1, pkg.services.get(0).intents.size());
        assertTrue(pkg.services.get(0).intents.get(0).filter.hasAction("com.example.cloned.SYNC"));
    }

    @Test
    public void packageSettingPersistsTimestampsAndHandlesNullCacheSafely() {
        PackageSetting setting = new PackageSetting();
        setting.packageName = "com.example.missing.from.cache";
        setting.apkPath = "/data/user/0/io.virtualapp/app.apk";
        setting.libPath = "/data/user/0/io.virtualapp/lib";
        setting.appId = 10042;
        setting.dependSystem = false;
        setting.firstInstallTime = 1700000001000L;
        setting.lastUpdateTime = 1700000099000L;
        setting.setInstalled(0, true);

        // Must not throw NPE when PackageCacheManager has no entry yet
        assertNotNull(setting.getAppInfo());
        assertEquals(setting.packageName, setting.getAppInfo().packageName);

        Parcel parcel = Parcel.obtain();
        try {
            setting.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            PackageSetting restored = PackageSetting.CREATOR.createFromParcel(parcel);
            assertEquals(setting.packageName, restored.packageName);
            assertEquals(1700000001000L, restored.firstInstallTime);
            assertEquals(1700000099000L, restored.lastUpdateTime);
            assertTrue(restored.isInstalled(0));
        } finally {
            parcel.recycle();
        }
    }
}
