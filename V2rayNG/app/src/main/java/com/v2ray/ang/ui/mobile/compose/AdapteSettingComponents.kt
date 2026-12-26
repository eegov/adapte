package com.v2ray.ang.ui.mobile.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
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
            AdaptePageHeader(onBackClick = onBackClick, isLoading = isLoading, actions = actions)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScrollbar(scrollState)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp),
            ) {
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
                headerExtra?.invoke()
                content()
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

/** Back button, page actions and the loading line. Shared by the scrolling and the lazy page. */
@Composable
internal fun AdaptePageHeader(
    onBackClick: () -> Unit,
    isLoading: Boolean,
    actions: @Composable RowScope.() -> Unit,
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onBackClick, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_left_24dp),
                    contentDescription = stringResource(R.string.acc_back),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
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
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable RowScope.() -> Unit,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape),
        shape = shape,
        color = containerColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_MIN_HEIGHT)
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
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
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
        modifier = modifier.toggleable(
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
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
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
        modifier = modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        AdapteRowTexts(title = title, subtitle = subtitle, enabled = enabled, danger = danger)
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
        modifier = modifier.selectable(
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
    var fieldValue by remember(initialValue) {
        mutableStateOf(TextFieldValue(initialValue, selection = TextRange(initialValue.length)))
    }
    var errorText by remember(initialValue) { mutableStateOf<String?>(null) }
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
                onClick = ::submit,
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
