package com.v2ray.ang.ui.mobile.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The same page as [AdaptePageScaffold] for lists that can grow to hundreds of rows. */
@Composable
fun AdapteLazyPageScaffold(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    note: String? = null,
    isLoading: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
    /** Stays under the header while the list scrolls. */
    pinned: @Composable () -> Unit = {},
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
            pinned()
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScrollbar(listState),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 40.dp),
            ) {
                item(key = "page-title") {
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
                content()
                item(key = "page-end") {
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars.union(WindowInsets.ime)))
                }
            }
        }
    }
}

/** A group whose rows are separate lazy items. Looks like [AdapteSettingGroup]. */
fun <T> LazyListScope.adapteRows(
    items: List<T>,
    key: (T) -> String,
    title: String? = null,
    row: @Composable (item: T, shape: Shape) -> Unit,
) {
    if (items.isEmpty()) return
    itemsIndexed(items, key = { _, item -> key(item) }) { index, item ->
        Column(Modifier.padding(top = if (index == 0) 24.dp else ROW_GAP)) {
            if (index == 0 && !title.isNullOrEmpty()) AdapteGroupTitle(title)
            row(item, groupRowShape(index, items.size))
        }
    }
}
