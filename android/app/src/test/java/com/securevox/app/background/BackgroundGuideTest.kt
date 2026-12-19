package com.securevox.app.background

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundGuideTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `an OEM screen is an explicit intent carrying its extras`() {
        val spec = OemBackground.oemBatteryScreens(OemFamily.XIAOMI, app.packageName, "SecureVox").single()
        val intent = BackgroundGuide.toIntent(app, spec)
        assertEquals(ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"), intent.component)
        assertEquals(app.packageName, intent.getStringExtra("package_name"))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `a missing screen is reported, not thrown, and app info is opened for this package`() {
        shadowOf(app).checkActivities(true)
        val appInfo = BackgroundGuide.toIntent(app, OemBackground.appInfo)
        shadowOf(app.packageManager).addResolveInfoForIntent(appInfo, ResolveInfo().apply {
            activityInfo = ActivityInfo().apply { packageName = "com.android.settings"; name = "AppInfo" }
        })

        val miui = OemBackground.autostartScreens(OemFamily.XIAOMI).first()
        assertFalse(BackgroundGuide.launch(app, miui))

        val opened = OemBackground.openAutostart(OemFamily.XIAOMI) { BackgroundGuide.launch(app, it) }
        assertEquals(Opened.APP_INFO, opened)
        val started = shadowOf(app).nextStartedActivity
        assertEquals("android.settings.APPLICATION_DETAILS_SETTINGS", started.action)
        assertEquals("package:${app.packageName}", started.dataString)
    }

    @Test
    fun `the restricted battery permission is not declared`() {
        // Play allows REQUEST_IGNORE_BATTERY_OPTIMIZATIONS only for its listed use cases; this app opens settings instead.
        val manifest = File(System.getProperty("securevox.projectDir"), "src/main/AndroidManifest.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        val perms = doc.getElementsByTagName("uses-permission")
        val names = (0 until perms.length).map { perms.item(it).attributes.getNamedItem("android:name").nodeValue }
        assertNull(names.firstOrNull { it.endsWith("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS") })
    }

    @Test
    fun `every maker has its own steps text`() {
        for (f in OemFamily.values()) assertTrue(f.name, app.getString(f.stepsRes).isNotBlank())
        assertEquals(OemFamily.values().size, OemFamily.values().map { it.stepsRes }.toSet().size)
    }
}
