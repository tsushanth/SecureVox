package com.securevox.app.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OemBackgroundTest {

    @Test
    fun `Redmi and POCO phones count as Xiaomi, by maker or by brand`() {
        assertEquals(OemFamily.XIAOMI, OemBackground.family("Xiaomi", "Redmi"))
        assertEquals(OemFamily.XIAOMI, OemBackground.family("Xiaomi", "POCO"))
        assertEquals(OemFamily.XIAOMI, OemBackground.family("XIAOMI", "xiaomi"))
        // Some Redmi builds report the brand as maker too.
        assertEquals(OemFamily.XIAOMI, OemBackground.family("Redmi", "Redmi"))
        assertEquals(OemFamily.XIAOMI, OemBackground.family(null, "poco"))
    }

    @Test
    fun `other makers that stop background apps are recognised`() {
        assertEquals(OemFamily.HUAWEI, OemBackground.family("HUAWEI", "HUAWEI"))
        assertEquals(OemFamily.HUAWEI, OemBackground.family("HONOR", "HONOR"))
        assertEquals(OemFamily.OPPO, OemBackground.family("OPPO", "OPPO"))
        assertEquals(OemFamily.OPPO, OemBackground.family("realme", "realme"))
        assertEquals(OemFamily.OPPO, OemBackground.family("OnePlus", "OnePlus"))
        assertEquals(OemFamily.VIVO, OemBackground.family("vivo", "iQOO"))
        assertEquals(OemFamily.SAMSUNG, OemBackground.family("samsung", "samsung"))
    }

    @Test
    fun `stock Android phones are not nagged`() {
        assertEquals(OemFamily.OTHER, OemBackground.family("Google", "google"))
        assertEquals(OemFamily.OTHER, OemBackground.family("motorola", "motorola"))
        assertEquals(OemFamily.OTHER, OemBackground.family(null, null))
        assertEquals(OemFamily.OTHER, OemBackground.family("", ""))
        assertFalse(OemBackground.shouldPrompt(OemFamily.OTHER, ignoringBatteryOptimizations = false, alreadyPrompted = false))
    }

    @Test
    fun `the prompt shows once, only while the app is still battery-optimized`() {
        assertTrue(OemBackground.shouldPrompt(OemFamily.XIAOMI, ignoringBatteryOptimizations = false, alreadyPrompted = false))
        assertFalse(OemBackground.shouldPrompt(OemFamily.XIAOMI, ignoringBatteryOptimizations = false, alreadyPrompted = true))
        assertFalse(OemBackground.shouldPrompt(OemFamily.XIAOMI, ignoringBatteryOptimizations = true, alreadyPrompted = false))
        for (f in listOf(OemFamily.HUAWEI, OemFamily.OPPO, OemFamily.VIVO, OemFamily.SAMSUNG)) {
            assertTrue(f.name, OemBackground.shouldPrompt(f, ignoringBatteryOptimizations = false, alreadyPrompted = false))
        }
    }

    @Test
    fun `Xiaomi opens MIUI Autostart, then app info when that screen is missing`() {
        val tried = mutableListOf<IntentSpec>()
        val opened = OemBackground.openAutostart(OemFamily.XIAOMI) { tried += it; it == OemBackground.appInfo }
        assertEquals(Opened.APP_INFO, opened)
        assertEquals("com.miui.permcenter.autostart.AutoStartManagementActivity", tried.first().cls)
        assertEquals(OemBackground.appInfo, tried.last())
    }

    @Test
    fun `Xiaomi battery opens the per-app battery saver with this app named`() {
        var first: IntentSpec? = null
        val opened = OemBackground.openBattery(OemFamily.XIAOMI, "com.securevox.app", "SecureVox") { first = first ?: it; true }
        assertEquals(Opened.OEM_SCREEN, opened)
        assertEquals("com.miui.powerkeeper", first!!.pkg)
        assertEquals("com.securevox.app", first!!.stringExtras["package_name"])
        assertEquals("SecureVox", first!!.stringExtras["package_label"])
    }

    @Test
    fun `battery falls back to app info, then Android's battery list, then Settings, then reports nothing opened`() {
        val tried = mutableListOf<IntentSpec>()
        assertEquals(Opened.NONE, OemBackground.openBattery(OemFamily.SAMSUNG, "p", "SecureVox") { tried += it; false })
        assertEquals(
            listOf(OemBackground.appInfo, OemBackground.androidBatteryList, OemBackground.settings),
            tried.takeLast(3)
        )
        assertEquals(Opened.ANDROID_BATTERY_LIST,
            OemBackground.openBattery(OemFamily.OTHER, "p", "SecureVox") { it == OemBackground.androidBatteryList })
        assertEquals(Opened.SETTINGS,
            OemBackground.openAutostart(OemFamily.HUAWEI) { it == OemBackground.settings })
    }

    @Test
    fun `every maker with an Autostart switch has at least one screen to try, and the rest go straight to fallbacks`() {
        for (f in OemFamily.values()) {
            assertEquals(f.name, f.hasAutostart, OemBackground.autostartScreens(f).isNotEmpty())
            OemBackground.autostartScreens(f).forEach { assertTrue(it.pkg != null && it.cls != null) }
        }
    }

    @Test
    fun `the app info fallback is about this app and the battery list needs no permission`() {
        assertTrue(OemBackground.appInfo.forThisApp)
        assertEquals("android.settings.APPLICATION_DETAILS_SETTINGS", OemBackground.appInfo.action)
        // ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS (the list), not ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (needs the
        // restricted permission, which this app does not declare).
        assertEquals("android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS", OemBackground.androidBatteryList.action)
    }
}
