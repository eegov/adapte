package com.v2ray.ang.ui.mobile.settings

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteInfoRow
import com.v2ray.ang.ui.mobile.compose.AdapteLazyPageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSearchField
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.adapteRows
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.LogcatViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The app log. Actions stand above the entries: there can be thousands of lines. */
@Composable
internal fun AdapteLogScreen(viewModel: LogcatViewModel, onBackClick: () -> Unit, onShare: () -> Unit) {
    val context = LocalContext.current
    val entries by viewModel.logEntries.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    val today = remember(entries) { SimpleDateFormat("MM-dd", Locale.US).format(Date()) }

    AdapteLazyPageScaffold(
        title = stringResource(R.string.log_title),
        onBackClick = onBackClick,
        isLoading = isLoading,
        actions = {
            IconButton(
                onClick = {
                    searching = !searching
                    if (!searching) viewModel.filter("")
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_search_24dp),
                    contentDescription = stringResource(R.string.acc_search),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            IconButton(onClick = viewModel::loadLogcat, modifier = Modifier.size(48.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_restore_24dp),
                    contentDescription = stringResource(R.string.acc_refresh),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        },
        pinned = {
            if (searching) {
                AdapteSearchField(
                    query = query,
                    onQueryChange = viewModel::filter,
                    placeholder = stringResource(R.string.menu_item_search),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        },
    ) {
        item(key = "actions") {
            val hasEntries = entries.isNotEmpty()
            AdapteSettingGroup {
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.logcat_copy),
                        shape = shape,
                        enabled = hasEntries,
                        onClick = viewModel::copyLogcat,
                    )
                }
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.logcat_share),
                        shape = shape,
                        enabled = hasEntries,
                        onClick = onShare,
                    )
                }
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.logcat_clear),
                        shape = shape,
                        // The search may hide every line, so an empty list does not mean an empty log.
                        onClick = viewModel::clearLogcat,
                    )
                }
            }
        }
        if (entries.isEmpty() && !isLoading) {
            item(key = "empty") {
                AdapteSettingGroup {
                    row { shape -> AdapteInfoRow(title = stringResource(R.string.log_empty), shape = shape) }
                }
            }
        }
        adapteRows(entries, key = { it.key }) { entry, shape ->
            val line = remember(entry.text, today) { parseLogcatLine(entry.text, today) }
            AdapteInfoRow(
                title = line.title,
                subtitle = line.message,
                shape = shape,
                modifier = Modifier
                    .clip(shape)
                    .combinedClickable(
                        onClick = {},
                        onLongClickLabel = stringResource(R.string.logcat_copy),
                        onLongClick = { Utils.setClipboard(context, entry.text) },
                    ),
            )
        }
    }
}
