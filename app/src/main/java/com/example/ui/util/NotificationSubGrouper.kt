package com.example.ui.util

import android.app.Notification
import com.example.data.local.NotificationEntity
import java.util.Locale

enum class SubGroupKind {
    MARKETS,
    EARNINGS_IPO,
    ECONOMY,
    PERSONAL_FINANCE,
    CRYPTO,
    BUSINESS,
    TECH_AI,
    SPORTS,
    POLITICS_WORLD,
    ENTERTAINMENT,
    SCIENCE_CLIMATE,
    SECURITY,
    ORDERS,
    PAYMENTS,
    TRAVEL,
    CALENDAR,
    PROMOTIONS,
    NEWS,
    WORK,
    HEALTH,
    SOCIAL,
    MESSAGES,
    SYSTEM,
    CHANNEL,
    SENDER,
    SIMILAR,
    OTHER,
}

data class NotificationSubGroup(
    val key: String,
    val title: String,
    val kind: SubGroupKind,
    val notifications: List<NotificationEntity>,
    val latestPostedAt: Long,
    val earliestPostedAt: Long,
)

data class NotificationSubGroupResult(
    val subGroups: List<NotificationSubGroup>,
    val directNotifications: List<NotificationEntity>,
)

/**
 * Private, on-device notification sub-grouper triggered when an app accumulates more than
 * [SUBGROUP_TRIGGER_THRESHOLD] notifications.
 *
 * Tuned for high-volume news, finance, and newsletter apps (e.g., Inshorts, Moneycontrol,
 * Substack) as well as messaging/shopping/work apps. Analyzes the accumulated notifications
 * (especially the recent 72-hour window) using newsletter/author extraction, domain-specific
 * topic lexicons, notification metadata (`category`, `channelId`, `subText`), and TF-IDF-style
 * boilerplate-filtered content similarity — 100% locally with zero network calls.
 */
object NotificationSubGrouper {

    const val SUBGROUP_TRIGGER_THRESHOLD = 15
    const val MIN_SUBGROUP_SIZE = 5

    private const val RECENT_WINDOW_MS = 72L * 60L * 60L * 1000L // 3 days
    private const val MIN_SIMILARITY_CLUSTER_JACCARD = 0.24
    private const val MIN_SHARED_RARE_TOKENS = 2
    private const val MAX_TOPIC_TOKENS_PER_ITEM = 20
    private const val MAX_DOC_FREQ_RATIO = 0.55 // Ignore app-wide boilerplate words appearing in >55% of alerts
    private const val LARGE_BUCKET_SPLIT_THRESHOLD = 12

    private data class ThemeRule(
        val id: String,
        val title: String,
        val kind: SubGroupKind,
        val channelKeywords: List<String>,
        val contentKeywords: List<String>,
        val categories: Set<String> = emptySet(),
    )

    private val THEME_RULES = listOf(
        // High-precision finance, markets, & news themes (checked BEFORE any generic news/business catch-all)
        ThemeRule(
            id = "markets",
            title = "Markets & Stocks",
            kind = SubGroupKind.MARKETS,
            channelKeywords = listOf("market", "stock", "sensex", "nifty", "equity", "trading", "commodity", "forex"),
            contentKeywords = listOf(
                "sensex", "nifty", "nifty 50", "bank nifty", "bse", "nse", "stock", "stocks",
                "share price", "shares", "equities", "equity", "nasdaq", "dow jones", "s&p",
                "wall street", "bullish", "bearish", "rally", "slump", "tumbles", "surges",
                "hits record high", "all-time high", "52-week high", "52-week low", "brokerage",
                "target price", "buy rating", "sell rating", "midcap", "smallcap", "bluechip",
                "fii", "dii", "crude oil", "gold price", "silver price", "rupee", "forex",
                "market close", "closing bell", "opening bell", "intraday", "derivative",
                "commodity", "multibagger", "futures", "options",
            ),
        ),
        ThemeRule(
            id = "earnings_ipo",
            title = "Earnings & IPOs",
            kind = SubGroupKind.EARNINGS_IPO,
            channelKeywords = listOf("ipo", "earning", "result", "dividend"),
            contentKeywords = listOf(
                "ipo", "gmp", "grey market", "subscription status", "allotment", "listing gain",
                "debuts at", "q1 results", "q2 results", "q3 results", "q4 results",
                "quarterly results", "earnings", "net profit", "profit rises", "profit falls",
                "revenue rises", "ebitda", "dividend", "buyback", "bonus share", "stock split",
                "yoy", "qoq", "guidance",
            ),
        ),
        ThemeRule(
            id = "economy",
            title = "Economy & Policy",
            kind = SubGroupKind.ECONOMY,
            channelKeywords = listOf("economy", "macro", "policy", "rbi", "fed", "budget", "tax"),
            contentKeywords = listOf(
                "rbi", "federal reserve", "fed rate", "inflation", "cpi", "wpi", "gdp",
                "repo rate", "rate cut", "rate hike", "interest rate", "monetary policy",
                "budget", "tariff", "tariffs", "income tax", "gst", "sebi", "central bank",
                "fiscal deficit", "recession", "trade war", "trade deal", "economy", "economic",
                "unemployment", "jobs report", "treasury", "bond yield", "exports", "imports",
                "customs duty", "subsidy",
            ),
        ),
        ThemeRule(
            id = "personal_finance",
            title = "Mutual Funds & Finance",
            kind = SubGroupKind.PERSONAL_FINANCE,
            channelKeywords = listOf("mutual", "sip", "wealth", "personal finance", "fund", "insurance", "loan"),
            contentKeywords = listOf(
                "mutual fund", "mutual funds", "sip", "etf", "index fund", "nav", "portfolio",
                "credit card", "home loan", "personal loan", "emi", "fixed deposit", "fd rate",
                "ppf", "nps", "epfo", "pf balance", "insurance", "health insurance", "term plan",
                "itr", "tax saving", "retirement", "wealth", "savings account",
            ),
        ),
        ThemeRule(
            id = "crypto",
            title = "Crypto & Web3",
            kind = SubGroupKind.CRYPTO,
            channelKeywords = listOf("crypto", "bitcoin", "web3", "blockchain"),
            contentKeywords = listOf(
                "bitcoin", "btc", "ethereum", "eth", "crypto", "cryptocurrency", "blockchain",
                "solana", "altcoin", "stablecoin", "defi", "web3", "binance", "coinbase",
            ),
        ),
        ThemeRule(
            id = "business",
            title = "Business & Startups",
            kind = SubGroupKind.BUSINESS,
            channelKeywords = listOf("business", "startup", "corporate", "company", "venture"),
            contentKeywords = listOf(
                "startup", "startups", "funding", "raises", "raised", "series a", "series b",
                "series c", "valuation", "unicorn", "acquisition", "acquires", "acquired",
                "merger", "ceo", "founder", "co-founder", "layoff", "layoffs", "job cuts",
                "venture capital", "private equity", "stake", "partnership", "expansion",
                "manufacturing", "retail giant", "airline", "automaker", "revenue",
            ),
        ),
        ThemeRule(
            id = "tech_ai",
            title = "Tech & AI",
            kind = SubGroupKind.TECH_AI,
            channelKeywords = listOf("tech", "ai", "technology", "gadget", "science"),
            contentKeywords = listOf(
                "ai", "artificial intelligence", "openai", "chatgpt", "gpt", "gemini", "claude",
                "anthropic", "llm", "nvidia", "semiconductor", "chip", "chips", "tsmc", "intel",
                "apple", "iphone", "macbook", "google", "pixel", "android", "microsoft", "meta",
                "amazon", "aws", "tesla", "spacex", "cybersecurity", "hack", "data breach",
                "robot", "humanoid", "data center", "cloud", "software", "smartphone", "launch",
                "gadget", "5g", "telecom", "app store", "qualcomm",
            ),
        ),
        ThemeRule(
            id = "sports",
            title = "Sports & Cricket",
            kind = SubGroupKind.SPORTS,
            channelKeywords = listOf("sport", "cricket", "ipl", "football", "score"),
            contentKeywords = listOf(
                "cricket", "ipl", "wpl", "bcci", "icc", "test match", "odi", "t20", "world cup",
                "wicket", "century", "kohli", "rohit", "bumrah", "dhoni", "batting", "bowling",
                "football", "soccer", "premier league", "champions league", "la liga", "fifa",
                "nba", "nfl", "formula 1", "f1", "tennis", "wimbledon", "us open", "grand slam",
                "olympics", "badminton", "hockey", "medal", "beats", "defeats", "wins title",
                "coach", "captain", "tournament", "semi-final", "final",
            ),
        ),
        ThemeRule(
            id = "politics_world",
            title = "Politics & World",
            kind = SubGroupKind.POLITICS_WORLD,
            channelKeywords = listOf("politic", "world", "national", "global", "india", "international"),
            contentKeywords = listOf(
                "election", "elections", "vote", "voter", "parliament", "lok sabha", "rajya sabha",
                "senate", "congress", "white house", "president", "prime minister", "modi", "trump",
                "biden", "minister", "cabinet", "government", "govt", "supreme court", "high court",
                "verdict", "judge", "police", "arrested", "probe", "lawsuit", "protest", "strike",
                "war", "ceasefire", "military", "army", "missile", "airstrike", "border",
                "ukraine", "russia", "china", "israel", "gaza", "iran", "pakistan", "diplomacy",
                "sanctions", "summit", "nato", "united nations", "visa", "immigration", "foreign",
            ),
        ),
        ThemeRule(
            id = "entertainment",
            title = "Entertainment & Culture",
            kind = SubGroupKind.ENTERTAINMENT,
            channelKeywords = listOf("entertain", "movie", "bollywood", "hollywood", "culture", "lifestyle"),
            contentKeywords = listOf(
                "movie", "film", "cinema", "box office", "trailer", "teaser", "netflix", "prime video",
                "hotstar", "ott", "web series", "actor", "actress", "director", "bollywood",
                "hollywood", "music", "album", "song", "concert", "oscar", "grammy", "celebrity",
                "wedding", "divorce", "season", "episode", "show", "viral", "reel",
            ),
        ),
        ThemeRule(
            id = "science_climate",
            title = "Science & Weather",
            kind = SubGroupKind.SCIENCE_CLIMATE,
            channelKeywords = listOf("science", "space", "weather", "climate", "environment", "auto"),
            contentKeywords = listOf(
                "space", "nasa", "isro", "rocket", "satellite", "astronaut", "mars", "moon",
                "asteroid", "telescope", "climate", "weather", "rain", "rainfall", "monsoon",
                "cyclone", "storm", "heatwave", "cold wave", "flood", "earthquake", "air quality",
                "aqi", "pollution", "renewable", "solar", "electric vehicle", "ev battery",
                "research", "scientists", "discovery", "fossil", "species",
            ),
        ),
        // Core non-news utility themes
        ThemeRule(
            id = "security",
            title = "Security & Codes",
            kind = SubGroupKind.SECURITY,
            channelKeywords = listOf("security", "otp", "auth", "verify", "2fa", "login", "alert"),
            contentKeywords = listOf(
                "otp", "verification", "verify", "passcode", "2fa", "two-factor",
                "sign-in", "signed in", "login", "log in", "password", "suspicious",
                "security alert", "one-time", "auth code", "confirm your identity",
                "verification code", "unrecognized device", "recovery code",
            ),
        ),
        ThemeRule(
            id = "orders",
            title = "Orders & Deliveries",
            kind = SubGroupKind.ORDERS,
            channelKeywords = listOf("order", "ship", "deliver", "track", "package", "logistics"),
            contentKeywords = listOf(
                "delivered", "shipped", "out for delivery", "tracking", "package",
                "order confirmed", "order placed", "shipment", "arriving", "courier",
                "dispatched", "in transit", "parcel", "pickup ready", "order #",
                "delivery update", "expected delivery",
            ),
        ),
        ThemeRule(
            id = "payments",
            title = "Payments & Bills",
            kind = SubGroupKind.PAYMENTS,
            channelKeywords = listOf("payment", "billing", "invoice", "transaction", "bank", "receipt"),
            contentKeywords = listOf(
                "payment", "invoice", "receipt", "charged", "transaction", "refund",
                "statement", "deposit", "withdrawal", "credited", "debited", "balance",
                "bill due", "amount due", "upi", "bank transfer", "wire transfer",
                "subscription", "renewal", "autopay", "payroll", "salary", "payout",
            ),
        ),
        ThemeRule(
            id = "travel",
            title = "Travel & Rides",
            kind = SubGroupKind.TRAVEL,
            channelKeywords = listOf("travel", "flight", "ride", "trip", "booking", "hotel"),
            contentKeywords = listOf(
                "flight", "boarding", "boarding pass", "gate", "hotel", "check-in",
                "reservation", "your ride", "driver", "arriving in", "itinerary",
                "delayed", "airport", "train", "irctc", "cab", "shuttle", "airline",
            ),
        ),
        ThemeRule(
            id = "calendar",
            title = "Calendar & Reminders",
            kind = SubGroupKind.CALENDAR,
            channelKeywords = listOf("calendar", "event", "reminder", "meeting", "schedule", "appointment"),
            contentKeywords = listOf(
                "meeting", "calendar", "reminder", "appointment", "starts in",
                "starting soon", "invite", "rsvp", "schedule", "deadline", "due today",
                "due tomorrow", "webinar", "standup", "call with", "event reminder",
            ),
            categories = setOf(Notification.CATEGORY_EVENT, Notification.CATEGORY_REMINDER),
        ),
        ThemeRule(
            id = "work",
            title = "Work & Tasks",
            kind = SubGroupKind.WORK,
            channelKeywords = listOf("pr", "pull_request", "issue", "ticket", "jira", "task", "ci", "deploy", "review", "work"),
            contentKeywords = listOf(
                "pull request", "merged", "commit", "build failed", "build passed",
                "deployment", "deploy", "issue", "ticket", "jira", "assigned to",
                "code review", "requested review", "pipeline", "workflow", "approved",
                "sprint", "task assigned", "action required", "ci ",
            ),
        ),
        ThemeRule(
            id = "health",
            title = "Health & Fitness",
            kind = SubGroupKind.HEALTH,
            channelKeywords = listOf("health", "fitness", "workout", "sleep", "medication", "step"),
            contentKeywords = listOf(
                "workout", "steps", "calories", "heart rate", "sleep score",
                "medication", "dose", "lab result", "prescription", "goal reached",
                "hydration", "run summary", "active minutes", "activity goal", "vaccine",
                "hospital", "doctor", "cancer", "diabetes",
            ),
        ),
        ThemeRule(
            id = "promotions",
            title = "Promotions & Deals",
            kind = SubGroupKind.PROMOTIONS,
            channelKeywords = listOf("promo", "marketing", "offer", "deal", "sale", "discount", "recommend"),
            contentKeywords = listOf(
                "sale", "discount", "% off", "coupon", "promo code", "flash deal",
                "limited time", "clearance", "cashback", "free shipping", "exclusive offer",
                "save up to", "special offer", "reward", "voucher", "unsubscribe", "price drop",
                "deal of the day",
            ),
            categories = setOf(Notification.CATEGORY_PROMO, Notification.CATEGORY_RECOMMENDATION),
        ),
        ThemeRule(
            id = "social",
            title = "Social & Activity",
            kind = SubGroupKind.SOCIAL,
            channelKeywords = listOf("social", "like", "comment", "follow", "mention", "reaction", "activity"),
            contentKeywords = listOf(
                "liked your", "commented on", "replied to your", "tagged you",
                "mentioned you", "started following", "new follower", "friend request",
                "reacted to", "shared your", "went live", "new story", "new reel",
                "upvoted", "reposted", "retweeted",
            ),
            categories = setOf(Notification.CATEGORY_SOCIAL),
        ),
        ThemeRule(
            id = "messages",
            title = "Messages & Chats",
            kind = SubGroupKind.MESSAGES,
            channelKeywords = listOf("message", "chat", "dm", "direct", "conversation", "sms", "text"),
            contentKeywords = listOf(
                "sent you a message", "new message", "sent a message", "missed call",
                "voice message", "sent a photo", "sent a video", "direct message",
            ),
            categories = setOf(Notification.CATEGORY_MESSAGE),
        ),
        ThemeRule(
            id = "system",
            title = "Account & System",
            kind = SubGroupKind.SYSTEM,
            channelKeywords = listOf("system", "backup", "sync", "download", "upload", "storage", "account"),
            contentKeywords = listOf(
                "backup complete", "backup failed", "storage almost full", "sync complete",
                "download complete", "upload complete", "terms of service", "privacy policy",
                "app update", "software update", "permission", "account update",
            ),
            categories = setOf(Notification.CATEGORY_SYSTEM, Notification.CATEGORY_ERROR, Notification.CATEGORY_STATUS),
        ),
    )

    private val NEWSLETTER_APP_HINTS = listOf("substack", "medium", "beehiiv", "ghost", "newsletter", "digest", "feedly", "flipboard")
    private val NEWS_MEDIA_APP_HINTS = listOf(
        "inshorts", "moneycontrol", "economictimes", "livemint", "mint", "bloomberg",
        "reuters", "cnbc", "ndtv", "bbc", "nyt", "wsj", "guardian", "news", "times",
        "hindu", "hindustantimes", "financial", "yahoo finance", "investing", "seeking alpha",
    )

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "your", "you", "are", "was", "were",
        "have", "has", "had", "not", "but", "what", "all", "can", "her", "his", "our", "out",
        "one", "two", "new", "now", "how", "who", "did", "get", "got", "may", "will", "just",
        "into", "over", "more", "some", "been", "than", "then", "them", "they", "their", "about",
        "also", "when", "where", "which", "would", "could", "should", "there", "here", "only",
        "sent", "tap", "open", "view", "click", "read", "see", "check", "update", "updates",
        "notification", "notifications", "message", "messages", "today", "yesterday", "ago",
        "http", "https", "www", "com", "org", "net", "app", "via", "post", "posts", "story",
        "stories", "news", "breaking", "latest", "report", "reports", "says", "said", "amid",
        "after", "before", "under", "week", "month", "year", "years", "crore", "lakh", "million",
        "billion", "percent", "watch", "live", "know", "why", "full", "share", "more", "here",
        "newsletter", "digest", "edition", "issue", "daily", "weekly", "morning", "evening",
        "inshorts", "moneycontrol", "substack", "re", "fw", "fwd",
    )

    private val TOKEN_SPLIT_REGEX = Regex("""[^a-z0-9]+""")
    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val PREFIX_SPLIT_REGEX = Regex("""\s*(?::|—|–|\s-\s|\||•|·|\()\s*""")
    private val NEWSLETTER_FROM_REGEX = Regex(
        """(?:new\s+post\s+from|posted\s+in|published\s+by|new\s+note\s+from|new\s+thread\s+from)\s+([A-Za-z0-9 '&._-]{2,32})""",
        RegexOption.IGNORE_CASE,
    )

    fun subGroupIfLarge(
        packageName: String,
        notifications: List<NotificationEntity>,
        sortNewestFirst: Boolean,
    ): NotificationSubGroupResult {
        if (notifications.size <= SUBGROUP_TRIGGER_THRESHOLD) {
            return NotificationSubGroupResult(
                subGroups = emptyList(),
                directNotifications = notifications,
            )
        }

        val appHint = "${packageName.lowercase(Locale.ROOT)} ${notifications.firstOrNull()?.appName?.lowercase(Locale.ROOT).orEmpty()}"
        val isNewsletterApp = NEWSLETTER_APP_HINTS.any { appHint.contains(it) }
        val isNewsMediaApp = NEWS_MEDIA_APP_HINTS.any { appHint.contains(it) }

        // Compute boilerplate tokens across the app's accumulated history (biasing toward the last 3 days)
        // so generic app words ("Tap to read", "Breaking", publication banners) never confuse clustering.
        val latestTimestamp = notifications.maxOf { it.postedAt }
        val recentSlice = notifications.filter { (latestTimestamp - it.postedAt) <= RECENT_WINDOW_MS }
        val analysisPool = if (recentSlice.size >= 8) recentSlice else notifications
        val boilerplateTokens = computeBoilerplateTokens(analysisPool)

        val result = mutableListOf<NotificationSubGroup>()
        val assignedIds = HashSet<Long>()

        // Stage 0 (for Substack / newsletter apps): Group repeat newsletters / publications first
        // so e.g. 5 issues from the same publication always cluster together under its name.
        if (isNewsletterApp) {
            val byPub = notifications
                .mapNotNull { item -> extractNewsletterName(item)?.let { pub -> pub to item } }
                .groupBy({ it.first.lowercase(Locale.ROOT) }, { it.second })
            for ((normPub, bucket) in byPub) {
                if (bucket.size >= 2) {
                    val display = bucket.firstNotNullOfOrNull { extractNewsletterName(it) }
                        ?: normPub.replaceFirstChar { it.titlecase(Locale.ROOT) }
                    result.add(
                        buildSubGroup(
                            packageName = packageName,
                            slug = "pub_${slugify(normPub)}",
                            title = display,
                            kind = SubGroupKind.CHANNEL,
                            items = bucket,
                            sortNewestFirst = sortNewestFirst,
                        )
                    )
                    bucket.forEach { assignedIds.add(it.id) }
                }
            }
        }

        val remainingForThemes = notifications.filter { it.id !in assignedIds }
        val themeBuckets = linkedMapOf<String, MutableList<NotificationEntity>>()
        val themeMeta = mutableMapOf<String, Pair<String, SubGroupKind>>()
        val uncategorized = mutableListOf<NotificationEntity>()

        // Stage 1: Classify into specific topic/theme buckets (Markets, IPOs, Economy, Tech & AI, Sports, etc.)
        for (item in remainingForThemes) {
            val matchedRule = matchBestThemeRule(item)
            if (matchedRule != null) {
                themeBuckets.getOrPut(matchedRule.id) { mutableListOf() }.add(item)
                themeMeta[matchedRule.id] = matchedRule.title to matchedRule.kind
            } else {
                uncategorized.add(item)
            }
        }

        val singletons = mutableListOf<NotificationEntity>()

        // Stage 2: Split any large bucket (>= 8 items) further by sub-topic / entity / author similarity
        // so 15 "Markets & Stocks" or 14 "Tech & AI" alerts over 2-3 days become crisp digestible clusters.
        for ((ruleId, items) in themeBuckets) {
            val (title, kind) = themeMeta[ruleId] ?: continue
            if (items.size == 1) {
                singletons.add(items.first())
                continue
            }
            if (items.size >= LARGE_BUCKET_SPLIT_THRESHOLD) {
                val innerSplit = clusterByContextAndSimilarity(
                    packageName = packageName,
                    items = items,
                    sortNewestFirst = sortNewestFirst,
                    boilerplateTokens = boilerplateTokens,
                    fallbackTitle = title,
                    fallbackKind = kind,
                    keyPrefix = "split_$ruleId",
                    isNewsMediaApp = isNewsMediaApp || isNewsletterApp,
                )
                if (innerSplit.size >= 2) {
                    result.addAll(innerSplit)
                } else {
                    result.add(buildSubGroup(packageName, "theme_$ruleId", title, kind, items, sortNewestFirst))
                }
            } else {
                result.add(buildSubGroup(packageName, "theme_$ruleId", title, kind, items, sortNewestFirst))
            }
        }

        // Stage 3: Cluster uncategorized items + lone singletons by subText/author/content similarity
        val remainder = uncategorized + singletons
        if (remainder.isNotEmpty()) {
            val fallbackTitle = when {
                isNewsletterApp -> "Other newsletters"
                isNewsMediaApp -> "Other stories"
                else -> "Other updates"
            }
            val fallbackKind = if (isNewsMediaApp || isNewsletterApp) SubGroupKind.NEWS else SubGroupKind.OTHER
            val similarityClusters = clusterByContextAndSimilarity(
                packageName = packageName,
                items = remainder,
                sortNewestFirst = sortNewestFirst,
                boilerplateTokens = boilerplateTokens,
                fallbackTitle = fallbackTitle,
                fallbackKind = fallbackKind,
                keyPrefix = "ctx",
                isNewsMediaApp = isNewsMediaApp || isNewsletterApp,
            )
            // Keep the catch-all fallback tagged OTHER so it always sorts to the bottom
            val normalizedClusters = similarityClusters.map { sg ->
                if (sg.title == fallbackTitle) sg.copy(kind = SubGroupKind.OTHER) else sg
            }
            result.addAll(normalizedClusters)
        }

        // If everything collapsed into just 1 group, force a similarity split across all notifications
        val candidates = if (result.size <= 1) {
            val forced = clusterByContextAndSimilarity(
                packageName = packageName,
                items = notifications,
                sortNewestFirst = sortNewestFirst,
                boilerplateTokens = boilerplateTokens,
                fallbackTitle = if (isNewsMediaApp || isNewsletterApp) "Other stories" else "Other updates",
                fallbackKind = SubGroupKind.OTHER,
                keyPrefix = "sim",
                isNewsMediaApp = isNewsMediaApp || isNewsletterApp,
            )
            if (forced.size >= 2) forced else result
        } else {
            result
        }

        // Only keep meaningful topics with MIN_SUBGROUP_SIZE (5+) notifications as sub-groups.
        // Smaller clusters (< 5) and generic catch-all buckets stay directly inside the main app group.
        val qualifyingSubGroups = mutableListOf<NotificationSubGroup>()
        val directIds = HashSet<Long>()

        for (candidate in candidates) {
            if (candidate.kind != SubGroupKind.OTHER && candidate.notifications.size >= MIN_SUBGROUP_SIZE) {
                qualifyingSubGroups.add(candidate)
            } else {
                candidate.notifications.forEach { directIds.add(it.id) }
            }
        }

        if (qualifyingSubGroups.isEmpty()) {
            return NotificationSubGroupResult(
                subGroups = emptyList(),
                directNotifications = notifications,
            )
        }

        val directItems = notifications.filter { it.id in directIds }
        val sortedDirect = if (sortNewestFirst) {
            directItems.sortedByDescending { it.postedAt }
        } else {
            directItems.sortedBy { it.postedAt }
        }

        return NotificationSubGroupResult(
            subGroups = sortSubGroups(qualifyingSubGroups, sortNewestFirst),
            directNotifications = sortedDirect,
        )
    }

    private fun computeBoilerplateTokens(items: List<NotificationEntity>): Set<String> {
        if (items.size < 6) return emptySet()
        val docFreq = mutableMapOf<String, Int>()
        for (item in items) {
            val uniqueTokens = extractRawTokens(item)
            for (tok in uniqueTokens) {
                docFreq[tok] = (docFreq[tok] ?: 0) + 1
            }
        }
        val threshold = (items.size * MAX_DOC_FREQ_RATIO).toInt().coerceAtLeast(4)
        return docFreq.filterValues { it >= threshold }.keys
    }

    private fun matchBestThemeRule(item: NotificationEntity): ThemeRule? {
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

        var bestRule: ThemeRule? = null
        var bestScore = 0

        for (rule in THEME_RULES) {
            var score = 0

            for (kw in rule.contentKeywords) {
                if (containsPhrase(combinedText, kw)) {
                    score += if (kw.contains(' ')) 4 else 3
                    if (score >= 9) break
                }
            }

            if (channelLower.isNotBlank()) {
                for (ck in rule.channelKeywords) {
                    if (channelLower.contains(ck)) {
                        score += 2
                        break
                    }
                }
            }

            if (item.category != null && item.category in rule.categories) {
                score += 1
            }

            if (score > bestScore) {
                bestScore = score
                bestRule = rule
            }
        }

        return if (bestScore >= 1) bestRule else null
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

    private fun clusterByContextAndSimilarity(
        packageName: String,
        items: List<NotificationEntity>,
        sortNewestFirst: Boolean,
        boilerplateTokens: Set<String>,
        fallbackTitle: String,
        fallbackKind: SubGroupKind,
        keyPrefix: String,
        isNewsMediaApp: Boolean,
    ): List<NotificationSubGroup> {
        val groups = mutableListOf<NotificationSubGroup>()
        val assignedIds = HashSet<Long>()

        // 1. Group by informative subText (e.g. Substack publication, Slack #channel, email account)
        val bySubText = items
            .filter { !it.subText.isNullOrBlank() }
            .groupBy { it.subText!!.trim().lowercase(Locale.ROOT) }
        for ((normSub, bucket) in bySubText) {
            if (bucket.size >= 2 && normSub.length in 2..36 && normSub != bucket.first().appName.lowercase(Locale.ROOT)) {
                val label = bucket.first().subText!!.trim()
                groups.add(
                    buildSubGroup(
                        packageName = packageName,
                        slug = "${keyPrefix}_ch_${slugify(normSub)}",
                        title = label,
                        kind = SubGroupKind.CHANNEL,
                        items = bucket,
                        sortNewestFirst = sortNewestFirst,
                    )
                )
                bucket.forEach { assignedIds.add(it.id) }
            }
        }

        // 2. Group by shared sender/newsletter/topic prefix in title
        val afterSubText = items.filter { it.id !in assignedIds }
        val byPrefix = afterSubText
            .mapNotNull { item -> extractSenderOrTopicPrefix(item, isNewsMediaApp)?.let { prefix -> prefix to item } }
            .groupBy({ it.first.lowercase(Locale.ROOT) }, { it.second })

        for ((normPrefix, bucket) in byPrefix) {
            if (bucket.size >= 2) {
                val displayTitle = bucket.firstNotNullOfOrNull { extractSenderOrTopicPrefix(it, isNewsMediaApp) }
                    ?: normPrefix.replaceFirstChar { it.titlecase(Locale.ROOT) }
                groups.add(
                    buildSubGroup(
                        packageName = packageName,
                        slug = "${keyPrefix}_sender_${slugify(normPrefix)}",
                        title = displayTitle,
                        kind = SubGroupKind.SENDER,
                        items = bucket,
                        sortNewestFirst = sortNewestFirst,
                    )
                )
                bucket.forEach { assignedIds.add(it.id) }
            }
        }

        // 3. Greedy TF-IDF/boilerplate-filtered Jaccard content similarity clustering
        val remaining = items.filter { it.id !in assignedIds }
        val tokenSets = remaining.associate { it.id to extractContentTokens(it, boilerplateTokens) }
        val clusters = mutableListOf<MutableList<NotificationEntity>>()
        val clusterTokens = mutableListOf<MutableSet<String>>()

        for (item in remaining) {
            val tokens = tokenSets[item.id].orEmpty()
            if (tokens.isEmpty()) {
                clusters.add(mutableListOf(item))
                clusterTokens.add(mutableSetOf())
                continue
            }

            var bestIdx = -1
            var bestScore = 0.0

            for (i in clusters.indices) {
                val refTokens = clusterTokens[i]
                if (refTokens.isEmpty()) continue
                val sharedCount = tokens.count { it in refTokens }
                if (sharedCount < MIN_SHARED_RARE_TOKENS) continue
                val unionCount = tokens.size + refTokens.size - sharedCount
                val jaccard = if (unionCount > 0) sharedCount.toDouble() / unionCount else 0.0
                if (jaccard >= MIN_SIMILARITY_CLUSTER_JACCARD && jaccard > bestScore) {
                    bestScore = jaccard
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                clusters[bestIdx].add(item)
                clusterTokens[bestIdx].addAll(tokens)
            } else {
                clusters.add(mutableListOf(item))
                clusterTokens.add(tokens.toMutableSet())
            }
        }

        val leftovers = mutableListOf<NotificationEntity>()
        var simCounter = 0
        for (cluster in clusters) {
            if (cluster.size >= 2) {
                val label = deriveClusterLabel(cluster, tokenSets)
                simCounter++
                groups.add(
                    buildSubGroup(
                        packageName = packageName,
                        slug = "${keyPrefix}_sim_${simCounter}_${slugify(label)}",
                        title = label,
                        kind = SubGroupKind.SIMILAR,
                        items = cluster,
                        sortNewestFirst = sortNewestFirst,
                    )
                )
            } else {
                leftovers.addAll(cluster)
            }
        }

        if (leftovers.isNotEmpty()) {
            groups.add(
                buildSubGroup(
                    packageName = packageName,
                    slug = "${keyPrefix}_other",
                    title = fallbackTitle,
                    kind = fallbackKind,
                    items = leftovers,
                    sortNewestFirst = sortNewestFirst,
                )
            )
        }

        return groups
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

    private fun extractSenderOrTopicPrefix(item: NotificationEntity, isNewsMediaApp: Boolean): String? {
        val rawTitle = item.title.trim()
        if (rawTitle.isBlank() || rawTitle.equals(item.appName, ignoreCase = true)) return null

        val parts = rawTitle.split(PREFIX_SPLIT_REGEX, limit = 2)
        // On news apps, require an explicit delimiter (`:`, `-`, `|`, `•`) so full unique headlines
        // aren't treated as sender names, and keep length bounded.
        if (isNewsMediaApp && parts.size < 2) return null

        val candidate = if (parts.size >= 2) parts[0].trim() else rawTitle
        if (candidate.length !in 2..28) return null
        if (candidate.all { it.isDigit() || !it.isLetter() }) return null
        val lower = candidate.lowercase(Locale.ROOT)
        if (lower == item.appName.lowercase(Locale.ROOT)) return null
        if (lower in setOf("breaking", "breaking news", "just in", "alert", "update", "new post", "watch")) {
            return null
        }
        return candidate
    }

    private fun extractRawTokens(item: NotificationEntity): Set<String> {
        val raw = buildString {
            append(item.title)
            append(' ')
            append(item.bigText ?: item.text)
            if (!item.subText.isNullOrBlank()) {
                append(' ')
                append(item.subText)
            }
        }
        val withoutUrls = URL_REGEX.replace(raw, " ").lowercase(Locale.ROOT)
        val appNameLower = item.appName.lowercase(Locale.ROOT)
        val result = linkedSetOf<String>()
        for (tok in withoutUrls.split(TOKEN_SPLIT_REGEX)) {
            if (tok.length < 3 || tok.length > 24) continue
            if (tok.all { it.isDigit() }) continue
            if (tok in STOP_WORDS) continue
            if (tok == appNameLower) continue
            result.add(tok)
        }
        return result
    }

    private fun extractContentTokens(
        item: NotificationEntity,
        boilerplateTokens: Set<String>,
    ): Set<String> {
        val result = linkedSetOf<String>()
        for (tok in extractRawTokens(item)) {
            if (tok in boilerplateTokens) continue
            result.add(tok)
            if (result.size >= MAX_TOPIC_TOKENS_PER_ITEM) break
        }
        return result
    }

    private fun deriveClusterLabel(
        cluster: List<NotificationEntity>,
        tokenSets: Map<Long, Set<String>>,
    ): String {
        val counts = mutableMapOf<String, Int>()
        for (item in cluster) {
            val tokens = tokenSets[item.id].orEmpty()
            for (tok in tokens) {
                counts[tok] = (counts[tok] ?: 0) + 1
            }
        }
        val topWords = counts.entries
            .filter { it.value >= 2 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key.length })
            .take(2)
            .map { it.key.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) } }

        return if (topWords.isNotEmpty()) {
            topWords.joinToString(" · ")
        } else {
            "Related"
        }
    }

    private fun buildSubGroup(
        packageName: String,
        slug: String,
        title: String,
        kind: SubGroupKind,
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
            notifications = sorted,
            latestPostedAt = sorted.maxOf { it.postedAt },
            earliestPostedAt = sorted.minOf { it.postedAt },
        )
    }

    private fun sortSubGroups(
        subGroups: List<NotificationSubGroup>,
        sortNewestFirst: Boolean,
    ): List<NotificationSubGroup> {
        val otherGroups = subGroups.filter { it.kind == SubGroupKind.OTHER }
        val namedGroups = subGroups.filter { it.kind != SubGroupKind.OTHER }
        val sortedNamed = if (sortNewestFirst) {
            namedGroups.sortedByDescending { it.latestPostedAt }
        } else {
            namedGroups.sortedBy { it.earliestPostedAt }
        }
        return sortedNamed + otherGroups
    }

    private fun slugify(value: String): String {
        return value.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(28)
            .ifBlank { "topic" }
    }
}
