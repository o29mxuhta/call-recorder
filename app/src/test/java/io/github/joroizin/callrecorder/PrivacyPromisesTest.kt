package io.github.joroizin.callrecorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The README makes promises about what this app can and cannot do. They rest on a few lines of
 * the manifest and of the accessibility service's configuration, and one added line breaks them
 * without any code looking different. These tests fail when those lines change.
 *
 * A failure here is not a bug to fix by editing the expected values. It means the change alters
 * what the app is allowed to do, which the maintainer has to decide on. If it is wanted, update
 * the expected values together with the Privacy section of the README and the changelog.
 */
class PrivacyPromisesTest {

    private val manifest = parse("src/main/AndroidManifest.xml")
    private val accessibility = parse("src/main/res/xml/accessibility_service.xml")

    private val permissions: List<String> = manifest.children("uses-permission").map { it.android("name") }

    @Test
    fun `the fork does not permit cleartext network traffic`() {
        val application = manifest.children("application").single()
        assertEquals("false", application.android("usesCleartextTraffic"))
    }

    @Test
    fun `the app cannot see which other apps are installed`() {
        assertFalse(
            "Use a fixed <queries> list in the manifest; lint rejects QUERY_ALL_PACKAGES as well.",
            "android.permission.QUERY_ALL_PACKAGES" in permissions,
        )
    }

    @Test
    fun `the app asks for exactly the permissions the README explains`() {
        val expected = listOf(
            "android.permission.INTERNET",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.RECORD_AUDIO",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.WAKE_LOCK",
            "android.permission.READ_PHONE_STATE",
            "android.permission.READ_CALL_LOG",
            "android.permission.READ_CONTACTS",
            "moe.shizuku.manager.permission.API_V23",
            "android.permission.MANAGE_ONGOING_CALLS",
        )
        assertEquals(
            "The permissions in AndroidManifest.xml changed. See the comment at the top of this test.",
            expected.sorted(),
            permissions.sorted(),
        )
    }

    @Test
    fun `the service that learns who an app's call is with is off until the user turns it on`() {
        val service = manifest.children("application").single().children("service")
            .single { it.android("name") == ".service.AppCallService" }
        assertEquals(
            "The README promises that Android cannot connect to it while the setting is off.",
            "false",
            service.android("enabled"),
        )
        assertEquals(
            "Only the system may connect to it.",
            "android.permission.BIND_INCALL_SERVICE",
            service.android("permission"),
        )
        val callScreen = service.children("meta-data").single { it.android("name") == "android.telecom.IN_CALL_SERVICE_UI" }
        assertEquals("It must never take the place of the phone's call screen.", "false", callScreen.android("value"))
    }

    @Test
    fun `the accessibility service gets window-state events only`() {
        assertEquals(
            "The README promises that the service only learns which app is in the foreground.",
            "typeWindowStateChanged",
            accessibility.android("accessibilityEventTypes"),
        )
    }

    @Test
    fun `the accessibility service cannot read the screen`() {
        assertEquals("false", accessibility.android("canRetrieveWindowContent"))
    }

    @Test
    fun `the accessibility service asks for no further capabilities`() {
        // Gestures, key events, screenshots and the like are each one more attribute here.
        val expected = listOf(
            "accessibilityEventTypes",
            "accessibilityFeedbackType",
            "canRetrieveWindowContent",
            "description",
            "settingsActivity",
            "summary",
        )
        val attributes = accessibility.attributes
        val actual = (0 until attributes.length).map { attributes.item(it) }
            .filter { it.namespaceURI == ANDROID }
            .map { it.localName }
        assertEquals(
            "accessibility_service.xml changed. See the comment at the top of this test.",
            expected,
            actual.sorted(),
        )
    }

    @Test
    fun `recordings are kept out of backups`() {
        val application = manifest.children("application").single()
        assertEquals("false", application.android("allowBackup"))
    }

    private fun Element.android(name: String): String = getAttributeNS(ANDROID, name)

    private fun Element.children(tag: String): List<Element> {
        val nodes = childNodes
        return (0 until nodes.length).map { nodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"

        /** Gradle runs unit tests from the module folder, an IDE may run them from the project root. */
        fun parse(path: String): Element {
            val file = listOf(File(path), File("app", path)).firstOrNull { it.isFile }
                ?: error("$path not found from ${File("").absolutePath}")
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            return factory.newDocumentBuilder().parse(file).documentElement
        }
    }
}
