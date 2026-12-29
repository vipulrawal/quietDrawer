package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.MainActivity
import com.example.QuietDrawerApplication
import com.example.R
import com.example.data.local.AppFilterEntity
import com.example.data.local.NotificationEntity
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LinkHealthSnapshot(
    val snoozedCount: Int,
    val snoozeLimit: Int,
    val liveTokenCount: Int,
    val savedUrlCount: Int,
    val totalInboxCount: Int,
)

/**
 * Core Android [NotificationListenerService] inspired by Before Launcher.
 *
 * Key guarantees:
 * 1. Immutable original timestamps: Once a notification `(packageName, title, text)` is saved,
 *    subsequent un-snoozes or app re-posts NEVER advance `postedAt` to "now".
 * 2. Strict `sbnKey` isolation: Live tokens match by exact `(sbnKey, title, text)` or
 *    `(packageName, title, text)` so news apps reusing IDs can never cross-overwrite links.
 * 3. Safe shared-key pruning: Archived snooze cleanup never cancels a key still referenced by
 *    any active Inbox notification.
 */
class QuietNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        _isConnected.value = true
        activeInstance = this
        Log.i(TAG, "QuietNotificationListenerService connected")
        serviceScope.launch {
            rehydrateLiveIntentsInternal()
            sweepActiveStatusBarInternal()
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _isConnected.value = false
        if (activeInstance === this) {
            activeInstance = null
        }
        Log.i(TAG, "QuietNotificationListenerService disconnected")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (activeInstance === this) {
            activeInstance = null
        }
        _isConnected.value = false
        serviceScope.cancel()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        serviceScope.launch {
            processNotification(sbn)
        }
    }

    private suspend fun processNotification(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        val extras = notification.extras

        val app = application as? QuietDrawerApplication ?: return

        // Avoid inserting duplicate rows for group summaries, but clean up orphaned ghost headers
        // once all child notifications for a filtered app have been hidden from the shade.
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
            if (sbn.packageName != packageName) {
                val prefs = app.preferencesRepository.getSnapshot()
                if (prefs.filteringEnabled) {
                    val allowInStatusBar = app.database.appFilterDao().isAllowedInStatusBar(sbn.packageName) ?: false
                    if (!allowInStatusBar) {
                        delay(SUMMARY_CLEANUP_DELAY_MS)
                        cancelOrphanedGroupSummaries(sbn.packageName, sbn.groupKey)
                    }
                }
            }
            return
        }

        val isTestNotification = extras.getBoolean(EXTRA_IS_TEST_NOTIFICATION, false)
        if (sbn.packageName == packageName && !isTestNotification) {
            return
        }
        val prefs = app.preferencesRepository.getSnapshot()
        if (!prefs.filteringEnabled && !isTestNotification) {
            return
        }

        if (prefs.skipOngoingNotifications && !isTestNotification && shouldBypassAsOngoingOrCritical(sbn, notification)) {
            return
        }

        val appName = if (isTestNotification) {
            getString(R.string.app_name)
        } else {
            app.installedAppsProvider.resolveAppName(sbn.packageName)
        }

        if (!isTestNotification) {
            app.database.appFilterDao().insertIfAbsent(
                AppFilterEntity(
                    packageName = sbn.packageName,
                    appName = appName,
                    allowInStatusBar = false,
                    lastSeenAt = System.currentTimeMillis(),
                )
            )
            val allowInStatusBar = app.database.appFilterDao().isAllowedInStatusBar(sbn.packageName) ?: false
            if (allowInStatusBar) {
                return
            }
        }

        val extracted = extractNotificationContent(notification, appName) ?: return
        val contentIntent = extractBestContentIntent(notification)
        val bubbleIntent = extractBubbleIntent(notification)
        val actionIntents = extractOpenActionIntents(notification, contentIntent, bubbleIntent)
        val deepLinkUrl = DeepLinkExtractor.extractDeepLinkUrl(extras)
            ?: notification.publicVersion?.extras?.let { DeepLinkExtractor.extractDeepLinkUrl(it) }
        val personUri = DeepLinkExtractor.extractPersonUri(extras)

        val shortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notification.shortcutId
        } else {
            null
        }
        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notification.channelId
        } else {
            null
        }

        // Compute the best original event timestamp (preferring plausible notification.when if earlier than postTime)
        val originalPostTime = resolveOriginalTimestamp(sbn, notification)

        val dao = app.database.notificationDao()
        val exactKeyMatch = dao.findLatestBySbnKeyAndContent(
            sbnKey = sbn.key,
            title = extracted.title,
            text = extracted.text,
        )
        // Fallback lookup catches rotated sbnKeys when Android un-snoozes, updates, or re-posts identical content
        val existingAny = exactKeyMatch ?: dao.findLatestByPackageAndContent(
            packageName = sbn.packageName,
            title = extracted.title,
            text = extracted.text,
        )

        // Suppress identical re-posts of already-archived notifications so they NEVER resurrect as "3m ago"
        if (existingAny != null && existingAny.isArchived) {
            val isSameKey = existingAny.sbnKey == sbn.key
            val archivedAt = existingAny.archivedAt ?: existingAny.postedAt
            val isSpecificContent = (extracted.title.length + extracted.text.length) >= SPECIFIC_CONTENT_MIN_LEN
            val withinSuppressionWindow = (System.currentTimeMillis() - archivedAt) <= ARCHIVED_REPOST_SUPPRESSION_MS
            val isOlderOrEqualWhen = notification.`when` in 1L..archivedAt

            if (isSameKey || isOlderOrEqualWhen || (isSpecificContent && withinSuppressionWindow)) {
                cancelSafely(sbn.key)
                cancelOrphanedGroupSummaries(sbn.packageName, sbn.groupKey)
                return
            }
        }

        val existingActive = existingAny?.takeIf { !it.isArchived }
        val savedId = if (existingActive != null) {
            // NEVER jump postedAt forward to "now" on re-post / un-snooze / update!
            // Only refresh sbnKey, richer body text, and durable deep-link metadata.
            dao.refreshNotificationMetadata(
                id = existingActive.id,
                sbnKey = sbn.key,
                originalPostedAt = originalPostTime,
                bigText = extracted.bigText ?: existingActive.bigText,
                subText = extracted.subText ?: existingActive.subText,
                deepLinkUrl = deepLinkUrl,
                personUri = personUri,
            )
            existingActive.id
        } else {
            dao.insert(
                NotificationEntity(
                    sbnKey = sbn.key,
                    packageName = sbn.packageName,
                    appName = appName,
                    title = extracted.title,
                    text = extracted.text,
                    bigText = extracted.bigText,
                    subText = extracted.subText,
                    category = notification.category,
                    shortcutId = shortcutId,
                    channelId = channelId,
                    deepLinkUrl = deepLinkUrl,
                    personUri = personUri,
                    postedAt = originalPostTime,
                    isArchived = false,
                    archivedAt = null,
                )
            )
        }

        // Capture live PendingIntents BEFORE hiding from status bar so deep-links stay intact
        PendingIntentStore.put(
            notificationId = savedId,
            sbnKey = sbn.key,
            packageName = sbn.packageName,
            title = extracted.title,
            text = extracted.text,
            contentIntent = contentIntent,
            bubbleIntent = bubbleIntent,
            actionIntents = actionIntents,
        )

        hideFromStatusBar(sbn, app)
    }

    private fun resolveOriginalTimestamp(
        sbn: StatusBarNotification,
        notification: Notification,
    ): Long {
        val postTime = sbn.postTime
        val notifWhen = notification.`when`
        val plausibleFloor = postTime - MAX_WHEN_LOOKBACK_MS
        return if (notifWhen in plausibleFloor until postTime && notifWhen > 0L) {
            notifWhen
        } else {
            postTime
        }
    }

    private suspend fun hideFromStatusBar(sbn: StatusBarNotification, app: QuietDrawerApplication) {
        val sbnKey = sbn.key
        var usedCancelFallback = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            pruneSnoozedPoolIfNeeded(app, force = false, allowEvictingActive = true)

            val firstSnoozeIssued = trySnooze(sbnKey)
            if (firstSnoozeIssued) {
                delay(HIDE_VERIFY_DELAY_MS)
                var stillActive = findActiveNotification(sbnKey)
                if (stillActive != null && stillActive.postTime <= sbn.postTime) {
                    trySnooze(sbnKey)
                    delay(HIDE_RETRY_VERIFY_DELAY_MS)
                    stillActive = findActiveNotification(sbnKey)
                }

                if (stillActive != null && stillActive.postTime <= sbn.postTime) {
                    Log.w(TAG, "snoozeNotification did not hide $sbnKey after retry; checking pool and falling back to cancel")
                    pruneSnoozedPoolIfNeeded(app, force = true, allowEvictingActive = true)
                    if (trySnooze(sbnKey)) {
                        delay(HIDE_VERIFY_DELAY_MS)
                        stillActive = findActiveNotification(sbnKey)
                    }
                    if (stillActive != null && stillActive.postTime <= sbn.postTime) {
                        cancelSafely(sbnKey)
                        usedCancelFallback = true
                    }
                }
            } else {
                cancelSafely(sbnKey)
                usedCancelFallback = true
            }
        } else {
            cancelSafely(sbnKey)
            usedCancelFallback = true
        }

        if (usedCancelFallback) {
            delay(SUMMARY_CLEANUP_DELAY_MS)
        }
        cancelOrphanedGroupSummaries(sbn.packageName, sbn.groupKey)
    }

    private fun trySnooze(sbnKey: String): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                snoozeNotification(sbnKey, SNOOZE_DURATION_MS)
                true
            } catch (e: Exception) {
                Log.w(TAG, "snoozeNotification threw for $sbnKey: ${e.message}")
                false
            }
        } else {
            false
        }
    }

    private fun findActiveNotification(sbnKey: String): StatusBarNotification? {
        return try {
            activeNotifications?.firstOrNull { it.key == sbnKey }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun pruneSnoozedPoolIfNeeded(
        app: QuietDrawerApplication,
        force: Boolean,
        allowEvictingActive: Boolean,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastPruneAtMs.get()) < SNOOZE_PRUNE_THROTTLE_MS) return
        if (!isPruning.compareAndSet(false, true)) return
        try {
            lastPruneAtMs.set(now)

            val snoozed = try {
                snoozedNotifications?.toList().orEmpty()
            } catch (e: Exception) {
                Log.w(TAG, "Unable to inspect snoozedNotifications for pruning: ${e.message}")
                return
            }
            if (snoozed.size < SNOOZE_PRUNE_THRESHOLD && !force) return

            // Protect ANY sbnKey still referenced by ANY active Inbox row (prevents shared-key cancellation!)
            val activeInboxKeys = try {
                app.database.notificationDao().getActiveSbnKeys().toHashSet()
            } catch (_: Exception) {
                emptySet()
            }

            // Phase 1: Cancel only snoozed entries with ZERO active Inbox references
            val staleEntries = snoozed.filter { it.key !in activeInboxKeys }
            var remainingCount = snoozed.size
            for (stale in staleEntries) {
                cancelSafely(stale.key)
                remainingCount--
            }

            // Phase 2: Only if STILL near Android's 500-slot hard cap, evict oldest active entries
            if (allowEvictingActive && remainingCount >= SNOOZE_HARD_CAP) {
                val oldestActive = snoozed
                    .filter { it.key in activeInboxKeys }
                    .sortedBy { it.postTime }
                val toEvictCount = remainingCount - SNOOZE_TARGET_AFTER_PRUNE
                for (entry in oldestActive.take(maxOf(0, toEvictCount))) {
                    cancelSafely(entry.key)
                }
            }
        } finally {
            isPruning.set(false)
        }
    }

    private fun cancelOrphanedGroupSummaries(targetPackage: String, targetGroupKey: String?) {
        if (targetGroupKey.isNullOrBlank()) return
        val active = try {
            activeNotifications?.toList().orEmpty()
        } catch (_: Exception) {
            return
        }
        val inSameGroup = active.filter {
            it.packageName == targetPackage && it.groupKey == targetGroupKey
        }
        if (inSameGroup.isEmpty()) return

        val hasActiveChild = inSameGroup.any {
            (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
        }
        if (!hasActiveChild) {
            inSameGroup
                .filter { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0 }
                .forEach { summary -> cancelSafely(summary.key) }
        }
    }

    private suspend fun sweepActiveStatusBarInternal() {
        val active = try {
            activeNotifications?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        for (sbn in active) {
            processNotification(sbn)
        }
    }

    private fun cancelSafely(sbnKey: String) {
        try {
            cancelNotification(sbnKey)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to cancel notification $sbnKey: ${e.message}")
        }
    }

    /**
     * Restores live [PendingIntent]s strictly matching content fingerprints so apps reusing
     * `sbnKey`s across multiple headlines NEVER cross-overwrite older rows' deep links.
     */
    private suspend fun rehydrateLiveIntentsInternal() {
        val app = application as? QuietDrawerApplication ?: return
        val liveNotifications = collectLiveStatusBarNotifications()
        if (liveNotifications.isEmpty()) return

        val recentRows = try {
            app.database.notificationDao().getRecentNotificationsForRehydration(limit = REHYDRATION_QUERY_LIMIT)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load notifications for rehydration: ${e.message}")
            emptyList()
        }

        val rowsBySbnKey = recentRows.groupBy { it.sbnKey }
        val rowsByContentKey = recentRows.groupBy {
            PendingIntentStore.contentKey(it.packageName, it.title, it.text)
        }

        for (sbn in liveNotifications) {
            val notification = sbn.notification ?: continue
            val contentIntent = extractBestContentIntent(notification)
            val bubbleIntent = extractBubbleIntent(notification)
            val actionIntents = extractOpenActionIntents(notification, contentIntent, bubbleIntent)
            if (contentIntent == null && bubbleIntent == null && actionIntents.isEmpty()) continue

            val appName = app.installedAppsProvider.resolveAppName(sbn.packageName)
            val extracted = extractNotificationContent(notification, appName)
            val title = extracted?.title.orEmpty()
            val text = extracted?.text.orEmpty()
            val cKey = PendingIntentStore.contentKey(sbn.packageName, title, text)

            // Priority 1: Exact (sbnKey, title, text) match
            val exactKeyContentMatches = rowsBySbnKey[sbn.key]?.filter {
                it.title.trim() == title.trim() && it.text.trim() == text.trim()
            }.orEmpty()

            // Priority 2: Exact (packageName, title, text) match (if sbnKey rotated)
            val matchedRows = when {
                exactKeyContentMatches.isNotEmpty() -> exactKeyContentMatches
                extracted != null && !rowsByContentKey[cKey].isNullOrEmpty() -> rowsByContentKey[cKey].orEmpty()
                // Priority 3: Bare sbnKey fallback ONLY when exactly ONE active row owns this sbnKey
                else -> {
                    val keyRows = rowsBySbnKey[sbn.key].orEmpty()
                    val activeKeyRows = keyRows.filter { !it.isArchived }
                    if (activeKeyRows.size == 1) activeKeyRows else emptyList()
                }
            }

            if (matchedRows.isNotEmpty()) {
                for (row in matchedRows) {
                    PendingIntentStore.put(
                        notificationId = row.id,
                        sbnKey = row.sbnKey,
                        packageName = row.packageName,
                        title = row.title,
                        text = row.text,
                        contentIntent = contentIntent,
                        bubbleIntent = bubbleIntent,
                        actionIntents = actionIntents,
                    )
                }
            } else {
                PendingIntentStore.put(
                    notificationId = null,
                    sbnKey = sbn.key,
                    packageName = sbn.packageName,
                    title = title,
                    text = text,
                    contentIntent = contentIntent,
                    bubbleIntent = bubbleIntent,
                    actionIntents = actionIntents,
                )
            }
        }
    }

    private fun collectLiveStatusBarNotifications(): List<StatusBarNotification> {
        val result = ArrayList<StatusBarNotification>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                snoozedNotifications?.let { result.addAll(it) }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to read snoozedNotifications: ${e.message}")
            }
        }
        try {
            activeNotifications?.let { result.addAll(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read activeNotifications: ${e.message}")
        }
        return result
    }

    private fun findLiveIntentsForItemInternal(item: NotificationEntity): List<PendingIntent> {
        val liveList = collectLiveStatusBarNotifications()
        if (liveList.isEmpty()) return emptyList()

        val found = ArrayList<PendingIntent>(4)
        fun addUnique(pi: PendingIntent?) {
            if (pi != null && found.none { it == pi }) found.add(pi)
        }

        fun captureAndCollect(sbn: StatusBarNotification) {
            val notif = sbn.notification ?: return
            val contentIntent = extractBestContentIntent(notif)
            val bubbleIntent = extractBubbleIntent(notif)
            val actionIntents = extractOpenActionIntents(notif, contentIntent, bubbleIntent)
            PendingIntentStore.put(
                notificationId = item.id,
                sbnKey = item.sbnKey,
                packageName = item.packageName,
                title = item.title,
                text = item.text,
                contentIntent = contentIntent,
                bubbleIntent = bubbleIntent,
                actionIntents = actionIntents,
            )
            addUnique(contentIntent)
            addUnique(bubbleIntent)
            actionIntents.forEach(::addUnique)
        }

        // Priority 1: Exact sbnKey + content match (never steal a sibling's intent!)
        liveList.firstOrNull { sbn ->
            if (sbn.key != item.sbnKey) return@firstOrNull false
            val notif = sbn.notification ?: return@firstOrNull false
            val extracted = extractNotificationContent(notif, item.appName) ?: return@firstOrNull false
            extracted.title == item.title && extracted.text == item.text
        }?.let(::captureAndCollect)

        // Priority 2: Content fingerprint match within same package (if Android rotated sbnKey)
        if (found.isEmpty()) {
            liveList.firstOrNull { sbn ->
                if (sbn.packageName != item.packageName) return@firstOrNull false
                val notif = sbn.notification ?: return@firstOrNull false
                val extracted = extractNotificationContent(notif, item.appName) ?: return@firstOrNull false
                extracted.title == item.title && extracted.text == item.text
            }?.let(::captureAndCollect)
        }

        return found
    }

    private fun shouldBypassAsOngoingOrCritical(
        sbn: StatusBarNotification,
        notification: Notification,
    ): Boolean {
        if (sbn.isOngoing || !sbn.isClearable) return true
        val flags = notification.flags
        if ((flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return true
        if ((flags and Notification.FLAG_NO_CLEAR) != 0) return true
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return true

        val category = notification.category
        if (category == Notification.CATEGORY_CALL ||
            category == Notification.CATEGORY_ALARM ||
            category == Notification.CATEGORY_NAVIGATION ||
            category == Notification.CATEGORY_STOPWATCH ||
            category == Notification.CATEGORY_TRANSPORT
        ) {
            return true
        }

        if (notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
            return true
        }
        return false
    }

    private data class ExtractedContent(
        val title: String,
        val text: String,
        val bigText: String?,
        val subText: String?,
    )

    private fun extractNotificationContent(
        notification: Notification,
        appName: String,
    ): ExtractedContent? {
        val extras = notification.extras ?: return null
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotBlank() && it != rawText }
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }

        if (rawTitle.isBlank() && rawText.isBlank() && bigText.isNullOrBlank()) {
            return null
        }

        return ExtractedContent(
            title = rawTitle.ifBlank { appName },
            text = rawText.ifBlank { bigText.orEmpty() },
            bigText = bigText,
            subText = subText,
        )
    }

    private fun extractBestContentIntent(notification: Notification): PendingIntent? {
        return notification.contentIntent ?: notification.publicVersion?.contentIntent
    }

    private fun extractBubbleIntent(notification: Notification): PendingIntent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                notification.bubbleMetadata?.intent
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun extractOpenActionIntents(
        notification: Notification,
        contentIntent: PendingIntent?,
        bubbleIntent: PendingIntent?,
    ): List<PendingIntent> {
        val actions = notification.actions ?: return emptyList()
        val ranked = mutableListOf<Pair<Int, PendingIntent>>()

        for (action in actions) {
            val pi = action?.actionIntent ?: continue
            if (pi == contentIntent || pi == bubbleIntent) continue
            if (action.remoteInputs?.isNotEmpty() == true) continue

            val label = action.title?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (DESTRUCTIVE_ACTION_KEYWORDS.any { label.contains(it) }) continue

            val score = when {
                PREFERRED_OPEN_ACTION_KEYWORDS.any { label.contains(it) } -> 2
                else -> 1
            }
            ranked.add(score to pi)
        }

        return ranked
            .sortedByDescending { it.first }
            .map { it.second }
            .distinct()
            .take(3)
    }

    companion object {
        private const val TAG = "QuietListenerService"
        private const val TEST_CHANNEL_ID = "quietdrawer_test_channel"
        private const val EXTRA_IS_TEST_NOTIFICATION = "com.example.EXTRA_IS_TEST_NOTIFICATION"
        private const val SNOOZE_DURATION_MS = 30L * 24L * 60L * 60L * 1000L // 30 days
        private const val MAX_WHEN_LOOKBACK_MS = 90L * 24L * 60L * 60L * 1000L // 90 days
        private const val ARCHIVED_REPOST_SUPPRESSION_MS = 14L * 24L * 60L * 60L * 1000L // 14 days
        private const val SPECIFIC_CONTENT_MIN_LEN = 18
        private const val HIDE_VERIFY_DELAY_MS = 400L
        private const val HIDE_RETRY_VERIFY_DELAY_MS = 900L
        private const val SUMMARY_CLEANUP_DELAY_MS = 220L
        private const val ARCHIVE_CLEANUP_DELAY_MS = 15_000L // After Snackbar Undo window
        const val ANDROID_SNOOZE_LIMIT = 500
        private const val SNOOZE_PRUNE_THRESHOLD = 420
        private const val SNOOZE_HARD_CAP = 480
        private const val SNOOZE_TARGET_AFTER_PRUNE = 440
        private const val SNOOZE_PRUNE_THROTTLE_MS = 15_000L
        private const val REHYDRATION_QUERY_LIMIT = 600

        private val DESTRUCTIVE_ACTION_KEYWORDS = listOf(
            "dismiss", "archive", "delete", "remove", "mute", "silence",
            "mark as read", "mark read", "done", "snooze", "unsubscribe",
            "decline", "reject", "stop", "cancel", "clear", "ignore", "spam",
            "not interested", "hide", "block", "later", "remind", "copy", "share",
        )

        private val PREFERRED_OPEN_ACTION_KEYWORDS = listOf(
            "read", "open", "view", "article", "story", "full", "details",
            "check", "see", "watch", "listen", "thread", "go to", "continue",
        )

        private val lastPruneAtMs = AtomicLong(0L)
        private val isPruning = AtomicBoolean(false)

        @Volatile
        private var activeInstance: QuietNotificationListenerService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun isNotificationAccessGranted(context: Context): Boolean {
            return NotificationManagerCompat
                .getEnabledListenerPackages(context)
                .contains(context.packageName)
        }

        fun getLinkHealthSnapshot(activeInboxItems: List<NotificationEntity>): LinkHealthSnapshot {
            val snoozedCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    activeInstance?.snoozedNotifications?.size ?: 0
                } catch (_: Exception) {
                    0
                }
            } else {
                0
            }
            val liveTokenCount = PendingIntentStore.countCachedLiveForIds(activeInboxItems)
            val savedUrlCount = activeInboxItems.count { !it.deepLinkUrl.isNullOrBlank() || !it.personUri.isNullOrBlank() }
            return LinkHealthSnapshot(
                snoozedCount = snoozedCount,
                snoozeLimit = ANDROID_SNOOZE_LIMIT,
                liveTokenCount = liveTokenCount,
                savedUrlCount = savedUrlCount,
                totalInboxCount = activeInboxItems.size,
            )
        }

        fun ensureConnectedAndRehydrate(context: Context) {
            if (!isNotificationAccessGranted(context)) return
            val instance = activeInstance
            if (instance == null || !_isConnected.value) {
                try {
                    val component = ComponentName(context, QuietNotificationListenerService::class.java)
                    requestRebind(component)
                } catch (e: Exception) {
                    Log.w(TAG, "requestRebind failed: ${e.message}")
                }
            } else {
                instance.serviceScope.launch {
                    instance.rehydrateLiveIntentsInternal()
                    instance.sweepActiveStatusBarInternal()
                }
            }
        }

        suspend fun awaitConnectionAndRehydrate(
            context: Context,
            timeoutMs: Long = 650L,
        ): Boolean {
            if (!isNotificationAccessGranted(context)) return false
            if (activeInstance == null || !_isConnected.value) {
                try {
                    val component = ComponentName(context, QuietNotificationListenerService::class.java)
                    requestRebind(component)
                } catch (e: Exception) {
                    Log.w(TAG, "requestRebind failed during tap recovery: ${e.message}")
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    if (activeInstance != null && _isConnected.value) break
                    delay(50L)
                }
            }
            val instance = activeInstance ?: return false
            return try {
                instance.rehydrateLiveIntentsInternal()
                true
            } catch (e: Exception) {
                Log.w(TAG, "Tap-time rehydration failed: ${e.message}")
                false
            }
        }

        fun findLiveIntentsOnDemand(item: NotificationEntity): List<PendingIntent> {
            val instance = activeInstance ?: return emptyList()
            return try {
                instance.findLiveIntentsForItemInternal(item)
            } catch (e: Exception) {
                Log.w(TAG, "On-demand live intent lookup failed: ${e.message}")
                emptyList()
            }
        }

        fun cancelSnoozedKeys(sbnKeys: Collection<String>) {
            val instance = activeInstance ?: return
            val uniqueKeys = sbnKeys.filter { it.isNotBlank() }.distinct()
            if (uniqueKeys.isEmpty()) return
            instance.serviceScope.launch {
                for (key in uniqueKeys) {
                    instance.cancelSafely(key)
                }
            }
        }

        fun scheduleArchivedSnoozeCleanup(archivedIds: Collection<Long>) {
            val instance = activeInstance ?: return
            if (archivedIds.isEmpty()) return
            instance.serviceScope.launch {
                delay(ARCHIVE_CLEANUP_DELAY_MS)
                val app = instance.application as? QuietDrawerApplication ?: return@launch
                instance.pruneSnoozedPoolIfNeeded(
                    app = app,
                    force = true,
                    allowEvictingActive = false,
                )
            }
        }

        fun sweepActiveStatusBar() {
            val instance = activeInstance ?: return
            instance.serviceScope.launch {
                instance.sweepActiveStatusBarInternal()
            }
        }

        fun postVerificationNotification(context: Context): Boolean {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    TEST_CHANNEL_ID,
                    "Filter Verification",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Used when you test QuietDrawer notification filtering"
                }
                manager.createNotificationChannel(channel)
            }

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                9001,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val notif = NotificationCompat.Builder(context, TEST_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_quietdrawer)
                .setContentTitle("Filter check passed")
                .setContentText("QuietDrawer caught this alert and kept your status bar calm. Tap to open or swipe left/right to archive.")
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .apply {
                    extras.putBoolean(EXTRA_IS_TEST_NOTIFICATION, true)
                }
                .build()

            return try {
                NotificationManagerCompat.from(context)
                    .notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notif)
                true
            } catch (_: SecurityException) {
                false
            }
        }
    }
}
