package dev.tgclient.notifications

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundConnectionTest {
    @Test
    fun notificationPermissionIsRequiredFromAndroid13() {
        assertFalse(requiresNotificationPermission(31))
        assertFalse(requiresNotificationPermission(32))
        assertTrue(requiresNotificationPermission(33))
        assertTrue(requiresNotificationPermission(36))
    }
}
