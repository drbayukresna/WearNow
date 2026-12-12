package com.wearos.ancsbridge.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.times
import androidx.wear.compose.material3.Text
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ancs.AppIconManager
import com.wearos.ancsbridge.ancs.AppIconMapper
import com.wearos.ancsbridge.ancs.AvatarManager
import com.wearos.ancsbridge.ancs.NotificationActionReceiver
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.HapticManager
import com.wearos.ancsbridge.ui.theme.AncsBridgeTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Payload representing an incoming notification to be displayed with
 * Apple Watch (watchOS) Short-Look -> Long-Look fluid choreography.
 */
data class AppleWatchAlertPayload(
    val uid: Long,
    val appIdentifier: String,
    val appName: String,
    val title: String,
    val subtitle: String?,
    val message: String,
    val timestamp: Long,
    val categoryId: Int,
    val brandColorInt: Int,
    val isCommunicationApp: Boolean,
    val positiveActionLabel: String? = null,
    val negativeActionLabel: String? = null,
    val avatarBitmap: Bitmap? = null,
    val mediaBitmap: Bitmap? = null,
    val animationNonce: Long = System.nanoTime()
)

/**
 * Full-screen translucent overlay activity that renders notifications with
 * authentic Apple Watch (watchOS 10/11) visual design and two-stage spring animation:
 *
 * 1. Short Look: Dimmed radial brand backdrop + Hero Icon/Avatar spring entrance + centered Sender & App Name.
 * 2. Long Look Morph: Hero Icon smoothly shrinks & glides onto the top sash of a frosted dark glass platter
 *    while message details & watchOS capsule action buttons unfurl underneath.
 */
class AppleWatchNotificationActivity : ComponentActivity() {

    companion object {
        const val ACTION_DISMISS_UID = "com.wearos.ancsbridge.DISMISS_APPLE_WATCH_OVERLAY"
        const val EXTRA_UID = "extra_uid"
        const val EXTRA_APP_ID = "extra_app_id"
        const val EXTRA_APP_NAME = "extra_app_name"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SUBTITLE = "extra_subtitle"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_TIMESTAMP = "extra_timestamp"
        const val EXTRA_CATEGORY_ID = "extra_category_id"
        const val EXTRA_BRAND_COLOR = "extra_brand_color"
        const val EXTRA_IS_COMM = "extra_is_comm"
        const val EXTRA_POS_LABEL = "extra_pos_label"
        const val EXTRA_NEG_LABEL = "extra_neg_label"
        const val EXTRA_NONCE = "extra_nonce"

        @Volatile
        var isShowing: Boolean = false
            private set

        private val _activePayload = MutableStateFlow<AppleWatchAlertPayload?>(null)
        val activePayload: StateFlow<AppleWatchAlertPayload?> = _activePayload.asStateFlow()

        fun publishPayload(payload: AppleWatchAlertPayload) {
            _activePayload.value = payload
        }

        fun createIntent(context: Context, payload: AppleWatchAlertPayload): Intent {
            return Intent(context, AppleWatchNotificationActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
                putExtra(EXTRA_UID, payload.uid)
                putExtra(EXTRA_APP_ID, payload.appIdentifier)
                putExtra(EXTRA_APP_NAME, payload.appName)
                putExtra(EXTRA_TITLE, payload.title)
                putExtra(EXTRA_SUBTITLE, payload.subtitle)
                putExtra(EXTRA_MESSAGE, payload.message)
                putExtra(EXTRA_TIMESTAMP, payload.timestamp)
                putExtra(EXTRA_CATEGORY_ID, payload.categoryId)
                putExtra(EXTRA_BRAND_COLOR, payload.brandColorInt)
                putExtra(EXTRA_IS_COMM, payload.isCommunicationApp)
                putExtra(EXTRA_POS_LABEL, payload.positiveActionLabel)
                putExtra(EXTRA_NEG_LABEL, payload.negativeActionLabel)
                putExtra(EXTRA_NONCE, payload.animationNonce)
            }
        }
    }

    private val dismissReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_DISMISS_UID) {
                val targetUid = intent.getLongExtra(EXTRA_UID, -1L)
                val currentUid = _activePayload.value?.uid ?: -1L
                if (targetUid == -1L || targetUid == currentUid) {
                    finishSilently()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        disableSystemTransition()
        super.onCreate(savedInstanceState)
        isShowing = true

        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        try {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.requestDismissKeyguard(this, null)
        } catch (_: Exception) {}

        syncPayloadFromIntent(intent)

        val filter = IntentFilter(ACTION_DISMISS_UID)
        registerReceiver(dismissReceiver, filter, RECEIVER_NOT_EXPORTED)

        setContent {
            AncsBridgeTheme {
                val payload by activePayload.collectAsState()
                val current = payload
                if (current == null) {
                    LaunchedEffect(Unit) { finishSilently() }
                } else {
                    AppleWatchNotificationOverlay(
                        payload = current,
                        onPositiveAction = {
                            triggerAncsAction(current.uid, AncsConstants.ACTION_POSITIVE)
                            finishSilently()
                        },
                        onNegativeAction = {
                            triggerAncsAction(current.uid, AncsConstants.ACTION_NEGATIVE)
                            finishSilently()
                        },
                        onDismissBanner = {
                            finishSilently()
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        disableSystemTransition()
        super.onNewIntent(intent)
        setIntent(intent)
        syncPayloadFromIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        isShowing = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onPause() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    override fun onDestroy() {
        isShowing = false
        try {
            unregisterReceiver(dismissReceiver)
        } catch (_: IllegalArgumentException) {}
        super.onDestroy()
    }

    private fun syncPayloadFromIntent(intent: Intent?) {
        if (intent == null) return
        val intentUid = intent.getLongExtra(EXTRA_UID, Long.MIN_VALUE)
        if (intentUid == Long.MIN_VALUE) return

        val intentNonce = intent.getLongExtra(EXTRA_NONCE, 0L)
        val existing = _activePayload.value
        if (existing != null && existing.uid == intentUid && existing.animationNonce == intentNonce) {
            return
        }

        val appId = intent.getStringExtra(EXTRA_APP_ID) ?: "com.apple.MobileSMS"
        val appName = intent.getStringExtra(EXTRA_APP_NAME) ?: "Notification"
        val title = intent.getStringExtra(EXTRA_TITLE) ?: appName
        val subtitle = intent.getStringExtra(EXTRA_SUBTITLE)
        val message = intent.getStringExtra(EXTRA_MESSAGE) ?: ""
        val timestamp = intent.getLongExtra(EXTRA_TIMESTAMP, System.currentTimeMillis())
        val categoryId = intent.getIntExtra(EXTRA_CATEGORY_ID, 0)
        val brandColor = intent.getIntExtra(
            EXTRA_BRAND_COLOR,
            AppIconMapper.getBrandColor(appId, categoryId)
        )
        val isComm = intent.getBooleanExtra(
            EXTRA_IS_COMM,
            AvatarManager.isCommunicationApp(appId, categoryId)
        )

        val resolvedIcon = if (isComm) {
            AvatarManager.getAvatar(this, appId, subtitle ?: title, subtitle, categoryId)
        } else {
            AppIconManager.getAppIcon(this, appId, categoryId)
        }

        _activePayload.value = AppleWatchAlertPayload(
            uid = intentUid,
            appIdentifier = appId,
            appName = appName,
            title = title,
            subtitle = subtitle,
            message = message,
            timestamp = timestamp,
            categoryId = categoryId,
            brandColorInt = brandColor,
            isCommunicationApp = isComm,
            positiveActionLabel = intent.getStringExtra(EXTRA_POS_LABEL),
            negativeActionLabel = intent.getStringExtra(EXTRA_NEG_LABEL),
            avatarBitmap = resolvedIcon,
            mediaBitmap = if (existing?.uid == intentUid) existing.mediaBitmap else null,
            animationNonce = if (intentNonce != 0L) intentNonce else System.nanoTime()
        )
    }

    private fun triggerAncsAction(uid: Long, actionId: Int) {
        if (uid < 0L) return
        val serviceIntent = Intent(this, AncsService::class.java).apply {
            action = AncsService.ACTION_PERFORM_NOTIFICATION_ACTION
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_UID, uid)
            putExtra(AncsService.EXTRA_ACTION_ID, actionId)
        }
        startService(serviceIntent)
    }

    private fun finishSilently() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        finish()
        disableSystemTransition()
    }

    private fun disableSystemTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}

@Composable
fun AppleWatchNotificationOverlay(
    payload: AppleWatchAlertPayload,
    onPositiveAction: () -> Unit,
    onNegativeAction: () -> Unit,
    onDismissBanner: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val focusRequester = remember { FocusRequester() }

    val iconBitmap = remember(payload.animationNonce, payload.uid) {
        payload.avatarBitmap ?: if (payload.isCommunicationApp) {
            AvatarManager.getAvatar(
                context,
                payload.appIdentifier,
                payload.subtitle ?: payload.title,
                payload.subtitle,
                payload.categoryId
            )
        } else {
            AppIconManager.getAppIcon(context, payload.appIdentifier, payload.categoryId)
        }
    }

    val accentColor = remember(payload.brandColorInt) {
        val raw = Color(payload.brandColorInt)
        // Ensure dark brand colors (e.g. Threads #000000) still have visible watchOS accent legibility
        val luma = 0.299f * raw.red + 0.587f * raw.green + 0.114f * raw.blue
        if (luma < 0.18f) Color(0xFF60A5FA) else raw
    }

    // Animation channels keyed by animationNonce so rapid new messages replay cleanly
    val backdropAlpha = remember(payload.animationNonce) { Animatable(0f) }
    val heroScale = remember(payload.animationNonce) { Animatable(0.24f) }
    val heroAlpha = remember(payload.animationNonce) { Animatable(0f) }
    val haloProgress = remember(payload.animationNonce) { Animatable(0f) }
    val shortTextProgress = remember(payload.animationNonce) { Animatable(0f) }
    val morphProgress = remember(payload.animationNonce) { Animatable(0f) }
    val exitProgress = remember(payload.animationNonce) { Animatable(0f) }

    var skipToLongLookRequested by remember(payload.animationNonce) { mutableStateOf(false) }
    var isExiting by remember(payload.animationNonce) { mutableStateOf(false) }
    var lastUserInteractionMs by remember(payload.animationNonce) { mutableStateOf(System.currentTimeMillis()) }
    var dragOffsetY by remember(payload.animationNonce) { mutableFloatStateOf(0f) }

    fun triggerSmoothExit(afterExit: () -> Unit) {
        if (isExiting) return
        isExiting = true
        coroutineScope.launch {
            exitProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
            )
            afterExit()
        }
    }

    // Keep focus on rotary crown/bezel
    LaunchedEffect(payload.animationNonce) {
        scrollState.scrollTo(0)
        try {
            focusRequester.requestFocus()
        } catch (_: Exception) {}
    }

    // Track scroll interactions so auto-dismiss never interrupts reading
    LaunchedEffect(scrollState.value, scrollState.isScrollInProgress) {
        if (scrollState.isScrollInProgress || scrollState.value > 0) {
            lastUserInteractionMs = System.currentTimeMillis()
        }
    }

    // Stage 1 (Short Look) -> Stage 2 (Long Look) choreography
    LaunchedEffect(payload.animationNonce) {
        // Stage 1: Backdrop + Hero Icon bouncy spring + Halo pulse + Short Look title
        launch {
            backdropAlpha.animateTo(1f, tween(210, easing = FastOutSlowInEasing))
        }
        launch {
            heroAlpha.animateTo(1f, tween(140))
        }
        launch {
            heroScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.64f,
                    stiffness = 380f
                )
            )
        }
        launch {
            haloProgress.animateTo(1f, tween(720, easing = FastOutSlowInEasing))
        }
        launch {
            delay(85)
            shortTextProgress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = 320f
                )
            )
        }

        // Hold Short Look briefly (~650ms), unless user taps to expand immediately
        val shortLookStart = System.currentTimeMillis()
        while (System.currentTimeMillis() - shortLookStart < 650L && !skipToLongLookRequested) {
            delay(30)
        }

        // Stage 2: Fluid Morph from Short Look into watchOS Long Look Frosted Platter
        lastUserInteractionMs = System.currentTimeMillis()
        morphProgress.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = 0.82f,
                stiffness = 250f
            )
        )

        // Stage 3: Auto-hide once user has finished reading (3.5s idle timeout)
        while (!isExiting) {
            delay(250)
            val idleMs = System.currentTimeMillis() - lastUserInteractionMs
            if (!scrollState.isScrollInProgress && idleMs >= 3_500L) {
                triggerSmoothExit(onDismissBanner)
                break
            }
        }
    }

    val nowClockText = remember(payload.animationNonce) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
    }
    val notifTimeText = remember(payload.timestamp) {
        val diffSec = (System.currentTimeMillis() - payload.timestamp) / 1000L
        if (diffSec in -120..90) {
            "SEKARANG"
        } else {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(payload.timestamp))
        }
    }

    val morph = morphProgress.value.coerceIn(0f, 1f)
    val exit = exitProgress.value.coerceIn(0f, 1f)
    val dragDismissProgress = (dragOffsetY / with(density) { 110.dp.toPx() }).coerceIn(0f, 1f)
    val combinedBackdropAlpha = backdropAlpha.value * (1f - exit) * (1f - dragDismissProgress * 0.65f)

    val iconShape = if (payload.isCommunicationApp) CircleShape else RoundedCornerShape(percent = 24)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onRotaryScrollEvent { event ->
                lastUserInteractionMs = System.currentTimeMillis()
                if (morph > 0.6f) {
                    coroutineScope.launch {
                        val consumed = scrollState.scrollBy(event.verticalScrollPixels)
                        if (kotlin.math.abs(consumed) > 2f) {
                            HapticManager.playBezelTick(context)
                        }
                    }
                    true
                } else {
                    skipToLongLookRequested = true
                    true
                }
            }
            .focusRequester(focusRequester)
            .focusable()
            .pointerInput(payload.animationNonce) {
                detectVerticalDragGestures(
                    onDragStart = {
                        lastUserInteractionMs = System.currentTimeMillis()
                    },
                    onDragEnd = {
                        if (dragOffsetY > with(density) { 52.dp.toPx() }) {
                            HapticManager.playBezelTick(context)
                            triggerSmoothExit(onDismissBanner)
                        } else {
                            dragOffsetY = 0f
                        }
                    },
                    onDragCancel = {
                        dragOffsetY = 0f
                    },
                    onVerticalDrag = { change, dragAmount ->
                        lastUserInteractionMs = System.currentTimeMillis()
                        if (scrollState.value == 0 && (dragAmount > 0f || dragOffsetY > 0f)) {
                            change.consume()
                            dragOffsetY = (dragOffsetY + dragAmount).coerceAtLeast(0f)
                        }
                    }
                )
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                lastUserInteractionMs = System.currentTimeMillis()
                if (morph < 0.25f) {
                    skipToLongLookRequested = true
                }
            }
    ) {
        val screenHeight: Dp = maxHeight
        val screenWidth: Dp = maxWidth

        // 1. OLED Dark Frosted Backdrop + watchOS Ambient Brand Aura at Top
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = combinedBackdropAlpha }
                .background(Color(0xF0000000))
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.28f),
                            accentColor.copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        center = Offset(
                            x = with(density) { (screenWidth / 2f).toPx() },
                            y = with(density) { (screenHeight * 0.16f).toPx() }
                        ),
                        radius = with(density) { (screenWidth * 0.78f).toPx() }
                    )
                )
        )

        // Content container that moves together on swipe-down or exit animation
        Box(
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(0, dragOffsetY.roundToInt()) }
                .graphicsLayer {
                    val exitScale = 1f - (0.12f * exit)
                    scaleX = exitScale
                    scaleY = exitScale
                    alpha = 1f - exit
                    translationY = with(density) { (16.dp * exit).toPx() }
                }
        ) {
            // 2. watchOS 12-o'clock Time Indicator (fades in during Long Look)
            Text(
                text = nowClockText,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xCCF2F2F7),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 5.dp)
                    .graphicsLayer {
                        alpha = ((morph - 0.35f) / 0.65f).coerceIn(0f, 1f)
                    }
            )

            // 3. Stage 2: Long Look Scrollable Frosted Glass Platter & Capsule Buttons
            if (morph > 0.04f) {
                val platterReveal = ((morph - 0.08f) / 0.92f).coerceIn(0f, 1f)
                val actionsReveal = ((morph - 0.32f) / 0.68f).coerceIn(0f, 1f)

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState)
                        .padding(
                            top = 24.dp,
                            bottom = 28.dp,
                            start = 13.dp,
                            end = 13.dp
                        )
                ) {
                    Box(
                        contentAlignment = Alignment.TopCenter,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Frosted Dark Glass Platter (unfurling from top docked icon sash)
                        val platterTopColor = lerp(Color(0xF526272B), accentColor, 0.14f)
                        val platterMidColor = Color(0xF51C1C1E)
                        val platterBotColor = Color(0xF5151517)

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 18.dp)
                                .graphicsLayer {
                                    alpha = platterReveal
                                    val s = 0.84f + (0.16f * platterReveal)
                                    scaleX = s
                                    scaleY = s
                                    transformOrigin = TransformOrigin(0.5f, 0.04f)
                                    translationY = with(density) { ((1f - platterReveal) * 18.dp).toPx() }
                                }
                                .clip(RoundedCornerShape(22.dp))
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(platterTopColor, platterMidColor, platterBotColor)
                                    )
                                )
                                .border(
                                    width = 0.8.dp,
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            Color.White.copy(alpha = 0.22f),
                                            Color.White.copy(alpha = 0.05f)
                                        )
                                    ),
                                    shape = RoundedCornerShape(22.dp)
                                )
                                .padding(
                                    top = 22.dp,
                                    bottom = 12.dp,
                                    start = 12.dp,
                                    end = 12.dp
                                )
                        ) {
                            // App Header & Timestamp Row
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = payload.appName.uppercase(Locale.getDefault()),
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp,
                                    color = accentColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = " • $notifTimeText",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF8E8E93),
                                    maxLines = 1
                                )
                            }

                            Spacer(modifier = Modifier.height(3.dp))

                            // Sender / Notification Title
                            Text(
                                text = payload.title,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                            )

                            // Optional Group Sender Subtitle
                            if (!payload.subtitle.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = payload.subtitle,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accentColor,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            // Message Body
                            if (payload.message.isNotBlank()) {
                                Spacer(modifier = Modifier.height(5.dp))
                                val isLongMessage = payload.message.length > 65 || payload.message.contains('\n')
                                Text(
                                    text = payload.message,
                                    fontSize = 13.sp,
                                    lineHeight = 17.sp,
                                    fontWeight = FontWeight.Normal,
                                    color = Color(0xFFF2F2F7),
                                    textAlign = if (isLongMessage) TextAlign.Start else TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            // Optional Attached Media Preview
                            if (payload.mediaBitmap != null) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Image(
                                    bitmap = payload.mediaBitmap.asImageBitmap(),
                                    contentDescription = "Media preview",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(96.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                )
                            }
                        }

                        // Docked 36dp Icon straddling the top border of the Platter once morph completes
                        Image(
                            bitmap = iconBitmap.asImageBitmap(),
                            contentDescription = payload.appName,
                            modifier = Modifier
                                .size(36.dp)
                                .graphicsLayer {
                                    alpha = if (morph >= 0.99f) 1f else 0f
                                }
                                .shadow(6.dp, iconShape)
                                .clip(iconShape)
                                .border(1.dp, Color(0xFF1C1C1E), iconShape)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // watchOS Capsule Action Pill Buttons
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                alpha = actionsReveal
                                translationY = with(density) { ((1f - actionsReveal) * 12.dp).toPx() }
                            }
                    ) {
                        if (!payload.positiveActionLabel.isNullOrBlank()) {
                            WatchOsCapsuleButton(
                                label = payload.positiveActionLabel,
                                containerColor = accentColor.copy(alpha = 0.24f),
                                contentColor = Color.White,
                                borderColor = accentColor.copy(alpha = 0.50f),
                                onClick = {
                                    HapticManager.playSuccess(context)
                                    triggerSmoothExit(onPositiveAction)
                                }
                            )
                        }

                        if (!payload.negativeActionLabel.isNullOrBlank() &&
                            !payload.negativeActionLabel.equals("Dismiss", ignoreCase = true) &&
                            !payload.negativeActionLabel.equals("Clear", ignoreCase = true)
                        ) {
                            WatchOsCapsuleButton(
                                label = payload.negativeActionLabel,
                                containerColor = Color(0xFF2C2C2E),
                                contentColor = Color(0xFFFCA5A5),
                                borderColor = Color.White.copy(alpha = 0.08f),
                                onClick = {
                                    HapticManager.playBezelTick(context)
                                    triggerSmoothExit(onNegativeAction)
                                }
                            )
                        }

                        // Signature watchOS "Dismiss / Tutup" Capsule Pill
                        WatchOsCapsuleButton(
                            label = "Tutup",
                            containerColor = Color(0xFF2C2C2E),
                            contentColor = Color.White,
                            borderColor = Color.White.copy(alpha = 0.10f),
                            onClick = {
                                HapticManager.playBezelTick(context)
                                triggerSmoothExit(onDismissBanner)
                            }
                        )
                    }
                }
            }

            // 4. Stage 1 Short Look Centered Typography (cross-fades out smoothly during morph)
            if (morph < 0.55f) {
                val shortFadeOut = (1f - (morph / 0.45f)).coerceIn(0f, 1f)
                val combinedShortAlpha = shortTextProgress.value * shortFadeOut
                val heroBottomOffset = screenHeight * 0.38f + 38.dp

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .offset(y = heroBottomOffset)
                        .graphicsLayer {
                            alpha = combinedShortAlpha
                            translationY = with(density) {
                                ((1f - shortTextProgress.value) * 14.dp - (morph * 16.dp)).toPx()
                            }
                        }
                ) {
                    Text(
                        text = payload.title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = payload.appName,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accentColor,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 5. Shared-Element Morphing Hero Icon (glides from 62dp Short Look center -> 36dp Long Look top sash)
            if (morph < 0.99f) {
                val startSize = 62.dp
                val endSize = 36.dp
                val currentSize = lerp(startSize, endSize, morph)

                val startTop = (screenHeight * 0.38f) - (startSize / 2f)
                val endTop = 24.dp // Matches exact top of docked 36dp icon inside Long Look Column!
                val currentTop = lerp(startTop, endTop, morph)

                // Expanding subtle brand halo ring during Short Look entrance
                if (haloProgress.value < 1f && morph < 0.3f) {
                    val haloSize = startSize * (0.85f + 0.75f * haloProgress.value)
                    val haloAlpha = (1f - haloProgress.value) * 0.42f * (1f - morph * 3f).coerceAtLeast(0f)
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .offset(y = currentTop + (currentSize - haloSize) / 2f)
                            .size(haloSize)
                            .graphicsLayer { alpha = haloAlpha }
                            .border(2.dp, accentColor, CircleShape)
                    )
                }

                val effectiveScale = lerpFloat(heroScale.value, 1f, morph)
                Image(
                    bitmap = iconBitmap.asImageBitmap(),
                    contentDescription = payload.appName,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = currentTop)
                        .size(currentSize)
                        .graphicsLayer {
                            alpha = heroAlpha.value
                            scaleX = effectiveScale
                            scaleY = effectiveScale
                        }
                        .shadow(10.dp, iconShape)
                        .clip(iconShape)
                        .border(1.dp, Color.White.copy(alpha = 0.16f), iconShape)
                )
            }
        }
    }
}

@Composable
private fun WatchOsCapsuleButton(
    label: String,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(35.dp)
            .clip(RoundedCornerShape(50))
            .background(containerColor)
            .border(0.75.dp, borderColor, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction
