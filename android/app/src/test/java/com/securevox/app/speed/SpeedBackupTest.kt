package com.securevox.app.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * What describes the phone (speed result, the "card dismissed" answer, speed choices, the crash guard) must not be restored onto
 * another phone by Auto Backup or a device transfer: a dismissed card plus a missing result used to mean Background forever.
 */
class SpeedBackupTest {
    private fun xml(name: String): File = listOf(File("src/main/res/xml/$name"), File("app/src/main/res/xml/$name")).first { it.isFile }

    private fun excludes(file: File, section: String?): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = doc.documentElement
        val scope = if (section == null) root else root.getElementsByTagName(section).item(0) as org.w3c.dom.Element
        val nodes = scope.getElementsByTagName("exclude")
        return (0 until nodes.length).map { (nodes.item(it) as org.w3c.dom.Element) }
            .filter { it.getAttribute("domain") == "sharedpref" }.map { it.getAttribute("path") }.toSet()
    }

    private val mustExclude = setOf("${SpeedFiles.SPEED}.xml", "${SpeedFiles.PROBE}.xml")

    @Test
    fun theSpeedFilesAreNamedOnce() {
        assertEquals("securevox_speed", SpeedFiles.SPEED)
        assertEquals("securevox_probe", SpeedFiles.PROBE)
    }

    @Test
    fun androidElevenAndOlderBackupExcludesThem() {
        assertTrue(excludes(xml("backup_rules.xml"), null).containsAll(mustExclude))
    }

    @Test
    fun androidTwelveCloudBackupAndDeviceTransferExcludeThem() {
        val f = xml("data_extraction_rules.xml")
        assertTrue(excludes(f, "cloud-backup").containsAll(mustExclude))
        assertTrue(excludes(f, "device-transfer").containsAll(mustExclude))
    }

    @Test
    fun theLedgerExclusionIsKept() {
        assertTrue("funnel_local.xml" in excludes(xml("backup_rules.xml"), null))
    }
}
