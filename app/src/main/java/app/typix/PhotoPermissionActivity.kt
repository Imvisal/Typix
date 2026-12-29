package app.typix

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/** Invisible activity that shows the system "Allow photo access?" prompt for the optional screenshot suggestion. */
class PhotoPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ShotWatcher.hasPermission(this)) { finish(); return }
        requestPermissions(arrayOf(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (!ok) Prefs.setBool(this, "shotchip", false)
        Toast.makeText(this, if (ok) "Screenshot suggestion is on" else "Photo access is needed for screenshot suggestion", Toast.LENGTH_LONG).show()
        finish()
    }
}
