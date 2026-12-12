# Room
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# Keep models & entities
-keep class com.wearos.ancsbridge.WearBridgeFileProvider { *; }
-keep class com.wearos.ancsbridge.model.** { *; }
-keep class com.wearos.ancsbridge.data.** { *; }
-keep class com.wearos.ancsbridge.health.** { *; }
-keep class com.wearos.ancsbridge.ancs.** { *; }
-keep class com.wearos.ancsbridge.web.** { *; }
-keep class com.wearos.ancsbridge.whatsapp.** { *; }
-keep class com.wearos.ancsbridge.ui.** { *; }
-keep class com.wearos.ancsbridge.viewmodel.** { *; }
-keep class com.wearos.ancsbridge.ams.** { *; }
-keep class com.wearos.ancsbridge.ble.** { *; }
-keep class com.wearos.ancsbridge.complication.** { *; }
-keep class com.wearos.ancsbridge.tile.** { *; }

# WhatsApp Multi-Device Tether & Signal & Wire & BouncyCastle
-keep class space.pitchstone.tether.** { *; }
-dontwarn space.pitchstone.tether.**
-keep class org.whispersystems.** { *; }
-dontwarn org.whispersystems.**
-keep class org.bouncycastle.crypto.** { *; }
-keep class org.bouncycastle.jcajce.** { *; }
-keep class org.bouncycastle.jce.** { *; }
-keep class org.bouncycastle.util.** { *; }
-dontwarn org.bouncycastle.**
-keep class com.squareup.wire.** { *; }
-dontwarn com.squareup.wire.**

# ZXing QR Code Engine
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
