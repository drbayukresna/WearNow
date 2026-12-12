package com.wearos.ancsbridge.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "notifications")
data class NotificationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val uid: Long,
    val appIdentifier: String,
    val appDisplayName: String,
    val title: String,
    val message: String,
    val categoryId: Int,
    val timestamp: Long = System.currentTimeMillis()
)
