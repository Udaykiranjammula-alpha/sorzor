package com.uday.phoneai.service

import android.content.Context
import android.content.Intent
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/** Thread-safe cached launcher catalog with normalized and alias-based app matching. */
object AppCatalog {
    data class Entry(
        val label: String,
        val normalized: String,
        val packageName: String
    )

    private val cache = AtomicReference<List<Entry>>(emptyList())
    @Volatile private var lastRefreshMs = 0L

    private val aliases = mapOf(
        "yt" to listOf("youtube"),
        "insta" to listOf("instagram"),
        "ig" to listOf("instagram"),
        "fb" to listOf("facebook"),
        "wa" to listOf("whatsapp"),
        "whats app" to listOf("whatsapp"),
        "play store" to listOf("google play store", "play store"),
        "playstore" to listOf("google play store", "play store"),
        "calc" to listOf("calculator"),
        "cam" to listOf("camera"),
        "msgs" to listOf("messages", "messaging"),
        "sms" to listOf("messages", "messaging"),
        "dialer" to listOf("phone"),
        "photos" to listOf("photos", "photos go", "gallery"),
        "browser" to listOf("chrome", "browser", "via")
    )

    fun warmUp(context: Context) {
        refresh(context.applicationContext)
    }

    fun getApps(context: Context, forceRefresh: Boolean = false): List<Entry> {
        val current = cache.get()
        val now = System.currentTimeMillis()
        if (forceRefresh || current.isEmpty() || now - lastRefreshMs > 60_000L) {
            return refresh(context.applicationContext)
        }
        return current
    }

    private fun refresh(context: Context): List<Entry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val entries = pm.queryIntentActivities(intent, 0)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isEmpty()) return@mapNotNull null
                Entry(label = label, normalized = normalize(label), packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
        cache.set(entries)
        lastRefreshMs = System.currentTimeMillis()
        return entries
    }

    fun findBestMatch(context: Context, rawName: String): Entry? {
        val query = normalize(rawName)
        if (query.isEmpty()) return null
        val apps = getApps(context)
        val candidates = listOf(query) + (aliases[rawName.trim().lowercase(Locale.ROOT)] ?: aliases[query]).orEmpty().map(::normalize)

        for (candidate in candidates) {
            apps.firstOrNull { it.normalized == candidate }?.let { return it }
        }
        for (candidate in candidates) {
            apps.firstOrNull { it.normalized.startsWith(candidate) }?.let { return it }
        }
        for (candidate in candidates) {
            apps.firstOrNull { it.normalized.contains(candidate) }?.let { return it }
        }
        val words = rawName.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.length >= 2 }
        if (words.isNotEmpty()) {
            apps.firstOrNull { entry ->
                val lower = entry.label.lowercase(Locale.ROOT)
                words.all { lower.contains(it) }
            }?.let { return it }
        }
        return null
    }

    fun launch(context: Context, rawName: String): Entry? {
        val match = findBestMatch(context, rawName)
            ?: run {
                getApps(context, forceRefresh = true)
                findBestMatch(context, rawName)
            }
            ?: return null
        val launchIntent = context.packageManager.getLaunchIntentForPackage(match.packageName) ?: return null
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            context.startActivity(launchIntent)
            match
        } catch (_: Exception) {
            null
        }
    }

    fun promptSummary(context: Context, limit: Int = 80): String =
        getApps(context).take(limit).joinToString(", ") { it.label }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
}
