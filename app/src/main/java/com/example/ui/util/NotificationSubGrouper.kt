package com.example.ui.util

import android.app.Notification
import com.example.data.local.NotificationEntity
import com.example.data.local.TokenLearningEntity
import java.util.Locale

enum class SubGroupKind {
    // Primary triage-intent buckets (ordered by urgency & reading value)
    ACTION_URGENT,
    BREAKING_LIVE,
    READS,
    DIGEST,
    PROMOS_LOW,
    // Refined sub-cluster & overflow kinds
    CHANNEL,
    OVERFLOW_DATE,
    OVERFLOW_BATCH,
}

data class NotificationSubGroup(
    val key: String,
    val title: String,
    val kind: SubGroupKind,
    val triagePriority: Int,
    val notifications: List<NotificationEntity>,
    val latestPostedAt: Long,
    val earliestPostedAt: Long,
)

data class NotificationSubGroupResult(
    val subGroups: List<NotificationSubGroup>,
    val directNotifications: List<NotificationEntity>,
)

/**
 * Triage-intent-first, 100% private on-device notification sub-grouper.
 *
 * Guarantees:
 * - Triggered when an app accumulates more than [SUBGROUP_TRIGGER_THRESHOLD] (15) notifications.
 * - Every created sub-group has at least [MIN_SUBGROUP_SIZE] (5) notifications (each gets both
 *   a top header and a bottom swipe action bar).
 * - Non-sub-grouped leftover notifications (`directNotifications`) NEVER exceed
 *   [MAX_DIRECT_NOTIFICATIONS] (15) — if leftovers exceed 15, relaxed similarity, day-grouping,
 *   and balanced 5+ triage batches guarantee calm scannability.
 * - Uses passive per-app phrase learning from [NotificationTopicLearner] so recurring topics the
 *   user taps to open float toward Reads, while routinely batch-archived noise sinks into
 *   Digest / Promos & Low Priority.
 */
object NotificationSubGrouper {

    const val SUBGROUP_TRIGGER_THRESHOLD = 15
    const val MIN_SUBGROUP_SIZE = 5
    const val MAX_DIRECT_NOTIFICATIONS = 15

    private const val RECENT_WINDOW_MS = 72L * 60L * 60L * 1000L
    private const val MAX_DOC_FREQ_RATIO = 0.55
    private const val SPLIT_INTENT_THRESHOLD = 12
    private const val STRICT_JACCARD_THRESHOLD = 0.25
    private const val RELAXED_JACCARD_THRESHOLD = 0.16
    private const val MIN_SHARED_STRICT = 2
    private const val AFFINITY_READS_THRESHOLD = 0.26
    private const val AFFINITY_NOISE_THRESHOLD = -0.26

    private enum class TriageIntent(
        val id: String,
        val displayTitle: String,
        val kind: SubGroupKind,
        val priority: Int,
    ) {
        ACTION_URGENT("action_urgent", "Action & Urgent", SubGroupKind.ACTION_URGENT, 0),
        BREAKING_LIVE("breaking_live", "Breaking & Live", SubGroupKind.BREAKING_LIVE, 1),
        READS("reads", "Reads & Deep Dives", SubGroupKind.READS, 2),
        DIGEST("digest", "Digest & Briefings", SubGroupKind.DIGEST, 3),
        PROMOS_LOW("promos_low", "Promos & Low Priority", SubGroupKind.PROMOS_LOW, 4),
    }

    private val ACTION_URGENT_KEYWORDS = listOf(
        "otp", "verification", "verify", "passcode", "2fa", "two-factor", "sign-in", "signed in",
        "login", "log in", "password", "security alert", "suspicious", "one-time", "auth code",
        "unrecognized device", "recovery code", "action required", "urgent",
        "delivered", "out for delivery", "arriving today", "shipped", "dispatched", "courier",
        "order confirmed", "order placed", "pickup ready", "in transit", "package", "tracking",
        "payment", "invoice", "receipt", "charged", "debited", "credited", "refund", "bill due",
        "amount due", "upi", "bank transfer", "autopay", "failed payment", "declined",
        "flight", "boarding pass", "boarding", "gate changed", "delayed", "check-in",
        "your ride", "driver", "arriving in", "train", "irctc",
        "meeting", "calendar", "reminder", "appointment", "starts in", "starting soon",
        "deadline", "due today", "due tomorrow", "invite", "rsvp",
        "sent you a message", "new message", "missed call", "voice message", "direct message",
        "pull request", "build failed", "assigned to", "requested review", "code review",
        "approved", "ticket", "jira", "alert:", "due now",
    )

    private val BREAKING_LIVE_KEYWORDS = listOf(
        "breaking", "just in", "flash", "live now", "live update", "developing", "urgent update",
        "sensex", "nifty", "bank nifty", "tumbles", "surges", "crashes", "plunges", "soars",
        "hits record", "all-time high", "52-week", "closing bell", "opening bell",
        "rbi", "fed ", "rate cut", "rate hike", "repo rate", "monetary policy", "inflation",
        "gdp", "budget", "tariff", "tariffs", "sebi", "ipo", "allotment", "debuts at",
        "q1 results", "q2 results", "q3 results", "q4 results", "quarterly results", "earnings",
        "election", "verdict", "supreme court", "high court", "arrested", "ceasefire",
        "airstrike", "missile", "earthquake", "cyclone", "warning", "heatwave", "outage",
        "data breach", "hack", "wicket", "final", "semi-final", "defeats", "beats",
    )

    private val DIGEST_KEYWORDS = listOf(
        "digest", "daily brief", "morning brief", "evening brief", "weekly wrap", "daily wrap",
        "roundup", "round-up", "recap", "summary", "top stories", "must read", "in case you missed",
        "icymi", "today's top", "week in review", "edition", "issue #", "this week",
        "market wrap", "closing wrap", "morning bell", "daily dose", "news brief",
        "caught up", "catch up", "bulletin", "dispatch", "morning note", "evening note",
        "weekly newsletter", "daily newsletter", "top 5", "top 10", "5 things", "10 things",
    )

    private val PROMO_LOW_KEYWORDS = listOf(
        "sale", "discount", "% off", "coupon", "promo code", "flash deal", "limited time",
        "clearance", "cashback", "free shipping", "exclusive offer", "save up to",
        "special offer", "reward", "voucher", "price drop", "deal of the day", "hurry",
        "last chance", "ends tonight", "don't miss", "unlock", "upgrade", "subscribe",
        "free trial", "poll", "survey", "rate us", "feedback", "recommended for you",
        "trending now", "you might like", "people also", "check out", "popular",
        "liked your", "upvoted", "went live", "suggested", "discover", "webinar",
        "invite friends", "refer", "bonus", "streak", "reminder to read", "quiz",
    )

    private val READS_KEYWORDS = listOf(
        "essay", "deep dive", "analysis", "opinion", "editorial", "interview", "explainer",
        "long read", "feature", "column", "commentary", "how to", "why ", "guide",
        "new post", "published", "thread from", "new note", "substack", "podcast",
        "episode", "research", "case study", "strategy", "framework", "lesson",
        "startup", "funding", "valuation", "acquisition", "ai ", "openai", "gemini",
        "claude", "anthropic", "nvidia", "semiconductor", "chip", "software",
        "mutual fund", "sip", "portfolio", "etf", "index fund", "wealth",
    )

    private val NEWSLETTER_APP_HINTS = listOf(
        "substack", "medium", "beehiiv", "ghost", "newsletter", "digest", "feedly", "pocket",
    )
    private val NEWSLETTER_FROM_REGEX = Regex(
        """(?:new\s+post\s+from|posted\s+in|published\s+by|new\s+note\s+from|new\s+thread\s+from)\s+([A-Za-z0-9 '&._-]{2,32})""",
        RegexOption.IGNORE_CASE,
    )
    private val PREFIX_SPLIT_REGEX = Regex("""\s*(?::|—|–|\s-\s|\||•|·)\s*""")

    fun subGroupIfLarge(
        packageName: String,
        notifications: List<NotificationEntity>,
        sortNewestFirst: Boolean,
        learnedWeightsForApp: Map<String, TokenLearningEntity> = emptyMap(),
    ): NotificationSubGroupResult {
        if (notifications.size <= SUBGROUP_TRIGGER_THRESHOLD) {
            return NotificationSubGroupResult(
                subGroups = emptyList(),
                directNotifications = notifications,
            )
        }

        val appHint = "${packageName.lowercase(Locale.ROOT)} ${notifications.firstOrNull()?.appName?.lowercase(Locale.ROOT).orEmpty()}"
        val isNewsletterApp = NEWSLETTER_APP_HINTS.any { appHint.contains(it) }

        val latestTimestamp = notifications.maxOf { it.postedAt }
        val recentSlice = notifications.filter { (latestTimestamp - it.postedAt) <= RECENT_WINDOW_MS }
        val analysisPool = if (recentSlice.size >= 8) recentSlice else notifications
        val boilerplateTokens = computeBoilerplateTokens(analysisPool)

        val rawSubGroups = mutableListOf<NotificationSubGroup>()
        val assignedIds = HashSet<Long>()

        // Stage 0 (newsletter apps): keep recurring publications (5+) cleanly grouped under their name
        if (isNewsletterApp) {
            val byPub = notifications
                .mapNotNull { item -> extractNewsletterName(item)?.let { pub -> pub to item } }
                .groupBy({ it.first.lowercase(Locale.ROOT) }, { it.second })
            for ((normPub, bucket) in byPub) {
                if (bucket.size >= MIN_SUBGROUP_SIZE) {
                    val display = bucket.firstNotNullOfOrNull { extractNewsletterName(it) }
                        ?: normPub.replaceFirstChar { it.titlecase(Locale.ROOT) }
                    val avgAffinity = if (learnedWeightsForApp.isNotEmpty()) {
                        bucket.map { NotificationTopicLearner.computeAffinityScore(it, learnedWeightsForApp) }.average()
                    } else 0.0
                    val priority = when {
                        avgAffinity >= AFFINITY_READS_THRESHOLD -> TriageIntent.READS.priority
                        avgAffinity <= AFFINITY_NOISE_THRESHOLD -> TriageIntent.DIGEST.priority
                        else -> TriageIntent.READS.priority
                    }
                    rawSubGroups.add(
                        buildSubGroup(
                            packageName = packageName,
                            slug = "pub_${slugify(normPub)}",
                            title = display,
                            kind = SubGroupKind.CHANNEL,
                            triagePriority = priority,
                            items = bucket,
                            sortNewestFirst = sortNewestFirst,
                        )
                    )
                    bucket.forEach { assignedIds.add(it.id) }
                }
            }
        }

        // Stage 1: Classify remaining alerts into the 5 Triage Intents (structural + learned weights)
        val remainingForIntents = notifications.filter { it.id !in assignedIds }
        val intentBuckets = linkedMapOf<TriageIntent, MutableList<NotificationEntity>>()
        for (item in remainingForIntents) {
            val intent = classifyTriageIntent(item, learnedWeightsForApp, isNewsletterApp)
            intentBuckets.getOrPut(intent) { mutableListOf() }.add(item)
        }

        val smallIntentLeftovers = mutableListOf<NotificationEntity>()

        // Stage 2: Split large intent buckets (>= 12) into crisp 5+ multi-word headline phrase clusters
        for ((intent, items) in intentBuckets) {
            if (items.size < MIN_SUBGROUP_SIZE) {
                smallIntentLeftovers.addAll(items)
                continue
            }

            if (items.size >= SPLIT_INTENT_THRESHOLD) {
                val clusters = clusterByHeadlineSimilarity(
                    items = items,
                    boilerplateTokens = boilerplateTokens,
                    jaccardThreshold = STRICT_JACCARD_THRESHOLD,
                    minShared = MIN_SHARED_STRICT,
                )
                val qualifyingClusters = clusters.filter { it.size >= MIN_SUBGROUP_SIZE }
                val remainder = clusters.filter { it.size < MIN_SUBGROUP_SIZE }.flatten()

                if (qualifyingClusters.size >= 2 || (qualifyingClusters.size == 1 && remainder.size >= MIN_SUBGROUP_SIZE)) {
                    var clusterIdx = 0
                    for (cluster in qualifyingClusters) {
                        clusterIdx++
                        val phrase = deriveCrispPhraseLabel(cluster, boilerplateTokens)
                        val title = if (phrase != null) "${intent.displayTitle.substringBefore(" &")} · $phrase" else intent.displayTitle
                        rawSubGroups.add(
                            buildSubGroup(
                                packageName = packageName,
                                slug = "intent_${intent.id}_${clusterIdx}_${slugify(phrase ?: intent.id)}",
                                title = title,
                                kind = intent.kind,
                                triagePriority = intent.priority,
                                items = cluster,
                                sortNewestFirst = sortNewestFirst,
                            )
                        )
                    }
                    if (remainder.size >= MIN_SUBGROUP_SIZE) {
                        rawSubGroups.add(
                            buildSubGroup(
                                packageName = packageName,
                                slug = "intent_${intent.id}_rest",
                                title = intent.displayTitle,
                                kind = intent.kind,
                                triagePriority = intent.priority,
                                items = remainder,
                                sortNewestFirst = sortNewestFirst,
                            )
                        )
                    } else {
                        smallIntentLeftovers.addAll(remainder)
                    }
                } else {
                    rawSubGroups.add(
                        buildSubGroup(
                            packageName = packageName,
                            slug = "intent_${intent.id}",
                            title = intent.displayTitle,
                            kind = intent.kind,
                            triagePriority = intent.priority,
                            items = items,
                            sortNewestFirst = sortNewestFirst,
                        )
                    )
                }
            } else {
                rawSubGroups.add(
                    buildSubGroup(
                        packageName = packageName,
                        slug = "intent_${intent.id}",
                        title = intent.displayTitle,
                        kind = intent.kind,
                        triagePriority = intent.priority,
                        items = items,
                        sortNewestFirst = sortNewestFirst,
                    )
                )
            }
        }

        var directPool = smallIntentLeftovers.toMutableList()

        // Stage 3 — HARD CAP: Ensure directNotifications NEVER exceeds MAX_DIRECT_NOTIFICATIONS (15)
        if (directPool.size > MAX_DIRECT_NOTIFICATIONS) {
            // Overflow Pass 1: Relaxed similarity clustering to pull out additional 5+ coherent sub-groups
            val relaxedClusters = clusterByHeadlineSimilarity(
                items = directPool,
                boilerplateTokens = boilerplateTokens,
                jaccardThreshold = RELAXED_JACCARD_THRESHOLD,
                minShared = 1,
            )
            val newDirect = mutableListOf<NotificationEntity>()
            var extraIdx = 0
            for (cluster in relaxedClusters) {
                if (cluster.size >= MIN_SUBGROUP_SIZE) {
                    extraIdx++
                    val phrase = deriveCrispPhraseLabel(cluster, boilerplateTokens) ?: "Related Topics"
                    rawSubGroups.add(
                        buildSubGroup(
                            packageName = packageName,
                            slug = "relaxed_${extraIdx}_${slugify(phrase)}",
                            title = phrase,
                            kind = SubGroupKind.READS,
                            triagePriority = TriageIntent.READS.priority,
                            items = cluster,
                            sortNewestFirst = sortNewestFirst,
                        )
                    )
                } else {
                    newDirect.addAll(cluster)
                }
            }
            directPool = newDirect
        }

        if (directPool.size > MAX_DIRECT_NOTIFICATIONS) {
            // Overflow Pass 2: Group overflow leftovers by day (keeping 5+ per day as sub-groups)
            val byDate = directPool.groupBy { TimeFormatter.formatDateSectionHeader(it.postedAt) }
            val stillDirect = mutableListOf<NotificationEntity>()
            for ((dateLabel, dayItems) in byDate) {
                if (dayItems.size >= MIN_SUBGROUP_SIZE) {
                    rawSubGroups.add(
                        buildSubGroup(
                            packageName = packageName,
                            slug = "day_${slugify(dateLabel)}",
                            title = "Other · $dateLabel",
                            kind = SubGroupKind.OVERFLOW_DATE,
                            triagePriority = 5,
                            items = dayItems,
                            sortNewestFirst = sortNewestFirst,
                        )
                    )
                } else {
                    stillDirect.addAll(dayItems)
                }
            }
            directPool = stillDirect
        }

        if (directPool.size > MAX_DIRECT_NOTIFICATIONS) {
            // Overflow Pass 3: Partition oldest leftovers into balanced 5+ triage batches so direct <= 15 ALWAYS
            val orderedForBatching = if (sortNewestFirst) {
                directPool.sortedByDescending { it.postedAt }
            } else {
                directPool.sortedBy { it.postedAt }
            }
            val keepDirectCount = (MAX_DIRECT_NOTIFICATIONS).coerceAtMost(orderedForBatching.size)
            val keepDirect = orderedForBatching.take(keepDirectCount)
            val overflow = orderedForBatching.drop(keepDirectCount)

            val batches = mutableListOf<List<NotificationEntity>>()
            var cursor = 0
            while (cursor < overflow.size) {
                val remaining = overflow.size - cursor
                if (remaining < MIN_SUBGROUP_SIZE && batches.isNotEmpty()) {
                    val last = batches.removeAt(batches.lastIndex)
                    batches.add(last + overflow.subList(cursor, overflow.size))
                    break
                } else if (remaining <= MAX_DIRECT_NOTIFICATIONS) {
                    batches.add(overflow.subList(cursor, overflow.size))
                    break
                } else {
                    val chunkSize = 10.coerceAtMost(remaining - MIN_SUBGROUP_SIZE)
                    batches.add(overflow.subList(cursor, cursor + chunkSize))
                    cursor += chunkSize
                }
            }

            // If overflow itself was < 5, pull enough items from keepDirect so the overflow batch stays >= 5
            if (batches.size == 1 && batches[0].size < MIN_SUBGROUP_SIZE) {
                val needed = MIN_SUBGROUP_SIZE - batches[0].size
                val adjustedDirect = keepDirect.dropLast(needed)
                val adjustedBatch = keepDirect.takeLast(needed) + batches[0]
                rawSubGroups.add(
                    buildSubGroup(
                        packageName = packageName,
                        slug = "batch_1",
                        title = "Earlier to Triage",
                        kind = SubGroupKind.OVERFLOW_BATCH,
                        triagePriority = 6,
                        items = adjustedBatch,
                        sortNewestFirst = sortNewestFirst,
                    )
                )
                directPool = adjustedDirect.toMutableList()
            } else {
                batches.forEachIndexed { idx, batchItems ->
                    val label = if (batches.size == 1) "Earlier to Triage" else "Earlier to Triage · ${idx + 1}"
                    rawSubGroups.add(
                        buildSubGroup(
                            packageName = packageName,
                            slug = "batch_${idx + 1}",
                            title = label,
                            kind = SubGroupKind.OVERFLOW_BATCH,
                            triagePriority = 6,
                            items = batchItems,
                            sortNewestFirst = sortNewestFirst,
                        )
                    )
                }
                directPool = keepDirect.toMutableList()
            }
        }

        val sortedDirect = if (sortNewestFirst) {
            directPool.sortedByDescending { it.postedAt }
        } else {
            directPool.sortedBy { it.postedAt }
        }

        val sortedSubGroups = rawSubGroups.sortedWith(
            compareBy<NotificationSubGroup> { it.triagePriority }
                .thenByDescending { if (sortNewestFirst) it.latestPostedAt else -it.earliestPostedAt }
        )

        return NotificationSubGroupResult(
            subGroups = sortedSubGroups,
            directNotifications = sortedDirect,
        )
    }

    private fun classifyTriageIntent(
        item: NotificationEntity,
        learnedWeightsForApp: Map<String, TokenLearningEntity>,
        isNewsletterApp: Boolean,
    ): TriageIntent {
        val channelLower = item.channelId?.lowercase(Locale.ROOT).orEmpty()
        val combinedText = buildString {
            append(item.title)
            append(' ')
            append(item.bigText ?: item.text)
            if (!item.subText.isNullOrBlank()) {
                append(' ')
                append(item.subText)
            }
        }.lowercase(Locale.ROOT)

        var actionScore = scoreKeywords(combinedText, channelLower, ACTION_URGENT_KEYWORDS)
        var breakingScore = scoreKeywords(combinedText, channelLower, BREAKING_LIVE_KEYWORDS)
        var digestScore = scoreKeywords(combinedText, channelLower, DIGEST_KEYWORDS)
        var promoScore = scoreKeywords(combinedText, channelLower, PROMO_LOW_KEYWORDS)
        var readsScore = scoreKeywords(combinedText, channelLower, READS_KEYWORDS)

        when (item.category) {
            Notification.CATEGORY_EVENT,
            Notification.CATEGORY_REMINDER,
            Notification.CATEGORY_MESSAGE,
            Notification.CATEGORY_CALL,
            Notification.CATEGORY_ALARM,
            Notification.CATEGORY_ERROR,
            Notification.CATEGORY_SYSTEM -> actionScore += 4
            Notification.CATEGORY_PROMO,
            Notification.CATEGORY_RECOMMENDATION,
            Notification.CATEGORY_SOCIAL -> promoScore += 4
            else -> Unit
        }

        if (isNewsletterApp) {
            readsScore += 2
        }

        // Apply passive on-device learned affinity (boosts Reads when opened, Digest/Promo when batch-archived)
        val affinity = NotificationTopicLearner.computeAffinityScore(item, learnedWeightsForApp)
        if (affinity >= AFFINITY_READS_THRESHOLD) {
            readsScore += (affinity * 6.0).toInt().coerceIn(2, 5)
        } else if (affinity <= AFFINITY_NOISE_THRESHOLD) {
            val penalty = (-affinity * 6.0).toInt().coerceIn(2, 5)
            digestScore += penalty
            promoScore += (penalty - 1).coerceAtLeast(1)
        }

        val scored = listOf(
            TriageIntent.ACTION_URGENT to actionScore,
            TriageIntent.BREAKING_LIVE to breakingScore,
            TriageIntent.PROMOS_LOW to promoScore,
            TriageIntent.DIGEST to digestScore,
            TriageIntent.READS to readsScore,
        )

        val winner = scored.maxByOrNull { it.second }
        return if (winner != null && winner.second >= 2) {
            winner.first
        } else if (isNewsletterApp) {
            TriageIntent.READS
        } else {
            // Default un-matched headlines to Digest so urgent/action alerts stay sharp and clean
            TriageIntent.DIGEST
        }
    }

    private fun scoreKeywords(text: String, channel: String, keywords: List<String>): Int {
        var score = 0
        for (kw in keywords) {
            if (containsPhrase(text, kw)) {
                score += if (kw.contains(' ')) 4 else 2
                if (score >= 10) break
            }
        }
        if (channel.isNotBlank()) {
            for (kw in keywords) {
                if (!kw.contains(' ') && kw.length >= 4 && channel.contains(kw)) {
                    score += 2
                    break
                }
            }
        }
        return score
    }

    private fun containsPhrase(haystack: String, phrase: String): Boolean {
        val trimmed = phrase.trim()
        if (trimmed.isEmpty()) return false
        val idx = haystack.indexOf(trimmed)
        if (idx < 0) return false
        if (trimmed.contains(' ') || trimmed.contains('%') || trimmed.contains('#')) return true
        val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        val endIdx = idx + trimmed.length
        val afterOk = endIdx >= haystack.length || !haystack[endIdx].isLetterOrDigit()
        return beforeOk && afterOk
    }

    private fun computeBoilerplateTokens(items: List<NotificationEntity>): Set<String> {
        if (items.size < 6) return emptySet()
        val docFreq = mutableMapOf<String, Int>()
        for (item in items) {
            val features = NotificationTopicLearner.extractFeatures(item)
                .filterNot { it.contains(' ') }
                .toSet()
            for (tok in features) {
                docFreq[tok] = (docFreq[tok] ?: 0) + 1
            }
        }
        val threshold = (items.size * MAX_DOC_FREQ_RATIO).toInt().coerceAtLeast(4)
        return docFreq.filterValues { it >= threshold }.keys
    }

    private fun clusterByHeadlineSimilarity(
        items: List<NotificationEntity>,
        boilerplateTokens: Set<String>,
        jaccardThreshold: Double,
        minShared: Int,
    ): List<List<NotificationEntity>> {
        val featureSets = items.associate { it.id to NotificationTopicLearner.extractFeatures(it, boilerplateTokens).toSet() }
        val clusters = mutableListOf<MutableList<NotificationEntity>>()
        val clusterFeatures = mutableListOf<MutableSet<String>>()

        for (item in items) {
            val features = featureSets[item.id].orEmpty()
            if (features.isEmpty()) {
                clusters.add(mutableListOf(item))
                clusterFeatures.add(mutableSetOf())
                continue
            }

            var bestIdx = -1
            var bestScore = 0.0

            for (i in clusters.indices) {
                val ref = clusterFeatures[i]
                if (ref.isEmpty()) continue
                val shared = features.count { it in ref }
                if (shared < minShared) continue
                val union = features.size + ref.size - shared
                val jaccard = if (union > 0) shared.toDouble() / union else 0.0
                if (jaccard >= jaccardThreshold && jaccard > bestScore) {
                    bestScore = jaccard
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                clusters[bestIdx].add(item)
                clusterFeatures[bestIdx].addAll(features)
            } else {
                clusters.add(mutableListOf(item))
                clusterFeatures.add(features.toMutableSet())
            }
        }

        return clusters
    }

    /**
     * Picks a crisp, readable cluster label preferring recurring multi-word headline phrases
     * (bigrams) over vague single words.
     */
    private fun deriveCrispPhraseLabel(
        cluster: List<NotificationEntity>,
        boilerplateTokens: Set<String>,
    ): String? {
        val phraseCounts = mutableMapOf<String, Int>()
        for (item in cluster) {
            val unique = NotificationTopicLearner.extractFeatures(item, boilerplateTokens).toSet()
            for (feature in unique) {
                phraseCounts[feature] = (phraseCounts[feature] ?: 0) + 1
            }
        }

        val bestBigram = phraseCounts.entries
            .filter { it.key.contains(' ') && it.value >= 2 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key.length })
            .firstOrNull()

        if (bestBigram != null) {
            return bestBigram.key.split(' ')
                .joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.ROOT) } }
        }

        val topWords = phraseCounts.entries
            .filter { !it.key.contains(' ') && it.value >= 2 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key.length })
            .take(2)
            .map { it.key.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) } }

        return topWords.takeIf { it.isNotEmpty() }?.joinToString(" & ")
    }

    private fun extractNewsletterName(item: NotificationEntity): String? {
        val sub = item.subText?.trim()
        if (!sub.isNullOrBlank() && sub.length in 2..32 && !sub.equals(item.appName, ignoreCase = true)) {
            return sub
        }
        val title = item.title.trim()
        NEWSLETTER_FROM_REGEX.find(title)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.length in 2..32 }?.let {
            return it
        }
        val text = item.bigText ?: item.text
        NEWSLETTER_FROM_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.length in 2..32 }?.let {
            return it
        }
        val prefixParts = title.split(PREFIX_SPLIT_REGEX, limit = 2)
        if (prefixParts.size >= 2) {
            val cand = prefixParts[0].trim()
            if (cand.length in 2..28 && !cand.equals(item.appName, ignoreCase = true) && !cand.equals("new post", ignoreCase = true)) {
                return cand
            }
        }
        return null
    }

    private fun buildSubGroup(
        packageName: String,
        slug: String,
        title: String,
        kind: SubGroupKind,
        triagePriority: Int,
        items: List<NotificationEntity>,
        sortNewestFirst: Boolean,
    ): NotificationSubGroup {
        val sorted = if (sortNewestFirst) {
            items.sortedByDescending { it.postedAt }
        } else {
            items.sortedBy { it.postedAt }
        }
        return NotificationSubGroup(
            key = "$packageName::$slug",
            title = title,
            kind = kind,
            triagePriority = triagePriority,
            notifications = sorted,
            latestPostedAt = sorted.maxOf { it.postedAt },
            earliestPostedAt = sorted.minOf { it.postedAt },
        )
    }

    private fun slugify(value: String): String {
        return value.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(28)
            .ifBlank { "topic" }
    }
}
