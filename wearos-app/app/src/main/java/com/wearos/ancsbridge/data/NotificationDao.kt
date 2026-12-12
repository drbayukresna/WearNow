package com.wearos.ancsbridge.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface NotificationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(notification: NotificationEntity): Long

    @Query("SELECT * FROM notifications ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentNotificationsFlow(limit: Int = 50): Flow<List<NotificationEntity>>

    @Query("SELECT * FROM notifications ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentNotifications(limit: Int = 50): List<NotificationEntity>

    @Query("SELECT * FROM notifications WHERE appIdentifier = :appId ORDER BY timestamp DESC")
    suspend fun getNotificationsByApp(appId: String): List<NotificationEntity>

    @Query("DELETE FROM notifications WHERE id NOT IN (SELECT id FROM notifications ORDER BY timestamp DESC LIMIT :keepCount)")
    suspend fun trimOldNotifications(keepCount: Int = 100)

    @Query("DELETE FROM notifications WHERE appIdentifier = :appId")
    suspend fun deleteByApp(appId: String)

    @Query("DELETE FROM notifications WHERE uid = :uid")
    suspend fun deleteByUid(uid: Long)

    @Query("DELETE FROM notifications WHERE appIdentifier = :appId AND title = :title")
    suspend fun deleteByConversation(appId: String, title: String)

    @Query("DELETE FROM notifications")
    suspend fun clearAll()
}
