package net.wzmn.wrappli.lite

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import java.security.MessageDigest

/**
 * Calls into the manager's `ShellLinkProvider` on API 21+, after checking the manager's package
 * and signing certificate against `wrapp.json`. Blocking: call from a worker thread.
 * Returns null when the app runs standalone (e.g., exported via "Save APK for Android 5" to a
 * device without Wrappli Manager).
 */
class LiteLink(private val context: Context, private val managerPackage: String?, private val managerCertSha256: String?) {

    fun call(method: String, extras: Bundle = Bundle()): Bundle? {
        val manager = managerPackage ?: return null
        val cert = hexToBytes(managerCertSha256 ?: return null) ?: return null
        val pm = context.packageManager
        val authority = "$manager.link"
        return try {
            val provider = pm.resolveContentProvider(authority, 0) ?: return null
            if (provider.packageName != manager) return null
            if (!hasCert(pm, manager, cert)) return null
            context.contentResolver.call(Uri.parse("content://$authority"), method, null, extras)
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun hasCert(pm: PackageManager, pkg: String, sha256: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT >= 28) {
            return pm.hasSigningCertificate(pkg, sha256, PackageManager.CERT_INPUT_SHA256)
        }
        val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
        val md = MessageDigest.getInstance("SHA-256")
        return info.signatures?.any { md.digest(it.toByteArray()).contentEquals(sha256) } == true
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        return try {
            ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        } catch (_: NumberFormatException) {
            null
        }
    }
}
