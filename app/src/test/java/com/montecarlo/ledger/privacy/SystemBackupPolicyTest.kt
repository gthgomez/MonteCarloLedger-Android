package com.montecarlo.ledger.privacy

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SystemBackupPolicyTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val xml = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()

    @Test
    fun systemBackupAndDeviceTransferExcludeLedgerAndSettings() {
        val app = xml.parse(File(main, "AndroidManifest.xml")).getElementsByTagName("application").item(0) as Element
        val android = "http://schemas.android.com/apk/res/android"
        assertEquals("false", app.getAttributeNS(android, "allowBackup"))
        assertEquals("false", app.getAttributeNS(android, "fullBackupContent"))
        assertEquals("@xml/backup_rules", app.getAttributeNS(android, "dataExtractionRules"))

        val rules = xml.parse(File(main, "res/xml/backup_rules.xml"))
        val privateDomains = setOf(
            "root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref",
        )
        for (mode in listOf("cloud-backup", "device-transfer")) {
            val sections = rules.getElementsByTagName(mode)
            assertEquals(mode, 1, sections.length)
            val section = sections.item(0) as Element
            assertEquals(mode, 0, section.getElementsByTagName("include").length)
            val excludes = section.getElementsByTagName("exclude")
            val blocked = (0 until excludes.length).map { i ->
                val rule = excludes.item(i) as Element
                assertEquals(mode, ".", rule.getAttribute("path"))
                rule.getAttribute("domain")
            }
            assertEquals(mode, privateDomains, blocked.toSet())
        }
    }
}
