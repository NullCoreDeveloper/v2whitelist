package com.kiktor.v2whitelist.desktop.ui.screens

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.zIndex
import kotlinx.coroutines.isActive
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.desktop.state.DesktopAppState
import com.kiktor.v2whitelist.desktop.ui.components.DeviceHwidSection
import com.kiktor.v2whitelist.desktop.ui.i18n.LocalAppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.*

@Composable
fun SubscriptionsScreen(
    state: DesktopAppState,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val subscriptions by state.subscriptions.collectAsState()
    val servers by state.servers.collectAsState()
    val isUpdatingSub by state.isUpdatingSub.collectAsState()
    val isSyncingCatalog by state.isSyncingRemoteDefaultsState.collectAsState()
    val catalogLastSyncMs by state.remoteDefaultsLastSyncMs.collectAsState()
    val catalogManifestUpdatedAt by state.remoteDefaultsManifestUpdatedAt.collectAsState()
    val catalogLastOutcome by state.remoteDefaultsLastOutcome.collectAsState()

    var editingSub by remember { mutableStateOf<CustomSubData?>(null) }
    var isAddingNew by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    // Подсчет количества серверов для каждой подписки
    val serverCountBySubId = remember(servers) {
        val map = mutableMapOf<String, Int>()
        for ((_, p) in servers) {
            val sid = p.subscriptionId
            map[sid] = (map[sid] ?: 0) + 1
        }
        map
    }

    // Диалог редактирования или создания
    if (editingSub != null || isAddingNew) {
        val target = editingSub ?: CustomSubData()
        SubscriptionEditDialog(
            state = state,
            initialData = target,
            isNew = isAddingNew,
            onDismiss = {
                editingSub = null
                isAddingNew = false
            },
            onSave = { saved ->
                state.saveSubscription(saved)
                editingSub = null
                isAddingNew = false
            }
        )
    }

    val meshEnabled by state.meshGradientEnabled.collectAsState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(if (meshEnabled) Color.Transparent else MaterialTheme.colorScheme.background)
            .padding(24.dp)
    ) {
        // Шапка: заголовок + кнопка добавления + кнопка обновления
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = strings.subManageTitle,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = strings.subManageSubtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // Добавить подписку
                Button(
                    onClick = { isAddingNew = true },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.subAddBtn, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }

                // Обновить все подписки
                Button(
                    onClick = { state.updateAllActiveSubscriptions() },
                    enabled = !isUpdatingSub,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = Color.Black
                    )
                ) {
                    if (isUpdatingSub) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.Black, strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(strings.subUpdatingBtn, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.subUpdateAllBtn, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        val syncedText = remember(catalogLastSyncMs, strings.subCatalogNeverSynced) {
            if (catalogLastSyncMs > 0L) {
                java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date(catalogLastSyncMs))
            } else {
                strings.subCatalogNeverSynced
            }
        }
        val catalogMetaText = remember(
            catalogManifestUpdatedAt,
            catalogLastSyncMs,
            syncedText,
            strings.subCatalogVersionPrefix,
            strings.subCatalogSyncedPrefix,
            strings.subCatalogNeverSynced
        ) {
            when {
                catalogManifestUpdatedAt.isNotBlank() && catalogLastSyncMs > 0L ->
                    "${strings.subCatalogVersionPrefix} $catalogManifestUpdatedAt · ${strings.subCatalogSyncedPrefix} $syncedText"
                catalogManifestUpdatedAt.isNotBlank() ->
                    "${strings.subCatalogVersionPrefix} $catalogManifestUpdatedAt · $syncedText"
                catalogLastSyncMs > 0L ->
                    "${strings.subCatalogSyncedPrefix} $syncedText"
                else ->
                    strings.subCatalogNeverSynced
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.subCatalogTitle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = catalogMetaText,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    catalogLastOutcome?.let { outcome ->
                        Spacer(Modifier.height(2.dp))
                        val (outcomeText, outcomeColor) = when (outcome.status) {
                            RemoteDefaultsSyncStatus.UPDATED ->
                                String.format(
                                    strings.subCatalogUpdatedFmt,
                                    outcome.addedCount,
                                    outcome.removedCount,
                                    outcome.updatedCount
                                ) to MaterialTheme.colorScheme.primary
                            RemoteDefaultsSyncStatus.UP_TO_DATE ->
                                strings.subCatalogUpToDate to MaterialTheme.colorScheme.primary
                            RemoteDefaultsSyncStatus.BLOCKED_BY_POLICY ->
                                strings.subCatalogBlockedByPolicy to AccentRed
                            RemoteDefaultsSyncStatus.ERROR ->
                                strings.subCatalogSyncFailed to AccentRed
                        }
                        Text(
                            text = outcomeText,
                            fontSize = 12.sp,
                            color = outcomeColor
                        )
                    }
                }

                OutlinedButton(
                    onClick = { state.syncRemoteDefaultsIfDueAsync(force = true) },
                    enabled = !isSyncingCatalog,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    if (isSyncingCatalog) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(strings.subCatalogRefreshingBtn, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.subCatalogRefreshBtn, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text(strings.searchSubsHint, fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(14.dp))

        val publicSubscriptions = remember(subscriptions) {
            subscriptions.filter { !PersonalServersConfig.isPersonalServer(it.id) }
        }
        val filteredPublicSubscriptions = remember(publicSubscriptions, searchQuery) {
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) publicSubscriptions
            else publicSubscriptions.filter {
                it.name.lowercase().contains(q) || it.url.lowercase().contains(q)
            }
        }

        // Баннер сбойных подписок (как на Android)
        val failedSubs = remember(publicSubscriptions) { publicSubscriptions.filter { it.enabled && it.lastUpdateFailed } }
        if (failedSubs.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = AccentRed.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, AccentRed.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = AccentRed,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${strings.subFailBannerTitle} (${failedSubs.size}):",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            color = AccentRed
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = failedSubs.joinToString(", ") { it.name.ifBlank { strings.unknown } },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    TextButton(
                        onClick = { state.updateAllActiveSubscriptions() },
                        enabled = !isUpdatingSub
                    ) {
                        Text(strings.subRetryBtn, fontSize = 12.sp, color = AccentRed, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Список подписок
        if (publicSubscriptions.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = strings.subEmptyText,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp
                )
            }
        } else if (filteredPublicSubscriptions.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = strings.searchNoMatches,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp
                )
            }
        } else {
            val listState = rememberLazyListState()
            val isSearchActive = searchQuery.isNotBlank()
            val currentPublicSubs by rememberUpdatedState(filteredPublicSubscriptions)
            val updatingSubs by state.updatingSubIds.collectAsState()
            val density = LocalDensity.current
            val handleHitPadPx = with(density) { 8.dp.toPx() }
            val edgeZonePx = with(density) { 72.dp.toPx() }
            val maxScrollStepPx = with(density) { 20.dp.toPx() }

            var listCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
            val handleRects = remember { mutableMapOf<String, Rect>() }
            var draggedSubId by remember { mutableStateOf<String?>(null) }
            var currentPointerY by remember { mutableStateOf(0f) }
            var grabOffsetInItem by remember { mutableStateOf(0f) }
            var pendingSwapIdx by remember { mutableStateOf<Int?>(null) }

            fun trySwapDraggedItem() {
                val activeId = draggedSubId ?: return
                val curList = currentPublicSubs
                val curIdx = curList.indexOfFirst { it.id == activeId }
                if (curIdx < 0) return

                val visible = listState.layoutInfo.visibleItemsInfo
                val curInfo = visible.firstOrNull { it.key == activeId } ?: return

                val pending = pendingSwapIdx
                if (pending != null) {
                    if (curIdx != pending || curInfo.index != pending) return
                    pendingSwapIdx = null
                }

                val desiredTop = currentPointerY - grabOffsetInItem
                val desiredCenter = desiredTop + curInfo.size / 2f

                val targetIdx = if (desiredTop < curInfo.offset && curIdx > 0) {
                    val prevKey = curList[curIdx - 1].id
                    val prevInfo = visible.firstOrNull { it.key == prevKey }
                    if (prevInfo != null && desiredCenter < prevInfo.offset + prevInfo.size * 0.5f) {
                        curIdx - 1
                    } else null
                } else if (desiredTop > curInfo.offset && curIdx < curList.lastIndex) {
                    val nextKey = curList[curIdx + 1].id
                    val nextInfo = visible.firstOrNull { it.key == nextKey }
                    if (nextInfo != null && desiredCenter > nextInfo.offset + nextInfo.size * 0.5f) {
                        curIdx + 1
                    } else null
                } else null

                if (targetIdx != null) {
                    pendingSwapIdx = targetIdx
                    state.reorderPublicSubscriptions(curIdx, targetIdx)
                }
            }

            LaunchedEffect(draggedSubId) {
                val activeId = draggedSubId ?: return@LaunchedEffect
                while (isActive && draggedSubId == activeId) {
                    withFrameMillis { }
                    val layoutInfo = listState.layoutInfo
                    val vpStart = layoutInfo.viewportStartOffset.toFloat()
                    val vpEnd = layoutInfo.viewportEndOffset.toFloat()
                    val vpHeight = (vpEnd - vpStart).coerceAtLeast(1f)
                    val effectiveZone = minOf(edgeZonePx, vpHeight * 0.22f)

                    val curInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == activeId }
                    val desiredTop = currentPointerY - grabOffsetInItem
                    val desiredBottom = if (curInfo != null) desiredTop + curInfo.size else currentPointerY

                    val delta = when {
                        (currentPointerY < vpStart + effectiveZone || (curInfo != null && desiredTop < vpStart + 8f)) &&
                            listState.canScrollBackward -> {
                            val triggerY = minOf(currentPointerY, desiredTop + effectiveZone * 0.35f)
                            val dist = ((vpStart + effectiveZone) - triggerY).coerceIn(0f, effectiveZone)
                            val fraction = (dist / effectiveZone).coerceIn(0.15f, 1f)
                            -maxScrollStepPx * fraction
                        }
                        (currentPointerY > vpEnd - effectiveZone || (curInfo != null && desiredBottom > vpEnd - 8f)) &&
                            listState.canScrollForward -> {
                            val triggerY = maxOf(currentPointerY, desiredBottom - effectiveZone * 0.35f)
                            val dist = (triggerY - (vpEnd - effectiveZone)).coerceIn(0f, effectiveZone)
                            val fraction = (dist / effectiveZone).coerceIn(0.15f, 1f)
                            maxScrollStepPx * fraction
                        }
                        else -> 0f
                    }

                    if (delta != 0f) {
                        listState.scrollBy(delta)
                    }
                    trySwapDraggedItem()
                }
            }

            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { listCoordinates = it }
                    .pointerInput(isSearchActive) {
                        if (isSearchActive) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val hitSubId = handleRects.entries.firstOrNull { (_, rect) ->
                                rect.inflate(handleHitPadPx).contains(down.position)
                            }?.key ?: return@awaitEachGesture

                            var dragStarted = false
                            val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, _ ->
                                change.consume()
                                dragStarted = true
                            }
                            if (drag == null || !dragStarted) return@awaitEachGesture

                            val startInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == hitSubId }
                                ?: return@awaitEachGesture

                            draggedSubId = hitSubId
                            pendingSwapIdx = null
                            grabOffsetInItem = (down.position.y - startInfo.offset).coerceIn(0f, startInfo.size.toFloat())
                            currentPointerY = drag.position.y
                            trySwapDraggedItem()

                            try {
                                verticalDrag(drag.id) { change ->
                                    change.consume()
                                    currentPointerY = change.position.y
                                    trySwapDraggedItem()
                                }
                            } finally {
                                draggedSubId = null
                                pendingSwapIdx = null
                            }
                        }
                    }
            ) {
                itemsIndexed(filteredPublicSubscriptions, key = { _, sub -> sub.id }) { idx, sub ->
                    DisposableEffect(sub.id) {
                        onDispose { handleRects.remove(sub.id) }
                    }
                    val serverCount = serverCountBySubId[sub.id] ?: serverCountBySubId[sub.name] ?: 0
                    val isUpdatingThis = updatingSubs.contains(sub.id)
                    val isDragging = draggedSubId == sub.id

                    val itemModifier = if (isDragging) {
                        Modifier
                    } else {
                        Modifier.animateItem(
                            fadeInSpec = null,
                            fadeOutSpec = null,
                            placementSpec = spring(
                                stiffness = Spring.StiffnessMediumLow,
                                dampingRatio = Spring.DampingRatioNoBouncy
                            )
                        )
                    }

                    Box(
                        modifier = itemModifier
                            .zIndex(if (isDragging) 10f else 0f)
                            .graphicsLayer {
                                if (isDragging) {
                                    val layoutInfo = listState.layoutInfo
                                    val curInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == sub.id }
                                    if (curInfo != null) {
                                        val minTop = layoutInfo.viewportStartOffset.toFloat()
                                        val maxTop = (layoutInfo.viewportEndOffset - curInfo.size)
                                            .coerceAtLeast(layoutInfo.viewportStartOffset)
                                            .toFloat()
                                        val desiredTop = (currentPointerY - grabOffsetInItem).coerceIn(minTop, maxTop)
                                        translationY = desiredTop - curInfo.offset
                                    }
                                    scaleX = 1.015f
                                    scaleY = 1.015f
                                    shadowElevation = 14f
                                } else {
                                    translationY = 0f
                                    scaleX = 1f
                                    scaleY = 1f
                                    shadowElevation = 0f
                                }
                            }
                    ) {
                        SubscriptionCard(
                            sub = sub,
                            serverCount = serverCount,
                            isUpdating = isUpdatingThis,
                            isDragging = isDragging,
                            canMoveUp = idx > 0,
                            canMoveDown = idx < publicSubscriptions.lastIndex,
                            onMoveUp = { state.movePublicSubscription(sub.id, -1) },
                            onMoveDown = { state.movePublicSubscription(sub.id, 1) },
                            dragHandleModifier = Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .onGloballyPositioned { coords ->
                                    val root = listCoordinates
                                    if (root != null && root.isAttached && coords.isAttached) {
                                        handleRects[sub.id] = root.localBoundingBoxOf(coords, clipBounds = false)
                                    }
                                },
                            onToggle = { state.toggleSubscriptionEnabled(sub.id) },
                            onEdit = { editingSub = sub },
                            onUpdate = { state.updateSingleSubscription(sub.id) },
                            onDelete = { state.deleteSubscription(sub.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubscriptionCard(
    sub: CustomSubData,
    serverCount: Int,
    isUpdating: Boolean = false,
    isDragging: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    dragHandleModifier: Modifier = Modifier,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit
) {
    val strings = LocalAppStrings.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isDragging) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = if (isDragging) 2.dp else 1.dp,
            color = when {
                isDragging -> MaterialTheme.colorScheme.primary
                sub.lastUpdateFailed -> AccentRed.copy(alpha = 0.5f)
                else -> MaterialTheme.colorScheme.outline
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onEdit() }
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(end = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DragHandle,
                    contentDescription = "Reorder",
                    tint = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = dragHandleModifier
                        .size(22.dp)
                        .padding(vertical = 1.dp)
                )
                Row {
                    IconButton(
                        onClick = onMoveUp,
                        enabled = canMoveUp,
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = "Up",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onMoveDown,
                        enabled = canMoveDown,
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Down",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Чекбокс включения/отключения подписки
            Switch(
                checked = sub.enabled,
                onCheckedChange = { onToggle() },
                modifier = Modifier.padding(end = 14.dp)
            )

            // Основная информация о подписке
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = sub.name.ifBlank { strings.unknown },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    if (sub.lastUpdateFailed) {
                        val reason = strings.formatSubError(sub.lastUpdateError)
                        val badgeText = if (reason != null) "${strings.error}: $reason" else strings.error
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = AccentRed.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, AccentRed.copy(alpha = 0.35f))
                        ) {
                            Text(
                                text = badgeText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = AccentRed,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                // Зеркала и URL
                Text(
                    text = sub.url.ifBlank { "—" },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(Modifier.height(8.dp))

                // Бейджи: количество зеркал, количество серверов, доля, категории
                Column {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val mirrorCount = if (sub.url.isBlank()) 0 else sub.url.split("|").filter { it.isNotBlank() }.size
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Text(
                                text = "${strings.subMirrorsCount}$mirrorCount",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Text(
                                text = "${strings.subServersCount}$serverCount",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (serverCount > 0) AccentMint else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }

                        if (sub.sharePercent != null && sub.sharePercent!! > 0) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surface
                            ) {
                                Text(
                                    text = "${strings.subSharePercent}${sub.sharePercent}%",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    // Режимы (категории): БС, ЧС
                    val normalizedScenarios = CustomSubData.normalizeScenarios(sub.targetScenarios)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (normalizedScenarios.contains(CustomSubData.SCENARIO_WHITELIST)) {
                            CategoryBadge(label = strings.scenarioWhitelistTitle, color = AccentMint)
                        }
                        if (normalizedScenarios.contains(CustomSubData.SCENARIO_BLACKLIST)) {
                            CategoryBadge(label = strings.scenarioBlacklistTitle, color = AccentAmber)
                        }
                    }

                    if (sub.hasQuotaInfo) {
                        Spacer(Modifier.height(8.dp))
                        val usedText = formatSubBytes(sub.usedBytes)
                        val quotaText = if (sub.totalBytes > 0L) {
                            "$usedText / ${formatSubBytes(sub.totalBytes)}"
                        } else {
                            usedText
                        }
                        val expireText = if (sub.expireTimestampSec > 0L) {
                            val dateStr = java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault())
                                .format(java.util.Date(sub.expireTimestampSec * 1000L))
                            " • до $dateStr"
                        } else ""
                        Text(
                            text = "Трафик: $quotaText$expireText",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (sub.totalBytes > 0L) {
                            val progress = (sub.usedBytes.toFloat() / sub.totalBytes.toFloat()).coerceIn(0f, 1f)
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                color = if (progress > 0.9f) AccentRed else AccentCyan,
                                trackColor = MaterialTheme.colorScheme.surface
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            // Кнопка одиночного обновления подписки
            IconButton(
                onClick = onUpdate,
                enabled = !isUpdating,
                modifier = Modifier.size(36.dp)
            ) {
                if (isUpdating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = strings.subUpdateSingleBtn,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(Modifier.width(4.dp))

            // Иконка корзины справа
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = strings.delete,
                    tint = AccentRed,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun CategoryBadge(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun SubscriptionEditDialog(
    state: DesktopAppState,
    initialData: CustomSubData,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (CustomSubData) -> Unit
) {
    val strings = LocalAppStrings.current
    var name by remember { mutableStateOf(initialData.name) }
    var url by remember { mutableStateOf(initialData.url) }
    var filter by remember { mutableStateOf(initialData.filter) }
    var groupRegex by remember { mutableStateOf(initialData.groupRegex) }
    var sharePercentStr by remember { mutableStateOf(initialData.sharePercent?.toString() ?: "") }
    var sendHwid by remember { mutableStateOf(initialData.sendHwid) }

    val initialScenarios = CustomSubData.normalizeScenarios(initialData.targetScenarios)
    var isWhitelist by remember { mutableStateOf(initialScenarios.contains(CustomSubData.SCENARIO_WHITELIST)) }
    var isBlacklist by remember { mutableStateOf(initialScenarios.contains(CustomSubData.SCENARIO_BLACKLIST)) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .width(520.dp)
                .fillMaxHeight(0.9f)
                .padding(vertical = 12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp)
            ) {
                Text(
                    text = if (isNew) strings.subDialogAddTitle else strings.subDialogEditTitle,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(Modifier.height(14.dp))

                // Скроллируемая область полей ввода
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    // Название
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(strings.subNameLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(10.dp))

                    // Ссылки на зеркала через |
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text(strings.subUrlLabel) },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(10.dp))

                    // Фильтр Regex
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        label = { Text(strings.subFilterLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(10.dp))

                    // Regex для групп
                    OutlinedTextField(
                        value = groupRegex,
                        onValueChange = { groupRegex = it },
                        label = { Text(strings.subGroupRegexLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(10.dp))

                    // Процент доли серверов
                    OutlinedTextField(
                        value = sharePercentStr,
                        onValueChange = { sharePercentStr = it },
                        label = { Text(strings.subSharePercentLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(Modifier.height(14.dp))

                    // Категории авто-режима (галочки)
                    Text(
                        text = strings.subScenariosLabel,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(Modifier.height(6.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isWhitelist, onCheckedChange = { isWhitelist = it })
                        Text(strings.subCatWhitelist, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isBlacklist, onCheckedChange = { isBlacklist = it })
                        Text(strings.subCatBlacklist, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                    }

                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                    Spacer(Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = strings.subSendHwidLabel,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = strings.subSendHwidDesc,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = sendHwid,
                            onCheckedChange = { sendHwid = it }
                        )
                    }

                    if (sendHwid) {
                        Spacer(Modifier.height(10.dp))
                        DeviceHwidSection(state = state)
                    }
                }

                Spacer(Modifier.height(16.dp))

                // Кнопки отмена / сохранить (всегда зафиксированы внизу)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(strings.cancel, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = {
                            val newScenarios = mutableListOf<String>()
                            if (isWhitelist) newScenarios.add(CustomSubData.SCENARIO_WHITELIST)
                            if (isBlacklist) newScenarios.add(CustomSubData.SCENARIO_BLACKLIST)

                            val percent = sharePercentStr.trim().toIntOrNull()

                            val result = initialData.copy(
                                name = name.trim(),
                                url = url.trim(),
                                filter = filter.trim(),
                                groupRegex = groupRegex.trim(),
                                sharePercent = percent,
                                targetScenarios = newScenarios,
                                sendHwid = sendHwid
                            )
                            onSave(result)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = Color.Black)
                    ) {
                        Text(strings.save, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun formatSubBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 МБ"
    val gb = 1024.0 * 1024.0 * 1024.0
    val mb = 1024.0 * 1024.0
    return when {
        bytes >= gb -> String.format(java.util.Locale.US, "%.2f ГБ", bytes / gb)
        bytes >= mb -> String.format(java.util.Locale.US, "%.1f МБ", bytes / mb)
        else -> "${bytes / 1024L} КБ"
    }
}
