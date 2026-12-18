package com.codepotro.borno.feature.ime.screenshot

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Transparent trampoline activity used to request the Photos
 * permission from the InputMethodService context, so the first
 * Clipboard tap can show the system popup in place instead of
 * sending the user to Settings first (feedback 2026-12-16).
 * Same pattern as VoicePermissionActivity.
 */
class PhotosPermissionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val permission = photosPermission()
        val alreadyGranted = ContextCompat.checkSelfPermission(
            this, permission
        ) == PackageManager.PERMISSION_GRANTED
        if (alreadyGranted) {
            deliver(true)
            finish()
            return
        }
        ActivityCompat.requestPermissions(
            this, arrayOf(permission), REQUEST_CODE_PHOTOS
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PHOTOS) {
            // Re-check the real state: "Select photos" partial
            // access reports READ_MEDIA_IMAGES denied, which is
            // correct here — new screenshots need "Allow all".
            val granted = ContextCompat.checkSelfPermission(
                this, photosPermission()
            ) == PackageManager.PERMISSION_GRANTED
            deliver(granted)
        }
        finish()
    }

    private fun deliver(granted: Boolean) {
        val callback = RecentScreenshotManager.permissionResultCallback
        RecentScreenshotManager.permissionResultCallback = null
        callback?.invoke(granted)
    }

    private fun photosPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    companion object {
        private const val REQUEST_CODE_PHOTOS = 9183
    }
}
