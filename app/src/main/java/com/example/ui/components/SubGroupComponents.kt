package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.BusinessCenter
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CurrencyBitcoin
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalShipping
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsCricket
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Topic
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.util.NotificationSubGroup
import com.example.ui.util.SubGroupKind
import com.example.ui.util.TimeFormatter

/**
 * Scroll-safe swipeable sub-group header displayed inside app groups with > 15 notifications.
 * Groups alerts by topic, theme, category, sender, or content similarity so large backlogs
 * can be triaged and archived topic-by-topic with one tap or a deliberate horizontal swipe.
 */
@Composable
fun SwipeableSubGroupHeader(
    subGroup: NotificationSubGroup,
    isExpanded: Boolean,
    isSelectionMode: Boolean,
    selectedIds: Set<Long>,
    onToggleExpand: () -> Unit,
    onToggleSubGroupSelect: () -> Unit,
    onArchiveSubGroup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val allSelected = subGroup.notifications.isNotEmpty() &&
        subGroup.notifications.all { it.id in selectedIds }

    CalmSwipeToDismiss(
        enableStartToEnd = !isSelectionMode,
        enableEndToStart = !isSelectionMode,
        positionalThresholdFraction = 0.45f,
        resetKey = Triple(subGroup.key, subGroup.notifications.size, isSelectionMode),
        onDismiss = {
            if (!isSelectionMode) {
                onArchiveSubGroup()
            }
        },
        backgroundContent = { direction, _, _ ->
            val alignment = if (direction == CalmSwipeDirection.EndToStart) {
                Alignment.CenterEnd
            } else {
                Alignment.CenterStart
            }
            Box(
                contentAlignment = alignment,
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 18.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Archive,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "${stringResource(R.string.action_archive_topic)} (${subGroup.notifications.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .testTag("sub_group_header_${subGroup.key}"),
    ) {
        Surface(
            onClick = onToggleExpand,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                if (isSelectionMode) {
                    IconButton(
                        onClick = onToggleSubGroupSelect,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("select_sub_group_${subGroup.key}"),
                    ) {
                        Icon(
                            imageVector = if (allSelected) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.RadioButtonUnchecked
                            },
                            contentDescription = "Select all in ${subGroup.title}",
                            tint = if (allSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f)),
                    ) {
                        Icon(
                            imageVector = subGroupIcon(subGroup.kind),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = subGroup.title,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = subGroup.notifications.size.toString(),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Text(
                        text = TimeFormatter.formatCompactTimestamp(context, subGroup.latestPostedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (!isSelectionMode) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.size(14.dp),
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.size(14.dp),
                    )
                    IconButton(
                        onClick = onArchiveSubGroup,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("archive_sub_group_button_${subGroup.key}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Archive,
                            contentDescription = stringResource(R.string.action_archive_topic),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("toggle_sub_group_expand_${subGroup.key}"),
                ) {
                    Icon(
                        imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (isExpanded) {
                            stringResource(R.string.action_collapse_group)
                        } else {
                            stringResource(R.string.action_expand_group)
                        },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/**
 * Bottom Sub-Group Swipe Footer: Shown at the end of every expanded topic sub-group
 * (all sub-groups have 5+ notifications) so the user can swipe left/right or tap Archive/Collapse
 * without scrolling back up to the sub-group header.
 */
@Composable
fun SwipeableSubGroupFooter(
    subGroup: NotificationSubGroup,
    isSelectionMode: Boolean,
    onCollapseSubGroup: () -> Unit,
    onArchiveSubGroup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CalmSwipeToDismiss(
        enableStartToEnd = !isSelectionMode,
        enableEndToStart = !isSelectionMode,
        positionalThresholdFraction = 0.45f,
        resetKey = Triple(subGroup.key, subGroup.notifications.size, isSelectionMode),
        onDismiss = {
            if (!isSelectionMode) {
                onArchiveSubGroup()
            }
        },
        backgroundContent = { direction, _, _ ->
            val alignment = if (direction == CalmSwipeDirection.EndToStart) {
                Alignment.CenterEnd
            } else {
                Alignment.CenterStart
            }
            Box(
                contentAlignment = alignment,
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 18.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Archive,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "${stringResource(R.string.action_archive_topic)} (${subGroup.notifications.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .testTag("sub_group_footer_${subGroup.key}"),
    ) {
        Surface(
            onClick = onCollapseSubGroup,
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                if (!isSelectionMode) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Icon(
                    imageVector = Icons.Rounded.Archive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        R.string.swipe_to_archive_subgroup_footer,
                        subGroup.title,
                        subGroup.notifications.size,
                    ),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!isSelectionMode) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(16.dp),
                    )
                    IconButton(
                        onClick = onArchiveSubGroup,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("archive_sub_group_footer_button_${subGroup.key}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Archive,
                            contentDescription = stringResource(R.string.action_archive_topic),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onCollapseSubGroup,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("collapse_sub_group_footer_button_${subGroup.key}"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ExpandLess,
                        contentDescription = stringResource(R.string.action_collapse_group),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

private fun subGroupIcon(kind: SubGroupKind): ImageVector = when (kind) {
    SubGroupKind.MARKETS -> Icons.AutoMirrored.Rounded.TrendingUp
    SubGroupKind.EARNINGS_IPO -> Icons.Rounded.ReceiptLong
    SubGroupKind.ECONOMY -> Icons.Rounded.AccountBalance
    SubGroupKind.PERSONAL_FINANCE -> Icons.Rounded.Payments
    SubGroupKind.CRYPTO -> Icons.Rounded.CurrencyBitcoin
    SubGroupKind.BUSINESS -> Icons.Rounded.BusinessCenter
    SubGroupKind.TECH_AI -> Icons.Rounded.Memory
    SubGroupKind.SPORTS -> Icons.Rounded.SportsCricket
    SubGroupKind.POLITICS_WORLD -> Icons.Rounded.Public
    SubGroupKind.ENTERTAINMENT -> Icons.Rounded.Movie
    SubGroupKind.SCIENCE_CLIMATE -> Icons.Rounded.Science
    SubGroupKind.SECURITY -> Icons.Rounded.Security
    SubGroupKind.ORDERS -> Icons.Rounded.LocalShipping
    SubGroupKind.PAYMENTS -> Icons.Rounded.Payments
    SubGroupKind.TRAVEL -> Icons.Rounded.Flight
    SubGroupKind.CALENDAR -> Icons.Rounded.CalendarMonth
    SubGroupKind.PROMOTIONS -> Icons.Rounded.LocalOffer
    SubGroupKind.NEWS -> Icons.AutoMirrored.Rounded.Article
    SubGroupKind.WORK -> Icons.Rounded.Work
    SubGroupKind.HEALTH -> Icons.Rounded.Favorite
    SubGroupKind.SOCIAL -> Icons.Rounded.Forum
    SubGroupKind.MESSAGES -> Icons.AutoMirrored.Rounded.Chat
    SubGroupKind.SYSTEM -> Icons.Rounded.Settings
    SubGroupKind.CHANNEL -> Icons.Rounded.Tag
    SubGroupKind.SENDER -> Icons.Rounded.Person
    SubGroupKind.SIMILAR -> Icons.Rounded.Topic
    SubGroupKind.OTHER -> Icons.Rounded.Topic
}
