package com.v2ray.ang.ui.mobile.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R

private val ROW_OUTER_RADIUS = 24.dp
private val ROW_INNER_RADIUS = 6.dp
internal val ROW_GAP = 3.dp
private val ROW_MIN_HEIGHT = 64.dp
internal val SHEET_TOP_RADIUS = 32.dp
private val DISABLED_ALPHA = 0.38f

/** Corner shape for a row inside a grouped list: large outer corners and small adjacent corners. */
fun groupRowShape(index: Int, count: Int): RoundedCornerShape {
    require(count > 0 && index in 0 until count) { "Invalid row index $index for count $count" }
    val top = if (index == 0) ROW_OUTER_RADIUS else ROW_INNER_RADIUS
    val bottom = if (index == count - 1) ROW_OUTER_RADIUS else ROW_INNER_RADIUS
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** Shared page layout matching the Adapté settings prototype. */
@Composable
fun AdaptePageScaffold(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
    isLoading: Boolean = false,
    showBack: Boolean = true,
    bottomPadding: Dp = 0.dp,
    includeNavigationBarsInset: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    headerExtra: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollState = rememberScrollState()
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(letterSpacing = 0.sp),
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
        ) {
            AdaptePageHeader(
                onBackClick = onBackClick,
                isLoading = isLoading,
                showBack = showBack,
                title = if (!showBack) title else null,
                actions = actions,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScrollbar(scrollState)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp),
            ) {
                if (showBack) {
                    PageTitle(
                        text = title,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp),
                    )
                }
                if (!note.isNullOrEmpty()) {
                    Text(
                        text = note,
                        fontSize = 16.sp,
                        lineHeight = 23.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                    )
                }
                headerExtra?.invoke()
                content()
                Spacer(modifier = Modifier.height(40.dp + bottomPadding))
                if (includeNavigationBarsInset) {
                    Spacer(
                        modifier = Modifier.windowInsetsBottomHeight(
                            WindowInsets.navigationBars.union(WindowInsets.ime)
                        )
                    )
                }
            }
        }
    }
}

/** Back button (or root title in embedded tab mode), page actions and the loading line. */
@Composable
internal fun AdaptePageHeader(
    onBackClick: () -> Unit,
    isLoading: Boolean,
    actions: @Composable RowScope.() -> Unit,
    showBack: Boolean = true,
    title: String? = null,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (showBack) {
                IconButton(onClick = onBackClick, modifier = Modifier.size(48.dp)) {
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_left_24dp),
                        contentDescription = stringResource(R.string.acc_back),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else if (!title.isNullOrEmpty()) {
                Text(
                    text = title,
                    fontSize = 22.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp, end = 8.dp)
                        .semantics { heading() },
                )
            } else {
                Spacer(modifier = Modifier.size(48.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        AnimatedVisibility(
            visible = isLoading,
            enter = expandVertically(),
            exit = shrinkVertically(),
        ) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Shared rounded dropdown menu for Adapté screens. */
@Composable
fun AdapteDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        content = content,
    )
}

internal enum class SubpageDirection { PUSH, POP, REPLACE }

internal fun resolveSubpageDirection(initialDepth: Int, targetDepth: Int): SubpageDirection = when {
    targetDepth > initialDepth -> SubpageDirection.PUSH
    targetDepth < initialDepth -> SubpageDirection.POP
    else -> SubpageDirection.REPLACE
}

/**
 * Horizontal drill-in / pop-out transition matching Android right-to-left Activity opens
 * and left-to-right Back closes, mirrored automatically in RTL layouts.
 */
@Composable
fun <T> AdapteSubpageTransition(
    targetState: T,
    depth: (T) -> Int,
    modifier: Modifier = Modifier,
    contentKey: (T) -> Any = { it as Any },
    label: String = "AdapteSubpageTransition",
    content: @Composable (T) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val sign = if (rtl) -1 else 1
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        contentKey = contentKey,
        transitionSpec = {
            val fromDepth = depth(initialState)
            val toDepth = depth(targetState)
            val slideSpec = AppMotion.defaultSpatialSpec<IntOffset>()
            val fadeSpec = AppMotion.defaultEffectsSpec<Float>()
            val transform = when (resolveSubpageDirection(fromDepth, toDepth)) {
                SubpageDirection.PUSH -> {
                    slideInHorizontally(slideSpec) { fullWidth -> sign * fullWidth }
                        .togetherWith(
                            slideOutHorizontally(slideSpec) { fullWidth -> -sign * (fullWidth / 4) } +
                                fadeOut(fadeSpec)
                        )
                }
                SubpageDirection.POP -> {
                    (slideInHorizontally(slideSpec) { fullWidth -> -sign * (fullWidth / 4) } + fadeIn(fadeSpec))
                        .togetherWith(slideOutHorizontally(slideSpec) { fullWidth -> sign * fullWidth })
                }
                SubpageDirection.REPLACE -> {
                    fadeIn(fadeSpec).togetherWith(fadeOut(fadeSpec))
                }
            }
            transform.using(SizeTransform(clip = true)).apply {
                targetContentZIndex = toDepth.toFloat()
            }
        },
        label = label,
    ) { state ->
        val input = if (transition.targetState == EnterExitState.Visible) Modifier else outgoingPageModifier
        Box(input, propagateMinConstraints = true) { content(state) }
    }
}

private val outgoingPageModifier = Modifier
    .clearAndSetSemantics {}
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }

/**
 * Connected segmented pill toggle (Metrolist Statistics / Adapté 1.1 style).
 * Outer corners are rounded to 20 dp, inner edges to 6 dp, and the active option morphs into a full pill.
 */
@Composable
fun <T> AdapteSegmentedToggle(
    options: List<Pair<T, String>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ROW_GAP),
    ) {
        options.forEachIndexed { index, (value, label) ->
            val isSelected = value == selectedValue
            val startRadius by animateDpAsState(
                targetValue = if (isSelected) 24.dp else if (index == 0) 20.dp else ROW_INNER_RADIUS,
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                label = "SegStartRadius",
            )
            val endRadius by animateDpAsState(
                targetValue = if (isSelected) 24.dp else if (index == options.lastIndex) 20.dp else ROW_INNER_RADIUS,
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                label = "SegEndRadius",
            )
            val containerColor by animateColorAsState(
                targetValue = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "SegBg",
            )
            val contentColor by animateColorAsState(
                targetValue = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "SegFg",
            )
            val shape = RoundedCornerShape(
                topStart = startRadius.coerceAtLeast(0.dp),
                bottomStart = startRadius.coerceAtLeast(0.dp),
                topEnd = endRadius.coerceAtLeast(0.dp),
                bottomEnd = endRadius.coerceAtLeast(0.dp),
            )
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = shape,
                color = containerColor.copy(alpha = if (enabled) 1f else DISABLED_ALPHA),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { if (!isSelected) onSelect(value) },
                        )
                        .semantics { selected = isSelected }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = contentColor.copy(alpha = if (enabled) 1f else DISABLED_ALPHA),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private enum class AdapteLazyPageKey { Header, Footer }

/**
 * LazyColumn variant of [AdaptePageScaffold] for pages with reorderable lists while keeping the
 * exact same top bar, scaling page title, note, and safe-drawing insets.
 */
@Composable
fun AdapteLazyPageScaffold(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
    isLoading: Boolean = false,
    listState: LazyListState = rememberLazyListState(),
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(letterSpacing = 0.sp),
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
        ) {
            AdaptePageHeader(onBackClick = onBackClick, isLoading = isLoading, actions = actions)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScrollbar(listState),
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                item(key = AdapteLazyPageKey.Header) {
                    Column(modifier = Modifier.padding(bottom = 24.dp)) {
                        PageTitle(
                            text = title,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp),
                        )
                        if (!note.isNullOrEmpty()) {
                            Text(
                                text = note,
                                fontSize = 16.sp,
                                lineHeight = 23.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                            )
                        }
                    }
                }
                content()
                item(key = AdapteLazyPageKey.Footer) {
                    Column {
                        Spacer(modifier = Modifier.height(40.dp))
                        Spacer(
                            modifier = Modifier.windowInsetsBottomHeight(
                                WindowInsets.navigationBars.union(WindowInsets.ime)
                            )
                        )
                    }
                }
            }
        }
    }
}

/** Large page title. Shrinks until its longest word fits a line, so a word never breaks in the middle. */
@Composable
internal fun PageTitle(text: String, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.copy(
        fontSize = 34.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
    BoxWithConstraints(modifier) {
        val wordWidth = remember(text, style, measurer) {
            text.split(' ').maxOf { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width }
        }
        // One percent spare: glyph widths do not scale exactly with the font size.
        val scale = if (wordWidth > constraints.maxWidth) 0.99f * constraints.maxWidth / wordWidth else 1f
        Text(
            text = text,
            style = style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight * scale),
            modifier = Modifier.semantics { heading() },
        )
    }
}

/** Pill-shaped search input shared by settings search and top bar search. */
@Composable
fun AdapteSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    autoFocus: Boolean = true,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(autoFocus) {
        if (autoFocus && query.isEmpty()) focusRequester.requestFocus()
    }
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .focusRequester(focusRequester),
        placeholder = {
            Text(
                text = placeholder,
                fontSize = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        textStyle = TextStyle(
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 17.sp,
        ),
        singleLine = true,
        shape = CircleShape,
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close_24dp),
                        contentDescription = stringResource(R.string.action_clear),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else null,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            cursorColor = MaterialTheme.colorScheme.primary,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
    )
}

/** Collects visible rows inside [AdapteSettingGroup] so outer and inner corners stay exact even with conditional items. */
class AdapteGroupScope internal constructor() {
    internal val rows = mutableListOf<@Composable (Shape) -> Unit>()

    fun row(content: @Composable (Shape) -> Unit) {
        rows += content
    }
}

/** Muted header above a group of rows. */
@Composable
internal fun AdapteGroupTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            .semantics { heading() },
    )
}

/** Section with an optional muted header and grouped rows separated by a 3dp gap. */
@Composable
fun AdapteSettingGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    content: AdapteGroupScope.() -> Unit,
) {
    val scope = AdapteGroupScope().apply(content)
    if (scope.rows.isEmpty()) return
    Column(modifier = modifier.padding(top = 24.dp)) {
        if (!title.isNullOrEmpty()) {
            AdapteGroupTitle(title)
        }
        Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
            val count = scope.rows.size
            scope.rows.forEachIndexed { index, render ->
                render(groupRowShape(index, count))
            }
        }
    }
}

@Composable
private fun AdapteRowContainer(
    shape: Shape,
    modifier: Modifier = Modifier,
    interactionModifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable RowScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_MIN_HEIGHT)
                .then(interactionModifier)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

@Composable
private fun RowScope.AdapteRowTexts(
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val baseTitleColor = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val titleColor = if (enabled) baseTitleColor else baseTitleColor.copy(alpha = DISABLED_ALPHA)
    val subtitleColor = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA)

    Column(modifier = Modifier.weight(1f)) {
        Text(
            text = title,
            fontSize = 17.sp,
            lineHeight = 23.sp,
            fontWeight = FontWeight.Medium,
            color = titleColor,
        )
        if (!subtitle.isNullOrEmpty()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                color = subtitleColor,
            )
        }
    }
}

/** Navigation row opening a subsection or another screen. */
@Composable
fun AdapteNavRow(
    title: String,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    AdapteRowContainer(
        shape = shape,
        modifier = modifier,
        interactionModifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        AdapteRowTexts(title = title, subtitle = subtitle, enabled = enabled)
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right_24dp),
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA),
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Toggle row with a Material 3 switch and unified TalkBack switch semantics. */
@Composable
fun AdapteSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    AdapteRowContainer(
        shape = shape,
        modifier = modifier,
        interactionModifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
    ) {
        AdapteRowTexts(title = title, subtitle = subtitle, enabled = enabled)
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                uncheckedBorderColor = Color.Transparent,
                disabledCheckedThumbColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = DISABLED_ALPHA),
                disabledCheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = DISABLED_ALPHA),
                disabledUncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA),
                disabledUncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = DISABLED_ALPHA),
                disabledUncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/** Row showing the current value on the trailing side; tap opens a choice or input sheet. */
@Composable
fun AdapteValueRow(
    title: String,
    value: String,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    AdapteRowContainer(
        shape = shape,
        modifier = modifier,
        interactionModifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        AdapteRowTexts(title = title, subtitle = subtitle, enabled = enabled)
        Text(
            text = value,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.End,
            color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 136.dp),
        )
    }
}

/** Action row triggering an immediate command, external screen, or destructive confirmation. */
@Composable
fun AdapteActionRow(
    title: String,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    AdapteRowContainer(
        shape = shape,
        modifier = modifier,
        interactionModifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        AdapteRowTexts(title = title, subtitle = subtitle, enabled = enabled, danger = danger)
    }
}

/** Navigation row with a drag handle for reorderable grouped lists (e.g. subscriptions). */
@Composable
fun AdapteDraggableNavRow(
    title: String,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dragHandleModifier: Modifier = Modifier,
    subtitle: String? = null,
    shadowElevation: Dp = 0.dp,
    moveUpAction: Pair<String, () -> Boolean>? = null,
    moveDownAction: Pair<String, () -> Boolean>? = null,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = shadowElevation,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_MIN_HEIGHT),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = ROW_MIN_HEIGHT)
                    .clickable(onClick = onClick)
                    .semantics {
                        val actions = buildList {
                            moveUpAction?.let { (label, fn) -> add(CustomAccessibilityAction(label, fn)) }
                            moveDownAction?.let { (label, fn) -> add(CustomAccessibilityAction(label, fn)) }
                        }
                        if (actions.isNotEmpty()) customActions = actions
                    }
                    .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AdapteRowTexts(title = title, subtitle = subtitle)
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_right_24dp),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .then(dragHandleModifier)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_drag_handle_24dp),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** Toggle row with an optional trailing circular move-up button (used by Auto failover order). */
@Composable
fun AdapteSwitchWithUpRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    upLabel: String? = null,
    onMoveUp: (() -> Unit)? = null,
    moveDownLabel: String? = null,
    onMoveDown: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_MIN_HEIGHT),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = ROW_MIN_HEIGHT)
                    .toggleable(
                        value = checked,
                        enabled = enabled,
                        role = Role.Switch,
                        onValueChange = onCheckedChange,
                    )
                    .semantics {
                        val actions = buildList {
                            if (onMoveUp != null && upLabel != null) {
                                add(CustomAccessibilityAction(upLabel) { onMoveUp(); true })
                            }
                            if (onMoveDown != null && moveDownLabel != null) {
                                add(CustomAccessibilityAction(moveDownLabel) { onMoveDown(); true })
                            }
                        }
                        if (actions.isNotEmpty()) customActions = actions
                    }
                    .padding(
                        start = 20.dp,
                        end = if (onMoveUp != null) 12.dp else 20.dp,
                        top = 12.dp,
                        bottom = 12.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AdapteRowTexts(title = title, subtitle = subtitle, enabled = enabled)
                Switch(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = enabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                        checkedTrackColor = MaterialTheme.colorScheme.primary,
                        uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        uncheckedBorderColor = Color.Transparent,
                        disabledCheckedThumbColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = DISABLED_ALPHA),
                        disabledCheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = DISABLED_ALPHA),
                        disabledUncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA),
                        disabledUncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = DISABLED_ALPHA),
                        disabledUncheckedBorderColor = Color.Transparent,
                    ),
                )
            }
            if (onMoveUp != null && upLabel != null) {
                Surface(
                    onClick = onMoveUp,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(48.dp)
                        .semantics { contentDescription = upLabel },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_upward_24dp),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Bottom sheet for grouped actions, info rows, and/or a primary confirmation pill button.
 * Matches the prototype sheet layout (Add, Subscription Info, Auto Intro, Share, Delete confirm).
 * Reevaluate [ExperimentalMaterial3Api] when Material 3 stabilizes ModalBottomSheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdapteActionBottomSheet(
    title: String,
    onDismiss: () -> Unit,
    note: String? = null,
    confirmLabel: String? = null,
    onConfirm: (() -> Unit)? = null,
    rows: AdapteGroupScope.() -> Unit = {},
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val scope = AdapteGroupScope().apply(rows)
    // The main screen keeps the theme letter spacing, so the sheet sets the page one itself.
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(letterSpacing = 0.sp),
    ) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = SHEET_TOP_RADIUS, topEnd = SHEET_TOP_RADIUS),
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            dragHandle = null,
            contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 24.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = title,
                        fontSize = 24.sp,
                        lineHeight = 30.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .padding(horizontal = 12.dp)
                            .semantics { heading() },
                    )
                    if (!note.isNullOrEmpty()) {
                        Text(
                            text = note,
                            fontSize = 16.sp,
                            lineHeight = 23.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                        )
                    }
                    if (scope.rows.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(20.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
                            val count = scope.rows.size
                            scope.rows.forEachIndexed { index, render ->
                                render(groupRowShape(index, count))
                            }
                        }
                    }
                }
                if (confirmLabel != null && onConfirm != null) {
                    Spacer(modifier = Modifier.height(if (scope.rows.isNotEmpty()) 12.dp else 20.dp))
                    Button(
                        onClick = onConfirm,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp),
                        shape = CircleShape,
                        contentPadding = PaddingValues(vertical = 16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Text(
                            text = confirmLabel,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Searchable choice bottom sheet for picking an optional profile (e.g. entry/exit proxy).
 * Reevaluate [ExperimentalMaterial3Api] when Material 3 stabilizes ModalBottomSheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdapteSearchableChoiceBottomSheet(
    title: String,
    options: List<String>,
    selectedValue: String,
    emptyLabel: String,
    searchPlaceholder: String,
    emptySearchText: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    note: String? = null,
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(options, query) {
        val needle = query.trim()
        if (needle.isEmpty()) options else options.filter { it.contains(needle, ignoreCase = true) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = SHEET_TOP_RADIUS, topEnd = SHEET_TOP_RADIUS),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 24.dp),
        ) {
            Text(
                text = title,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .semantics { heading() },
            )
            if (!note.isNullOrEmpty()) {
                Text(
                    text = note,
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                )
            }
            if (options.isNotEmpty()) {
                AdapteSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = searchPlaceholder,
                    autoFocus = false,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            val choices = buildList {
                if (query.isBlank()) add("" to emptyLabel)
                filtered.forEach { add(it to it) }
            }
            if (choices.isEmpty()) {
                Text(
                    text = emptySearchText,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(ROW_GAP),
                ) {
                    val count = choices.size
                    items(count, key = { idx -> "${idx}_${choices[idx].first}" }) { idx ->
                        val (value, label) = choices[idx]
                        AdapteChoiceRow(
                            title = label,
                            selected = value == selectedValue,
                            shape = groupRowShape(idx, count),
                            onClick = { onSelect(value) },
                        )
                    }
                }
            }
        }
    }
}

/** Non-interactive informational row. */
@Composable
fun AdapteInfoRow(
    title: String,
    shape: Shape,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    AdapteRowContainer(shape = shape, modifier = modifier) {
        AdapteRowTexts(title = title, subtitle = subtitle)
    }
}

/** Selectable choice row used inside bottom sheets. */
@Composable
fun AdapteChoiceRow(
    title: String,
    selected: Boolean,
    shape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    AdapteRowContainer(
        shape = shape,
        containerColor = if (selected) MaterialTheme.colorScheme.surfaceContainerHighest
        else MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier,
        interactionModifier = Modifier.selectable(
            selected = selected,
            enabled = enabled,
            role = Role.RadioButton,
            onClick = onClick,
        ),
    ) {
        AdapteRowTexts(title = title, subtitle = subtitle, enabled = enabled)
        if (selected) {
            Icon(
                painter = painterResource(R.drawable.ic_fab_check),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

data class SheetChoice<T>(
    val value: T,
    val title: String,
    val subtitle: String? = null,
    val enabled: Boolean = true,
)

/**
 * Bottom sheet for picking one option from a grouped list.
 * Reevaluate [ExperimentalMaterial3Api] when Material 3 stabilizes ModalBottomSheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> AdapteChoiceBottomSheet(
    title: String,
    options: List<SheetChoice<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    note: String? = null,
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = SHEET_TOP_RADIUS, topEnd = SHEET_TOP_RADIUS),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 24.dp),
        ) {
            Text(
                text = title,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .semantics { heading() },
            )
            if (!note.isNullOrEmpty()) {
                Text(
                    text = note,
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ROW_GAP),
            ) {
                val count = options.size
                options.forEachIndexed { index, option ->
                    AdapteChoiceRow(
                        title = option.title,
                        subtitle = option.subtitle,
                        selected = option.value == selectedValue,
                        enabled = option.enabled,
                        shape = groupRowShape(index, count),
                        onClick = { onSelect(option.value) },
                    )
                }
            }
        }
    }
}

/**
 * Bottom sheet for editing a single text setting.
 * [onConfirm] returns null on success (dismisses the sheet) or an error message to show inline.
 * Reevaluate [ExperimentalMaterial3Api] when Material 3 stabilizes ModalBottomSheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdapteInputBottomSheet(
    title: String,
    initialValue: String,
    onConfirm: (String) -> String?,
    onDismiss: () -> Unit,
    note: String? = null,
    placeholder: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    confirmLabel: String = stringResource(R.string.server_reorder_done),
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    var fieldValue by rememberSaveable(initialValue, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialValue, selection = TextRange(initialValue.length)))
    }
    var errorText by rememberSaveable(initialValue) { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }

    fun submit() {
        val error = onConfirm(fieldValue.text)
        if (error == null) {
            onDismiss()
        } else {
            errorText = error
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = SHEET_TOP_RADIUS, topEnd = SHEET_TOP_RADIUS),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) },
    ) {
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 24.dp),
        ) {
            Text(
                text = title,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .semantics { heading() },
            )
            if (!note.isNullOrEmpty()) {
                Text(
                    text = note,
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
            OutlinedTextField(
                value = fieldValue,
                onValueChange = {
                    fieldValue = it
                    if (errorText != null) errorText = null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                placeholder = placeholder?.let {
                    { Text(text = it, fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                },
                isError = errorText != null,
                supportingText = errorText?.let { err ->
                    { Text(text = err, color = MaterialTheme.colorScheme.error) }
                },
                textStyle = TextStyle(
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                singleLine = singleLine,
                maxLines = if (singleLine) 1 else 5,
                shape = RoundedCornerShape(20.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    errorContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    errorBorderColor = MaterialTheme.colorScheme.error,
                    cursorColor = MaterialTheme.colorScheme.primary,
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    imeAction = if (singleLine) ImeAction.Done else ImeAction.Default,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { submit() },
                ),
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = { submit() },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
                shape = CircleShape,
                contentPadding = PaddingValues(vertical = 16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Text(
                    text = confirmLabel,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
