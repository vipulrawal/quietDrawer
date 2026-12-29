package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TokenLearningDao {

    @Query("SELECT * FROM app_token_learning")
    fun observeAll(): Flow<List<TokenLearningEntity>>

    @Query("SELECT * FROM app_token_learning WHERE packageName = :packageName")
    suspend fun getForPackage(packageName: String): List<TokenLearningEntity>

    @Query("SELECT * FROM app_token_learning WHERE packageName = :packageName AND token IN (:tokens)")
    suspend fun getByTokens(packageName: String, tokens: List<String>): List<TokenLearningEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<TokenLearningEntity>)

    @Query(
        """
        DELETE FROM app_token_learning
        WHERE packageName = :packageName
          AND token NOT IN (
              SELECT token FROM app_token_learning
              WHERE packageName = :packageName
              ORDER BY (openCount * 3 + batchArchiveCount * 2 + singleArchiveCount) DESC, lastSeenAt DESC
              LIMIT :keepLimit
          )
        """
    )
    suspend fun prunePackage(packageName: String, keepLimit: Int = 300)

    @Query("DELETE FROM app_token_learning")
    suspend fun clearAll()
}
