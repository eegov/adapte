package com.v2ray.ang.ui.mobile.subscriptions

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.mobile.compose.AdapteActionBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.server.ServerGroupActivity
import com.v2ray.ang.ui.mobile.server.ServerHttpActivity
import com.v2ray.ang.ui.mobile.server.ServerHysteria2Activity
import com.v2ray.ang.ui.mobile.server.ServerMasqueActivity
import com.v2ray.ang.ui.mobile.server.ServerProxyChainActivity
import com.v2ray.ang.ui.mobile.server.ServerShadowsocksActivity
import com.v2ray.ang.ui.mobile.server.ServerSocksActivity
import com.v2ray.ang.ui.mobile.server.ServerTrojanActivity
import com.v2ray.ang.ui.mobile.server.ServerVlessActivity
import com.v2ray.ang.ui.mobile.server.ServerVmessActivity
import com.v2ray.ang.ui.mobile.server.ServerWireguardActivity

internal data class ManualProtocolOption(
    val configType: EConfigType,
    val label: String,
)

/** Protocol order matching the approved prototype PG.manual. */
internal val MANUAL_SERVER_PROTOCOLS: List<ManualProtocolOption> = listOf(
    ManualProtocolOption(EConfigType.VLESS, "VLESS"),
    ManualProtocolOption(EConfigType.VMESS, "VMess"),
    ManualProtocolOption(EConfigType.TROJAN, "Trojan"),
    ManualProtocolOption(EConfigType.SHADOWSOCKS, "Shadowsocks"),
    ManualProtocolOption(EConfigType.HYSTERIA2, "Hysteria2"),
    ManualProtocolOption(EConfigType.WIREGUARD, "WireGuard"),
    ManualProtocolOption(EConfigType.SOCKS, "SOCKS"),
    ManualProtocolOption(EConfigType.HTTP, "HTTP"),
    ManualProtocolOption(EConfigType.MASQUE, "MASQUE"),
)

internal val MANUAL_MULTI_SERVER_TYPES: List<EConfigType> = listOf(
    EConfigType.POLICYGROUP,
    EConfigType.PROXYCHAIN,
)

/** Builds an intent for the existing protocol editor activity without changing protocol forms. */
internal fun createManualServerIntent(
    context: Context,
    createConfigType: Int,
    subscriptionId: String,
): Intent = when (createConfigType) {
    EConfigType.POLICYGROUP.value -> Intent(context, ServerGroupActivity::class.java)
    EConfigType.PROXYCHAIN.value -> Intent(context, ServerProxyChainActivity::class.java)
    EConfigType.VMESS.value -> Intent(context, ServerVmessActivity::class.java)
    EConfigType.VLESS.value -> Intent(context, ServerVlessActivity::class.java)
    EConfigType.SHADOWSOCKS.value -> Intent(context, ServerShadowsocksActivity::class.java)
    EConfigType.SOCKS.value -> Intent(context, ServerSocksActivity::class.java)
    EConfigType.HTTP.value -> Intent(context, ServerHttpActivity::class.java)
    EConfigType.TROJAN.value -> Intent(context, ServerTrojanActivity::class.java)
    EConfigType.WIREGUARD.value -> Intent(context, ServerWireguardActivity::class.java)
    EConfigType.HYSTERIA2.value -> Intent(context, ServerHysteria2Activity::class.java)
    EConfigType.MASQUE.value -> Intent(context, ServerMasqueActivity::class.java)
    else -> Intent(context, ServerHttpActivity::class.java).apply {
        putExtra("createConfigType", createConfigType)
    }
}.apply {
    putExtra("subscriptionId", subscriptionId)
}

/** Bottom sheet "Добавить" replacing the 14-item import list (prototype AAdd.dc.html). */
@Composable
internal fun AdapteAddSheet(
    onPasteClipboard: () -> Unit,
    onScanQr: () -> Unit,
    onChooseFile: () -> Unit,
    onCreateManually: () -> Unit,
    onDismiss: () -> Unit,
) {
    AdapteActionBottomSheet(
        title = stringResource(R.string.add_sheet_title),
        onDismiss = onDismiss,
    ) {
        row { shape ->
            AdapteActionRow(
                title = stringResource(R.string.add_paste_clipboard),
                subtitle = stringResource(R.string.add_paste_clipboard_sub),
                shape = shape,
                onClick = {
                    onDismiss()
                    onPasteClipboard()
                },
            )
        }
        row { shape ->
            AdapteActionRow(
                title = stringResource(R.string.add_scan_qr),
                shape = shape,
                onClick = {
                    onDismiss()
                    onScanQr()
                },
            )
        }
        row { shape ->
            AdapteActionRow(
                title = stringResource(R.string.add_choose_file),
                shape = shape,
                onClick = {
                    onDismiss()
                    onChooseFile()
                },
            )
        }
        row { shape ->
            AdapteActionRow(
                title = stringResource(R.string.add_create_manually),
                subtitle = stringResource(R.string.add_create_manually_sub),
                shape = shape,
                onClick = {
                    onDismiss()
                    onCreateManually()
                },
            )
        }
    }
}

/** Full-screen manual creation chooser (prototype PG.manual). */
@Composable
internal fun ManualCreateScreen(
    onSelectConfigType: (Int) -> Unit,
    onBackClick: () -> Unit,
    onCreateSubscription: (() -> Unit)? = null,
) {
    BackHandler(onBack = onBackClick)
    AdaptePageScaffold(
        title = stringResource(R.string.add_create_manually),
        onBackClick = onBackClick,
    ) {
        AdapteSettingGroup(title = stringResource(R.string.manual_section_server)) {
            MANUAL_SERVER_PROTOCOLS.forEach { protocol ->
                row { shape ->
                    AdapteNavRow(
                        title = protocol.label,
                        shape = shape,
                        onClick = { onSelectConfigType(protocol.configType.value) },
                    )
                }
            }
        }
        AdapteSettingGroup(title = stringResource(R.string.manual_section_multi)) {
            row { shape ->
                AdapteNavRow(
                    title = stringResource(R.string.manual_policy_group),
                    subtitle = stringResource(R.string.manual_policy_group_sub),
                    shape = shape,
                    onClick = { onSelectConfigType(EConfigType.POLICYGROUP.value) },
                )
            }
            row { shape ->
                AdapteNavRow(
                    title = stringResource(R.string.manual_proxy_chain),
                    subtitle = stringResource(R.string.manual_proxy_chain_sub),
                    shape = shape,
                    onClick = { onSelectConfigType(EConfigType.PROXYCHAIN.value) },
                )
            }
        }
        if (onCreateSubscription != null) {
            AdapteSettingGroup(title = stringResource(R.string.manual_section_subscription)) {
                row { shape ->
                    AdapteNavRow(
                        title = stringResource(R.string.manual_subscription_or_group),
                        subtitle = stringResource(R.string.manual_subscription_or_group_sub),
                        shape = shape,
                        onClick = onCreateSubscription,
                    )
                }
            }
        }
    }
}
