package com.example.lrecconverter.persistence.room

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface AttemptDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIgnore(entity: AttemptEntity): Long

    @Update
    fun update(entity: AttemptEntity): Int

    @Query("SELECT * FROM attempts WHERE attemptId = :attemptId LIMIT 1")
    fun getByAttemptId(attemptId: String): AttemptEntity?

    @Query("SELECT COALESCE(MAX(sequenceOrder), 0) FROM attempts")
    fun maxSequenceOrder(): Long

    @Query("SELECT COALESCE(MAX(revision), 0) FROM attempts")
    fun maxRevision(): Long

    @Query("SELECT * FROM attempts ORDER BY sequenceOrder DESC LIMIT :limit")
    fun loadRecentDesc(limit: Int): List<AttemptEntity>

    @Query("SELECT * FROM attempts WHERE state = :state ORDER BY sequenceOrder ASC LIMIT 1")
    fun findFirstByStateAsc(state: String): AttemptEntity?

    @Query("DELETE FROM attempts WHERE attemptId = :attemptId")
    fun deleteByAttemptId(attemptId: String): Int

    /**
     * Prunes only terminal history records beyond [keepLimit], never pending/in-flight work.
     */
    @Query(
        """
        DELETE FROM attempts
        WHERE state IN ('succeeded', 'failed', 'cancelled')
          AND attemptId NOT IN (
            SELECT attemptId FROM attempts
            WHERE state IN ('succeeded', 'failed', 'cancelled')
            ORDER BY sequenceOrder DESC
            LIMIT :keepLimit
          )
        """,
    )
    fun pruneOldTerminalRecords(keepLimit: Int): Int
}
