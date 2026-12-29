package com.example.ui.util

import com.example.data.local.NotificationEntity
import com.example.data.local.TokenLearningEntity
import java.util.Locale
import kotlin.math.pow

enum class TriageSignal {
    OPEN,
    SINGLE_ARCHIVE,
    BATCH_ARCHIVE,
}

/**
 * Pure-Kotlin, zero-bloat, 100% private on-device adaptive learner.
 *
 * Extracts salient unigrams and 2-word headline bigrams per app and applies
 * Bayesian-smoothed, time-decayed passive weights from what the user actually
 * opens versus bulk-archives. No notification text ever leaves the device.
 */
object NotificationTopicLearner {

    const val MAX_TOKENS_PER_APP = 300
    private const val MAX_FEATURES_PER_NOTIFICATION = 14
    private const val DECAY_HALF_LIFE_MS = 21L * 24L * 60L * 60L * 1000L // 21 days
    private const val PRIOR_STRENGTH = 2.0

    val STOP_WORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "your", "you", "are", "was", "were",
        "have", "has", "had", "not", "but", "what", "all", "can", "her", "his", "our", "out",
        "one", "two", "new", "now", "how", "who", "did", "get", "got", "may", "will", "just",
        "into", "over", "more", "some", "been", "than", "then", "them", "they", "their", "about",
        "also", "when", "where", "which", "would", "could", "should", "there", "here", "only",
        "sent", "tap", "open", "view", "click", "read", "see", "check", "update", "updates",
        "notification", "notifications", "message", "messages", "today", "yesterday", "ago",
        "http", "https", "www", "com", "org", "net", "app", "via", "post", "posts", "story",
        "stories", "news", "latest", "report", "reports", "says", "said", "amid", "after",
        "before", "under", "week", "month", "year", "years", "crore", "lakh", "million",
        "billion", "percent", "watch", "live", "know", "why", "full", "share", "here",
        "newsletter", "digest", "edition", "issue", "daily", "weekly", "morning", "evening",
        "inshorts", "moneycontrol", "substack", "its", "him", "she", "his", "per", "off",
        "re", "fw", "fwd", "very", "such", "many", "most", "much", "still", "like", "make",
    )

    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val TOKEN_SPLIT_REGEX = Regex("""[^a-z0-9]+""")

    /**
     * Extracts clean salient unigrams + consecutive 2-word headline bigrams.
     * Bigrams carry higher specificity for crisp cluster labels (e.g. "rate cut", "bank nifty").
     */
    fun extractFeatures(
        item: NotificationEntity,
        boilerplateTokens: Set<String> = emptySet(),
    ): List<String> {
        val titleClean = URL_REGEX.replace(item.title, " ").lowercase(Locale.ROOT)
        val bodySource = (item.bigText ?: item.text).take(260)
        val bodyClean = URL_REGEX.replace(bodySource, " ").lowercase(Locale.ROOT)
        val appNameLower = item.appName.lowercase(Locale.ROOT)

        fun tokenize(raw: String): List<String> = raw.split(TOKEN_SPLIT_REGEX).filter { tok ->
            tok.length in 3..22 &&
                !tok.all { it.isDigit() } &&
                tok !in STOP_WORDS &&
                tok != appNameLower &&
                tok !in boilerplateTokens
        }

        val titleTokens = tokenize(titleClean)
        val bodyTokens = tokenize(bodyClean)

        val features = LinkedHashSet<String>(MAX_FEATURES_PER_NOTIFICATION)

        // Headline bigrams first for strong specificity
        for (i in 0 until (titleTokens.size - 1)) {
            if (features.size >= 5) break
            val bigram = "${titleTokens[i]} ${titleTokens[i + 1]}"
            if (bigram.length <= 36) features.add(bigram)
        }
        // Headline unigrams next
        for (tok in titleTokens) {
            if (features.size >= MAX_FEATURES_PER_NOTIFICATION) break
            features.add(tok)
        }
        // SubText phrase if informative
        val sub = item.subText?.trim()?.lowercase(Locale.ROOT)
        if (!sub.isNullOrBlank() && sub.length in 3..28 && sub != appNameLower) {
            val subTokens = tokenize(sub)
            if (subTokens.isNotEmpty() && subTokens.size <= 3) {
                features.add(subTokens.joinToString(" "))
            }
        }
        // Body unigrams fill remaining budget
        for (tok in bodyTokens) {
            if (features.size >= MAX_FEATURES_PER_NOTIFICATION) break
            features.add(tok)
        }

        return features.toList()
    }

    /**
     * Computes a Bayesian-smoothed, time-decayed engagement affinity for a notification
     * using this app's local learning weights:
     * - Positive value (> +0.25): user tends to OPEN/READ alerts with these phrases
     * - Negative value (< -0.25): user tends to BATCH-ARCHIVE alerts with these phrases as noise
     * - Near 0: insufficient evidence / neutral
     */
    fun computeAffinityScore(
        item: NotificationEntity,
        weightsForApp: Map<String, TokenLearningEntity>,
        nowMs: Long = System.currentTimeMillis(),
    ): Double {
        if (weightsForApp.isEmpty()) return 0.0
        val features = extractFeatures(item)
        if (features.isEmpty()) return 0.0

        var weightedSum = 0.0
        var totalWeight = 0.0

        for (feature in features) {
            val stat = weightsForApp[feature] ?: continue
            val ageMs = (nowMs - stat.lastSeenAt).coerceAtLeast(0L)
            val decay = 0.5.pow(ageMs.toDouble() / DECAY_HALF_LIFE_MS.toDouble())

            val pos = stat.openCount * 2.2 * decay
            val neg = (stat.batchArchiveCount * 1.4 + stat.singleArchiveCount * 0.25) * decay
            val evidence = pos + neg
            if (evidence < 0.35) continue

            // Bigrams are slightly more reliable signals than single words
            val specificityBoost = if (feature.contains(' ')) 1.35 else 1.0
            val smoothed = (pos - neg) / (evidence + PRIOR_STRENGTH)

            weightedSum += smoothed * specificityBoost
            totalWeight += specificityBoost
        }

        return if (totalWeight > 0.0) weightedSum / totalWeight else 0.0
    }

    /**
     * Aggregates a passive triage signal across one or more notifications into updated
     * [TokenLearningEntity] rows ready to persist to Room.
     */
    fun applySignal(
        existingByToken: Map<String, TokenLearningEntity>,
        packageName: String,
        items: List<NotificationEntity>,
        signal: TriageSignal,
        nowMs: Long = System.currentTimeMillis(),
    ): List<TokenLearningEntity> {
        if (items.isEmpty()) return emptyList()

        val updated = existingByToken.toMutableMap()
        val touchedTokens = HashSet<String>()

        for (item in items) {
            val features = extractFeatures(item)
            for (token in features) {
                val prev = updated[token] ?: TokenLearningEntity(
                    packageName = packageName,
                    token = token,
                    openCount = 0,
                    singleArchiveCount = 0,
                    batchArchiveCount = 0,
                    lastSeenAt = nowMs,
                )
                updated[token] = when (signal) {
                    TriageSignal.OPEN -> prev.copy(
                        openCount = (prev.openCount + 1).coerceAtMost(10_000),
                        lastSeenAt = nowMs,
                    )
                    TriageSignal.SINGLE_ARCHIVE -> prev.copy(
                        singleArchiveCount = (prev.singleArchiveCount + 1).coerceAtMost(10_000),
                        lastSeenAt = nowMs,
                    )
                    TriageSignal.BATCH_ARCHIVE -> prev.copy(
                        batchArchiveCount = (prev.batchArchiveCount + 1).coerceAtMost(10_000),
                        lastSeenAt = nowMs,
                    )
                }
                touchedTokens.add(token)
            }
        }

        return touchedTokens.mapNotNull { updated[it] }
    }
}
