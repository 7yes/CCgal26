package com.syes.mgalery

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.xmlpull.v1.XmlPullParser

/**
 * The wrapped vault keyset must never be backed up or transferred (see the vault design). The file
 * name below is hard-coded; it pairs with the :data test that pins the real preference file name
 * (VAULT_KEYS_PREFS_FILE == "veil_vault_keys") so the two cannot drift apart.
 */
@RunWith(RobolectricTestRunner::class)
class BackupRulesTest {
    private val keysFile = "veil_vault_keys.xml"

    /** Maps each section tag to the "domain:path" pairs excluded inside it. */
    private fun excludesBySection(resId: Int): Map<String, Set<String>> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val parser = context.resources.getXml(resId)
        val result = mutableMapOf<String, MutableSet<String>>()
        var section = ""
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "cloud-backup", "device-transfer", "full-backup-content" -> {
                    section = parser.name
                    result.getOrPut(section) { mutableSetOf() }
                }

                "exclude" -> result.getOrPut(section) { mutableSetOf() }
                    .add(
                        "${parser.getAttributeValue(null, "domain")}:" +
                            parser.getAttributeValue(null, "path"),
                    )
            }
        }
        return result
    }

    @Test
    fun dataExtractionRulesExcludeTheKeysetFromCloudBackupAndDeviceTransfer() {
        val rules = excludesBySection(R.xml.data_extraction_rules)
        for (section in listOf("cloud-backup", "device-transfer")) {
            assertTrue(section, rules.getValue(section).contains("sharedpref:$keysFile"))
        }
    }

    @Test
    fun backupRulesExcludeTheKeyset() {
        val rules = excludesBySection(R.xml.backup_rules)
        assertTrue(rules.getValue("full-backup-content").contains("sharedpref:$keysFile"))
    }
}
