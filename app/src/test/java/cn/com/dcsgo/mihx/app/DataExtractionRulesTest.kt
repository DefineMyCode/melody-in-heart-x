package cn.com.dcsgo.mihx.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class DataExtractionRulesTest {
    @Test
    fun `emotion failures are excluded from cloud backup and device transfer`() {
        val rules = listOf(
            "src/main/res/xml/data_extraction_rules.xml",
            "app/src/main/res/xml/data_extraction_rules.xml",
        ).map(::File).first { it.exists() }
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(rules)

        listOf("cloud-backup", "device-transfer").forEach { sectionName ->
            val section = document.documentElement.getElementsByTagName(sectionName).item(0) as Element
            val excludes = section.getElementsByTagName("exclude")
            val excluded = (0 until excludes.length).any { index ->
                val exclude = excludes.item(index) as Element
                exclude.getAttribute("domain") == "file" &&
                    exclude.getAttribute("path") == "datastore/emotion_failures.preferences_pb"
            }
            assertTrue("emotion_failures must be excluded from $sectionName", excluded)
        }
    }
}
