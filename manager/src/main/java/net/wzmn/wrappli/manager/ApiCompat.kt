package net.wzmn.wrappli.manager

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLConnection
import java.security.MessageDigest
import java.util.Locale

/**
 * Compatibility shims for Android 5.1+ (API 22) alongside Android 9+ (API 28) builds.
 * Every modern API path is kept intact on newer Android versions; legacy paths run only when
 * `Build.VERSION.SDK_INT` is below the API where Android added the newer method.
 */
internal object ApiCompat {
    inline fun <reified T : Any> service(context: Context): T? =
        ContextCompat.getSystemService(context, T::class.java)

    fun pendingImmutableFlag(): Int =
        if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0

    fun pendingMutableFlag(): Int =
        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0

    @Suppress("DEPRECATION")
    fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    fun hasSigningCertSha256(pm: PackageManager, pkg: String, sha256: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT >= 28) {
            return pm.hasSigningCertificate(pkg, sha256, PackageManager.CERT_INPUT_SHA256)
        }
        val info = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES) }.getOrNull() ?: return false
        val md = MessageDigest.getInstance("SHA-256")
        return info.signatures?.any { sig -> md.digest(sig.toByteArray()).contentEquals(sha256) } == true
    }

    @Suppress("DEPRECATION")
    fun ownCertSha256Hex(pm: PackageManager, pkg: String): String {
        val bytes = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners.first().toByteArray()
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures!!.first().toByteArray()
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun ensureNotificationChannel(
        ctx: Context,
        id: String,
        name: String,
        importance: Int,
        description: String? = null,
        showBadge: Boolean? = null,
    ) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = service<NotificationManager>(ctx) ?: return
        val ch = NotificationChannel(id, name, importance).apply {
            if (description != null) this.description = description
            if (showBadge != null) setShowBadge(showBadge)
        }
        nm.createNotificationChannel(ch)
    }

    @Suppress("DEPRECATION")
    fun notificationBuilder(ctx: Context, channelId: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channelId) else Notification.Builder(ctx)

    fun startForegroundServiceCompat(ctx: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent) else ctx.startService(intent)
    }

    fun startForegroundSpecialUse(service: Service, id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            service.startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            service.startForeground(id, notification)
        }
    }

    fun hasPendingJob(jobs: JobScheduler, id: Int): Boolean =
        if (Build.VERSION.SDK_INT >= 24) jobs.getPendingJob(id) != null
        else jobs.allPendingJobs.any { it.id == id }

    fun isDeviceSecure(km: KeyguardManager?): Boolean {
        if (km == null) return false
        return if (Build.VERSION.SDK_INT >= 23) km.isDeviceSecure else km.isKeyguardSecure
    }

    fun setLocale(config: Configuration, locale: Locale) {
        if (Build.VERSION.SDK_INT >= 24) config.setLocales(LocaleList(locale))
        else config.setLocale(locale)
    }

    @Suppress("DEPRECATION")
    fun primaryLocale(config: Configuration): Locale =
        if (Build.VERSION.SDK_INT >= 24) config.locales[0] else (config.locale ?: Locale.getDefault())

    fun systemLanguages(): List<String> =
        if (Build.VERSION.SDK_INT >= 24) {
            LocaleList.getDefault().let { l -> (0 until l.size()).map { l[it].language } }
        } else {
            listOf(Locale.getDefault().language)
        }

    fun canRequestPackageInstalls(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 26) ctx.packageManager.canRequestPackageInstalls() else true

    fun contentLengthLong(c: URLConnection): Long =
        if (Build.VERSION.SDK_INT >= 24) c.contentLengthLong
        else c.getHeaderField("Content-Length")?.toLongOrNull() ?: c.contentLength.toLong()

    /** Reads at most [max] bytes from [input] (compatible with API 22+, avoiding API 33 `InputStream.readNBytes`). */
    fun readAtMost(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(max, 8192))
        val buf = ByteArray(8192)
        var left = max
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size, left))
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
        return out.toByteArray()
    }

    /** Formats a short duration with [unitSeconds] in (1, 60, 3600). */
    fun formatDurationUnitShort(locale: Locale, value: Int, unitSeconds: Int): String {
        if (Build.VERSION.SDK_INT >= 24) {
            val unit = when (unitSeconds) {
                1 -> android.icu.util.MeasureUnit.SECOND
                60 -> android.icu.util.MeasureUnit.MINUTE
                else -> android.icu.util.MeasureUnit.HOUR
            }
            return android.icu.text.MeasureFormat.getInstance(locale, android.icu.text.MeasureFormat.FormatWidth.SHORT)
                .format(android.icu.util.Measure(value, unit))
        }
        return when (unitSeconds) {
            1 -> "${value}s"
            60 -> "${value}m"
            else -> "${value}h"
        }
    }

    /** Formats [seconds] using the largest exact unit (hours, minutes, or seconds). */
    fun formatDurationShort(locale: Locale, seconds: Int): String = when {
        seconds % 3600 == 0 -> formatDurationUnitShort(locale, seconds / 3600, 3600)
        seconds % 60 == 0 -> formatDurationUnitShort(locale, seconds / 60, 60)
        else -> formatDurationUnitShort(locale, seconds, 1)
    }
}
