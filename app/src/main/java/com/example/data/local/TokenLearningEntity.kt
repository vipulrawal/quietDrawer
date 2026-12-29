package com.example.data.local

import androidx.room.Entity
import androidx.room.Index

/**
 * Strictly local, private per-app phrase learning weights populated passively from
 * user triage behavior (tapping to open vs. single swipe vs. batch sub-group/group archive).
 *
 * Never transmitted over the network, never exported into source code, and capped per app
 * so storage stays tiny on-device.
 */
@Entity(
    tableName = "app_token_learning",
    primaryKeys = ["packageName", "token"],
    indices = [
        Index(value = ["packageName", "lastSeenAt"]),
    ],
)
data class TokenLearningEntity(
    val packageName: String,
    val token: String,
    val openCount: Int = 0,
    val singleArchiveCount: Int = 0,
    val batchArchiveCount: Int = 0,
    val lastSeenAt: Long,
)
