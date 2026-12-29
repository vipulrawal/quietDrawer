package com.example.service

import android.app.PendingIntent
import java.util.LinkedHashMap

/**
 * Bounded, thread-safe in-memory cache holding live [PendingIntent] references captured
 * from intercepted notifications (primary contentIntent, bubbleMetadata intent, and
 * smart-ranked non-destructive actionIntents like "Read", "Open", "View").
 *
 * Indexed by Room notification ID, Android sbnKey, and a stable content fingerprint
 * `(packageName, title, text)` so re-hydration after process restarts or sbnKey rotations
 * always reconnects notifications to their exact originating screen.
 */
object PendingIntentStore {
    private const val MAX_ENTRIES = 700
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

    private val lock = Any()

    private val byNotificationId = object : LinkedHashMap<Long, CapturedIntents>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CapturedIntents>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    private val bySbnKey = object : LinkedHashMap<String, CapturedIntents>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CapturedIntents>?): Boolean {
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
                bySbnKey[sbnKey] = bySbnKey[sbnKey]?.let { existing ->
                    captured.mergeWith(existing)
                } ?: captured
            }
            byContentKey[cKey] = byContentKey[cKey]?.let { existing ->
                captured.mergeWith(existing)
            } ?: captured
        }
    }

    /**
     * Returns deduplicated, priority-ordered live [PendingIntent] candidates:
     * 1. contentIntent (by Room notificationId, sbnKey, then content fingerprint)
     * 2. bubbleIntent (by ID, sbnKey, then fingerprint)
     * 3. ranked non-destructive actionIntents (e.g. "Read", "Open", "View")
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
            val keyEntry = bySbnKey[sbnKey]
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
     * Removes ONLY the specific canceled [PendingIntent] token without disturbing newer
     * sibling notifications that share the same sbnKey or content key.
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
            bySbnKey[sbnKey]?.let { entry ->
                val cleaned = entry.without(canceledIntent)
                if (cleaned.isEmpty) bySbnKey.remove(sbnKey) else bySbnKey[sbnKey] = cleaned
            }
            byContentKey[cKey]?.let { entry ->
                val cleaned = entry.without(canceledIntent)
                if (cleaned.isEmpty) byContentKey.remove(cKey) else byContentKey[cKey] = cleaned
            }
        }
    }
}
