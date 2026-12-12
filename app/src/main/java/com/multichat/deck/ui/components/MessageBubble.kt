package com.multichat.deck.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.StickyNote2
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.model.DeliveryStatus
import com.multichat.deck.data.model.MessageType
import com.multichat.deck.ui.theme.EmeraldPrimary
import com.multichat.deck.ui.theme.WhatsAppBlueTick
import com.multichat.deck.ui.theme.senderColorFor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MessageBubble(
    message: ChatMessageEntity,
    isGroup: Boolean,
    hapticsEnabled: Boolean,
    onSwipeTag: (ChatMessageEntity) -> Unit,
    onOpenInWhatsApp: () -> Unit,
    onRetrySend: (ChatMessageEntity) -> Unit,
    onDeleteFailed: (ChatMessageEntity) -> Unit = {}
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    var rawDragPx by remember(message.messageKey) { mutableFloatStateOf(0f) }
    var isDragging by remember(message.messageKey) { mutableStateOf(false) }
    val animatedOffsetPx by animateFloatAsState(
        targetValue = rawDragPx,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 450f),
        label = "bubble_swipe_offset"
    )
    val currentOffsetPx = if (isDragging) rawDragPx else animatedOffsetPx

    val maxDragPx = with(density) { 64.dp.toPx() }
    val triggerPx = with(density) { 48.dp.toPx() }
    var triggeredDuringGesture by remember { mutableStateOf(false) }

    val msgType = remember(message.messageType) { MessageType.fromString(message.messageType) }
    val status = remember(message.deliveryStatus) { DeliveryStatus.fromString(message.deliveryStatus) }
    val timeText = remember(message.timestamp) { formatTime(message.timestamp) }

    var expandedLongText by remember(message.messageKey) { mutableStateOf(false) }
    val isLongText = message.text.length > 260

    val dragFraction = (abs(currentOffsetPx) / triggerPx).coerceIn(0f, 1f)
    val swipeDirection = if (currentOffsetPx >= 0f) 1 else -1

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .pointerInput(message.messageKey) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        isDragging = true
                        triggeredDuringGesture = false
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        val next = (rawDragPx + dragAmount).coerceIn(-maxDragPx, maxDragPx)
                        rawDragPx = next
                        if (!triggeredDuringGesture && abs(next) >= triggerPx) {
                            triggeredDuringGesture = true
                            if (hapticsEnabled) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                    },
                    onDragEnd = {
                        val reached = abs(rawDragPx) >= triggerPx
                        isDragging = false
                        rawDragPx = 0f
                        if (reached) {
                            onSwipeTag(message)
                        }
                    },
                    onDragCancel = {
                        isDragging = false
                        rawDragPx = 0f
                    }
                )
            }
            .testTag("message_bubble_${message.messageId}")
    ) {
        // Opposite-side reply arrow indicator fading in on drag
        if (abs(currentOffsetPx) > 4f) {
            val iconAlign = if (swipeDirection > 0) Alignment.CenterStart else Alignment.CenterEnd
            Box(
                modifier = Modifier
                    .align(iconAlign)
                    .padding(horizontal = 8.dp)
                    .size(30.dp)
                    .alpha(dragFraction)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Reply,
                    contentDescription = "Swipe to quote",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        val bubbleAlign = if (message.fromMe) Alignment.CenterEnd else Alignment.CenterStart
        val bubbleBg = if (message.fromMe) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        }
        val bubbleShape = RoundedCornerShape(
            topStart = 14.dp,
            topEnd = 14.dp,
            bottomStart = if (message.fromMe) 14.dp else 4.dp,
            bottomEnd = if (message.fromMe) 4.dp else 14.dp
        )

        Column(
            modifier = Modifier
                .align(bubbleAlign)
                .offset { IntOffset(currentOffsetPx.roundToInt(), 0) }
                .widthIn(max = 290.dp)
                .clip(bubbleShape)
                .background(bubbleBg)
                .border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), bubbleShape)
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            // Group sender name with consistent per-sender color
            if (isGroup && !message.fromMe) {
                Text(
                    text = message.senderName.ifBlank { message.senderJid.substringBefore("@") },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = senderColorFor(message.senderJid),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
            }

            // Quoted block above reply bubble
            if (!message.quotedMessageId.isNullOrBlank() || !message.quotedText.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 5.dp)
                ) {
                    Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(28.dp)
                                .background(EmeraldPrimary, RoundedCornerShape(2.dp))
                        )
                        Spacer(Modifier.width(6.dp))
                        Column {
                            Text(
                                text = message.quotedSenderName?.takeIf { it.isNotBlank() } ?: "Quoted",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = EmeraldPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = message.quotedText ?: "Message",
                                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Media placeholder if non-text
            if (msgType != MessageType.TEXT && msgType != MessageType.SYSTEM) {
                MediaPlaceholderBlock(
                    type = msgType,
                    caption = message.caption,
                    sizeBytes = message.mediaSizeBytes,
                    onOpenInWhatsApp = onOpenInWhatsApp
                )
                if (message.text.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                }
            }

            // Message text (with RTL / Urdu / Arabic support and Read more)
            if (message.isDeleted) {
                Text(
                    text = "This message was deleted",
                    style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (message.text.isNotBlank()) {
                val displayed = if (isLongText && !expandedLongText) {
                    message.text.take(240) + "..."
                } else {
                    message.text
                }
                Text(
                    text = displayed,
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (isLongText) {
                    Text(
                        text = if (expandedLongText) "Show less" else "Read more",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .clickable { expandedLongText = !expandedLongText }
                    )
                }
            }

            Spacer(Modifier.height(3.dp))

            // Footer: reaction badge, edited, sent-without-quote notice, time, delivery icon
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.align(Alignment.End)
            ) {
                if (!message.reactionEmoji.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Text(
                            text = message.reactionEmoji,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
                if (message.isEdited) {
                    Text(
                        text = "edited",
                        style = MaterialTheme.typography.labelSmall.copy(fontStyle = FontStyle.Italic),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (status == DeliveryStatus.SENT_WITHOUT_QUOTE) {
                    Text(
                        text = "sent without quote",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (message.fromMe) {
                    DeliveryStatusIcon(status = status)
                }
            }

            if (status == DeliveryStatus.FAILED) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = "Failed",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = message.errorMessage ?: "Failed to send",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(
                        onClick = { onRetrySend(message) },
                        modifier = Modifier.testTag("retry_send_${message.messageId}")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Retry", modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Retry", style = MaterialTheme.typography.labelSmall)
                    }
                    IconButton(
                        onClick = { onDeleteFailed(message) },
                        modifier = Modifier
                            .size(26.dp)
                            .testTag("delete_failed_${message.messageId}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss failed message",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaPlaceholderBlock(
    type: MessageType,
    caption: String?,
    sizeBytes: Long?,
    onOpenInWhatsApp: () -> Unit
) {
    val (icon: ImageVector, label: String) = when (type) {
        MessageType.IMAGE -> Icons.Default.Image to "Photo"
        MessageType.VIDEO -> Icons.Default.Videocam to "Video"
        MessageType.VOICE -> Icons.Default.Mic to "Voice note"
        MessageType.AUDIO -> Icons.Default.Audiotrack to "Audio"
        MessageType.DOCUMENT -> Icons.Default.AttachFile to "Document"
        MessageType.STICKER -> Icons.Default.StickyNote2 to "Sticker"
        MessageType.LOCATION -> Icons.Default.LocationOn to "Location"
        MessageType.CONTACT -> Icons.Default.Person to "Contact"
        else -> Icons.Default.AttachFile to type.name
    }

    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (sizeBytes != null && sizeBytes > 0) {
                    Text(
                        text = formatFileSize(sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (!caption.isNullOrBlank()) {
                Text(
                    text = caption,
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp)
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onOpenInWhatsApp() }
                    .padding(vertical = 2.dp, horizontal = 4.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open in WhatsApp",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Open in WhatsApp",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun DeliveryStatusIcon(status: DeliveryStatus) {
    val (icon, tint) = when (status) {
        DeliveryStatus.SENDING -> Icons.Default.Schedule to MaterialTheme.colorScheme.onSurfaceVariant
        DeliveryStatus.SENT, DeliveryStatus.SENT_WITHOUT_QUOTE -> Icons.Default.Check to MaterialTheme.colorScheme.onSurfaceVariant
        DeliveryStatus.DELIVERED -> Icons.Default.DoneAll to MaterialTheme.colorScheme.onSurfaceVariant
        DeliveryStatus.READ -> Icons.Default.DoneAll to WhatsAppBlueTick
        DeliveryStatus.FAILED -> Icons.Default.ErrorOutline to MaterialTheme.colorScheme.error
        DeliveryStatus.NONE -> return
    }
    Icon(
        imageVector = icon,
        contentDescription = status.name,
        tint = tint,
        modifier = Modifier.size(15.dp)
    )
}

private val TIME_FORMATTER: ThreadLocal<SimpleDateFormat> = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
}

private fun formatTime(ts: Long): String {
    if (ts <= 0L) return ""
    return TIME_FORMATTER.get()?.format(Date(ts)) ?: ""
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes < 1024 -> "${bytes} B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
