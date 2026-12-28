package dev.lattice.edge.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Regression test pack (Test 3 - Listener registration).
 *
 * Pure JVM XML check against app/src/main/AndroidManifest.xml:
 * - ChatNotificationListener declared with BIND_NOTIFICATION_LISTENER_SERVICE permission,
 *   exported=true, and NotificationListenerService intent filter.
 * - POST_NOTIFICATIONS permission declared.
 */
class ListenerRegistrationRegressionTest {
    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun manifestFile(): File {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("AndroidManifest.xml not found")
    }

    private fun parseManifest(): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newDocumentBuilder().parse(manifestFile()).documentElement
    }

    @Test
    fun notification_listener_service_is_declared_with_permission_and_intent_filter() {
        val root = parseManifest()
        val services = root.getElementsByTagName("service")
        var listener: Element? = null
        for (i in 0 until services.length) {
            val el = services.item(i) as? Element ?: continue
            val name = el.getAttributeNS(androidNs, "name")
            if (name == ".notify.ChatNotificationListener" ||
                name == "dev.lattice.edge.notify.ChatNotificationListener"
            ) {
                listener = el
                break
            }
        }
        assertNotNull("Expected ChatNotificationListener service declared in AndroidManifest.xml", listener)
        val el = listener!!
        assertEquals(
            "ChatNotificationListener must be exported for system binding",
            "true",
            el.getAttributeNS(androidNs, "exported"),
        )
        assertEquals(
            "ChatNotificationListener must require BIND_NOTIFICATION_LISTENER_SERVICE",
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            el.getAttributeNS(androidNs, "permission"),
        )
        val actions = el.getElementsByTagName("action")
        var hasListenerAction = false
        for (i in 0 until actions.length) {
            val action = actions.item(i) as? Element ?: continue
            if (action.getAttributeNS(androidNs, "name") == "android.service.notification.NotificationListenerService") {
                hasListenerAction = true
                break
            }
        }
        assertTrue(
            "ChatNotificationListener intent-filter must declare android.service.notification.NotificationListenerService",
            hasListenerAction,
        )
    }

    @Test
    fun post_notifications_permission_is_declared() {
        val root = parseManifest()
        val perms = root.getElementsByTagName("uses-permission")
        var declared = false
        for (i in 0 until perms.length) {
            val el = perms.item(i) as? Element ?: continue
            if (el.getAttributeNS(androidNs, "name") == "android.permission.POST_NOTIFICATIONS") {
                declared = true
                break
            }
        }
        assertTrue(
            "Expected android.permission.POST_NOTIFICATIONS permission in AndroidManifest.xml",
            declared,
        )
    }
}
