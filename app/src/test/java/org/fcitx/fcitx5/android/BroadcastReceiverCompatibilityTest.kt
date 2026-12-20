/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import androidx.core.content.ContextCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Use the merged manifest and real AndroidX registration, without startup shadows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 31, 33, 35], application = Application::class)
class BroadcastReceiverCompatibilityTest {
    @Test fun privateReceiverPermissionIsDeclaredAndRequested() {
        val context = RuntimeEnvironment.getApplication()
        val permission = "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        val info = context.packageManager.getPermissionInfo(permission, 0)
        assertEquals(PermissionInfo.PROTECTION_SIGNATURE, info.protectionLevel)
        val requested = context.packageManager.getPackageInfo(
            context.packageName, PackageManager.GET_PERMISSIONS
        ).requestedPermissions.orEmpty()
        assertTrue(permission in requested)
    }

    @Test fun notExportedReceiverCanRegisterOnSupportedAndroidVersions() {
        val context = RuntimeEnvironment.getApplication()
        // Robolectric does not automatically grant install-time signature permissions.
        // Check the real manifest before simulating that grant, so removal still fails.
        privateReceiverPermissionIsDeclaredAndRequested()
        shadowOf(context).grantPermissions(
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = Unit
        }
        // The same compatibility path is used by Application startup and automatic user sync.
        ContextCompat.registerReceiver(context, receiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        context.unregisterReceiver(receiver)
    }
}
