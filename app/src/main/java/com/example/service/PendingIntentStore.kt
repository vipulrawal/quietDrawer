package com.example.service

import android.app.PendingIntent
import java.util.LinkedHashMap

/**
 * Bounded, thread-safe in-memory cache holding live [PendingIntent] references captured
 * from intercepted notifications (primary contentIntent, bubbleMetadata intent, and
 * smart-ranked non-destructive actionIntents like "Read", "Open", "View").
 *
 * Isolation guarantee: To prevent high-volume apps that reuse `sbnKey`s (e.g., news apps
 * posting bursts under one tag/ID) from cross-overwriting sibling stories' deep links,
 * entries are keyed strictly by Room notification ID and `(packageName, title, text)` content
 * fingerprint. The `sbnKey` map stores its owning content fingerprint and is only consulted
 * when that fingerprint matches the tapped notification.
 */
object PendingIntentStore {
    private const val MAX_ENTRIES = 800
    private const val MAX_ACTION_INTENTS = 3

    data class CapturedIntents(
        val contentIntent: PendingIntent? = null,
        val bubbleIntent: PendingIntent? = null,
        val actionIntents: List<PendingIntent> = emptyList(),
    ) {
        val isEmpty: Boolean
            get() = contentIntent == null && bubbleIntent == null && actionIntents.isEmpty()

        fun mergeWith(other: CapturedIntents): CapturedIntents {
            val mergedActions = ArrayList<PendingIntent>(MAX_ACTION_INTENTS)
            for (pi in actionIntents) {
                if (mergedActions.size >= MAX_ACTION_INTENTS) break
                if (mergedActions.none { it == pi }) mergedActions.add(pi)
            }
            for (pi in other.actionIntents) {
                if (mergedActions.size >= MAX_ACTION_INTENTS) break
                if (mergedActions.none { it == pi }) mergedActions.add(pi)
            }
            return CapturedIntents(
                contentIntent = contentIntent ?: other.contentIntent,
                bubbleIntent = bubbleIntent ?: other.bubbleIntent,
                actionIntents = mergedActions,
            )
        }

        fun without(target: PendingIntent): CapturedIntents {
            return CapturedIntents(
                contentIntent = if (contentIntent == target) null else contentIntent,
                bubbleIntent = if (bubbleIntent == target) null else bubbleIntent,
                actionIntents = actionIntents.filterNot { it == target },
            )
        }
    }

    private data class KeyedEntry(
        val contentKey: String,
        val intents: CapturedIntents,
    )

    private val lock = Any()

    private val byNotificationId = object : LinkedHashMap<Long, CapturedIntents>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CapturedIntents>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    private val bySbnKey = object : LinkedHashMap<String, KeyedEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, KeyedEntry>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    private val byContentKey = object : LinkedHashMap<String, CapturedIntents>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CapturedIntents>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    fun contentKey(packageName: String, title: String, text: String): String {
        return "${packageName.trim()}|${title.trim()}|${text.trim()}"
    }

    fun put(
        notificationId: Long? = null,
        sbnKey: String,
        packageName: String,
        title: String,
        text: String,
        contentIntent: PendingIntent?,
        bubbleIntent: PendingIntent? = null,
        actionIntents: List<PendingIntent> = emptyList(),
    ) {
        val captured = CapturedIntents(
            contentIntent = contentIntent,
            bubbleIntent = bubbleIntent,
            actionIntents = actionIntents.distinct().take(MAX_ACTION_INTENTS),
        )
        if (captured.isEmpty) return

        val cKey = contentKey(packageName, title, text)
        synchronized(lock) {
            if (notificationId != null && notificationId > 0L) {
                byNotificationId[notificationId] = byNotificationId[notificationId]?.let { existing ->
                    captured.mergeWith(existing)
                } ?: captured
            }
            if (sbnKey.isNotBlank()) {
                val existingForKey = bySbnKey[sbnKey]
                bySbnKey[sbnKey] = if (existingForKey != null && existingForKey.contentKey == cKey) {
                    KeyedEntry(cKey, captured.mergeWith(existingForKey.intents))
                } else {
                    KeyedEntry(cKey, captured)
                }
            }
            byContentKey[cKey] = byContentKey[cKey]?.let { existing ->
                captured.mergeWith(existing)
            } ?: captured
        }
    }

    /**
     * Returns deduplicated, priority-ordered live [PendingIntent] candidates strictly scoped
     * to this exact notification so a sibling sharing the same `sbnKey` can never hijack it.
     */
    fun getCandidates(
        notificationId: Long,
        sbnKey: String,
        packageName: String,
        title: String,
        text: String,
    ): List<PendingIntent> {
        val cKey = contentKey(packageName, title, text)
        val result = ArrayList<PendingIntent>(6)
        fun addUnique(pi: PendingIntent?) {
            if (pi != null && result.none { it == pi }) {
                result.add(pi)
            }
        }
        synchronized(lock) {
            val idEntry = byNotificationId[notificationId]
            val keyEntry = bySbnKey[sbnKey]?.takeIf { it.contentKey == cKey }?.intents
            val contentEntry = byContentKey[cKey]

            addUnique(idEntry?.contentIntent)
            addUnique(keyEntry?.contentIntent)
            addUnique(contentEntry?.contentIntent)
            addUnique(idEntry?.bubbleIntent)
            addUnique(keyEntry?.bubbleIntent)
            addUnique(contentEntry?.bubbleIntent)
            idEntry?.actionIntents?.forEach(::addUnique)
            keyEntry?.actionIntents?.forEach(::addUnique)
            contentEntry?.actionIntents?.forEach(::addUnique)
        }
        return result
    }

    /**
     * Counts how many of the supplied active Inbox notification IDs currently have at least
     * one live token cached in memory (used for the Link Health summary in Settings).
     */
    fun countCachedLiveForIds(
        items: Collection<com.example.data.local.NotificationEntity>,
    ): Int {
        if (items.isEmpty()) return 0
        synchronized(lock) {
            return items.count { item ->
                val cKey = contentKey(item.packageName, item.title, item.text)
                val byId = byNotificationId[item.id]
                val byContent = byContentKey[cKey]
                val byKey = bySbnKey[item.sbnKey]?.takeIf { it.contentKey == cKey }?.intents
                (byId != null && !byId.isEmpty) ||
                    (byContent != null && !byContent.isEmpty) ||
                    (byKey != null && !byKey.isEmpty)
            }
        }
    }

    /**
     * Removes ONLY the specific canceled [PendingIntent] token without disturbing sibling
     * notifications that share the same sbnKey or content key.
     */
    fun removeCanceled(
        notificationId: Long,
        sbnKey: String,
        packageName: String,
        title: String,
        text: String,
        canceledIntent: PendingIntent,
    ) {
        val cKey = contentKey(packageName, title, text)
        synchronized(lock) {
            byNotificationId[notificationId]?.let { entry ->
                val cleaned = entry.without(canceledIntent)
                if (cleaned.isEmpty) byNotificationId.remove(notificationId) else byNotificationId[notificationId] = cleaned
            }
            bySbnKey[sbnKey]?.let { keyed ->
                if (keyed.contentKey == cKey) {
                    val cleaned = keyed.intents.without(canceledIntent)
                    if (cleaned.isEmpty) bySbnKey.remove(sbnKey) else bySbnKey[sbnKey] = KeyedEntry(cKey, cleaned)
                }
            }
            byContentKey[cKey]?.let { entry ->
                val cleaned = entry.without(canceledIntent)
                if (cleaned.isEmpty) byContentKey.remove(cKey) else byContentKey[cKey] = cleaned
            }
        }
    }
}
