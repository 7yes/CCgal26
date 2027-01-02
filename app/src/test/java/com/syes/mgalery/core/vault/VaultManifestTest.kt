package com.syes.mgalery.core.vault

import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The merged manifest of the app: what the vault worker's foreground service needs. */
@RunWith(RobolectricTestRunner::class)
class VaultManifestTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `declares the foreground service permissions and the notification permission`() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )

        val requested = info.requestedPermissions.orEmpty().toSet()
        assertTrue(requested.contains("android.permission.FOREGROUND_SERVICE"))
        assertTrue(requested.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC"))
        assertTrue(requested.contains("android.permission.POST_NOTIFICATIONS"))
    }

    @Test
    fun `WorkManager's foreground service is typed dataSync`() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_SERVICES,
        )

        val service = info.services.orEmpty()
            .firstOrNull { it.name == "androidx.work.impl.foreground.SystemForegroundService" }
        assertNotNull(service)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, service!!.foregroundServiceType)
    }
}
