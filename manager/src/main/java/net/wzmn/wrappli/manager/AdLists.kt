package net.wzmn.wrappli.manager

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * The lists that are used without anyone choosing them ([AdBlock.State.automatic]), and the weekly look for newer ones.
 *
 * One list of hosts that covers the usual ones and is made not to break sites, and the page rules of the large blockers:
 * ads, trackers, pop-ups and overlays, app banners, ads on phone pages, Indonesian sites. An app maps the finished files
 * and looks up only what a page names, so more lists cost it no more ([net.wzmn.wrappli.webmanifest.AdRules]).
 */
internal object AdLists {
    /** [old]: also handed to apps with an older template, which read a list's text at each start and take only a few. */
    class Source(val name: String, val url: String, val old: Boolean = false)

    val HOSTS = Source("HaGeZi Multi Pro", "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/pro.txt")

    /** Its author's other places for [HOSTS], one after the other: on 31 December 2026 the first answered "not found". */
    val HOSTS_ELSEWHERE = listOf(
        "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/pro.txt",
        "https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/wildcard/pro.txt",
        "https://codeberg.org/hagezi/mirror2/raw/branch/main/dns-blocklists/wildcard/pro.txt",
    )

    val RULES = listOf(
        Source("EasyList", "https://easylist.to/easylist/easylist.txt", old = true),
        Source("EasyPrivacy", "https://easylist.to/easylist/easyprivacy.txt"),
        Source("Fanboy's Annoyance List", "https://secure.fanboy.co.nz/fanboy-annoyance.txt"),
        Source("AdGuard Mobile Ads", "https://filters.adtidy.org/extension/ublock/filters/11.txt"),
        Source("AdGuard Mobile App Banners", "https://filters.adtidy.org/extension/ublock/filters/20.txt", old = true),
        Source("ABPindo", "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt", old = true),
        // Takes back rules of the others that break sites.
        Source("uBlock filters – Unbreak", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/unbreak.txt"),
    )

    val names: List<String> get() = listOf(HOSTS.name) + RULES.map { it.name }

    internal const val WEEKLY = 7420
    private const val FIRST = 7421
    const val WEEK_MS = 7 * 24 * 60 * 60 * 1000L

    /** Newer lists once a week, on Wi-Fi and not on a low battery; the first ones as soon as there is any network. */
    fun schedule(ctx: Context) {
        val app = ctx.applicationContext
        val jobs = ApiCompat.service<JobScheduler>(app) ?: return
        val job = ComponentName(app, AdListsJob::class.java)
        if (!AdBlock.isOn(app)) {
            jobs.cancel(WEEKLY)
            jobs.cancel(FIRST)
            return
        }
        if (!ApiCompat.hasPendingJob(jobs, WEEKLY)) jobs.schedule(
            JobInfo.Builder(WEEKLY, job).setPeriodic(WEEK_MS).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .apply { if (android.os.Build.VERSION.SDK_INT >= 26) setRequiresBatteryNotLow(true) }
                .setPersisted(true).build(),
        )
        if (!AdBlock.waiting(app)) jobs.cancel(FIRST)
        else if (!ApiCompat.hasPendingJob(jobs, FIRST)) jobs.schedule(
            JobInfo.Builder(FIRST, job).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build(),
        )
    }
}

/** Downloads the ad blocking lists again ([AdLists.schedule]). */
class AdListsJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        // Android runs a weekly job for the first time at once: the lists that Wrappli itself has just brought along would be
        // downloaded again.
        if (params.jobId == AdLists.WEEKLY && AdBlock.isFresh(applicationContext)) return false
        AdBlock.update(applicationContext) { ok -> jobFinished(params, !ok) }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
