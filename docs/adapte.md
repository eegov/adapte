# Adapté

**English** · [Русский](adapte.ru.md)

Adapté selects a server based on connection checks. You can compare servers in one subscription or rank several groups in order of preference. When you switch from Wi-Fi to mobile data, Adapté checks reachability again. If the current server still works, changing networks alone won't trigger a switch.

## Auto failover

On phones, Auto turns on for the first subscription with a URL if the group has no inbound or outbound chain and you haven't saved or paused auto failover before. Add other groups in the order you want. If you delete that first subscription without changing the settings and no other subscription has a URL, Auto turns on for the next one you add. On TV you enable it manually.

1. Open **Settings → Auto**.
2. Turn on the subscriptions you need. Tap the up arrow to move your main subscription to the top. Changes are saved at once.
3. Start the VPN with a regular profile in one of these groups. Switching requires at least two eligible profiles.

Priorities are independent of tab order. When you first open older settings with no explicit priorities, Adapté uses subscription order. To disable failover, turn off **Enabled**. Adapté remembers the order and the unused subscriptions for the next time. Subscription refresh has its own settings.

Auto works in regular VPN mode. It skips custom JSON configurations, chains, balancers, groups with inbound or outbound chains and profiles that use a browser dialer. Selecting a profile outside the chosen groups leaves it under manual control. Reconnect if a subscription refresh changes the active profile's ID or configuration.

### Pin a server

Tap **Auto** or **Pinned** on the floating connection bar or on the **Traffic** tab. The flag outline has a rotating wavy edge in Auto and settles into a circle when pinned. Pinning stops failover checks, backup searches, returns to higher priorities and speed-based switches. If the pinned server fails, choose another server yourself. When Auto can replace an unresponsive server, tap **Find a replacement** to resume Auto.

Pinning preserves your groups, their order and advanced settings. It survives VPN and app restarts and manual server selections. Checks resume immediately when you switch back to Auto. With no groups selected, the button says **Enable Auto**. It opens a sheet with the proposed order, where you can turn Auto on or change the order first. If no subscription is suitable, it opens the Auto screen.

Auto can also be inactive because the server is outside your groups, its type or group is unsupported, there are no alternatives, or a subscription change requires a reconnect. The same status appears in proxy-only and root modes. Tap it to open failover settings.

### Advanced settings

Open **Fine-tuning** on the Auto screen. **Reset to defaults** resets all six fields and keeps your groups. Changes are saved at once.

| Setting | Default | Range | Purpose |
| --- | ---: | ---: | --- |
| Check connection every | 30 s | 5-3600 s | Pause between routine checks |
| Retry search after | 5 s | 1-60 s | Delay before retrying, including after an unsuccessful backup search |
| Wait for reply | 5 s | 1-60 s | Time allowed for a single probe |
| Check primary subscription every | 90 s | 5-3600 s | Delay before checking higher priorities and between failed attempts |
| Compare servers every | 300 s | 10-86400 s | How often to download test data on a healthy connection |
| Minimum speed | 16 KiB/s | 1-1024 KiB/s | Download threshold including connection setup |

Requests take additional time. Scheduled tests run on the next cycle after the interval expires.

### Switching and returning

**Finding a backup.** The monitor tracks the underlying network, excluding its own VPN. On startup, after failures and during scheduled speed tests it downloads data from Cloudflare through the active server. Other cycles use a short HTTP request to the latency test URL.

After a network change on the primary tier with a backup available, Adapté starts a second Cloudflare download after 3 seconds if the first hasn't passed. The second gets 1 second if the first is still running, or the full timeout after an early error. Either success keeps the current server.

With a local proxy, Adapté can also check Google. After a network change it does so on a Cloudflare error, after 900 ms without initial data or after a transfer stalls for more than 1.5 seconds. Cloudflare traffic cancels the Google download. If both Cloudflare probes fail, a Google transfer already in progress gets up to 1 more second.

In a routine cycle, Adapté records the first failure immediately and may check Google during the retry delay. A successful response keeps the server. If return confirmation is due, Adapté checks the primary server immediately. Without a local proxy it skips extra downloads on the active server to keep probe slots available for candidates.

After two consecutive failures, Adapté tests up to three candidates in parallel. Group priority comes first. Within a group the first server to pass the download test wins. If none pass, the current profile stays active and the search resumes after the retry delay. Auto never switches traffic to a direct connection.

The first round uses Cloudflare. A server tested during the network change or earlier in this round may be tested again. For instance, cached results expiring can move the queue back to the start.

Once every available candidate has failed to qualify through Cloudflare at least once, the next batch uses Google. Subsequent batches alternate between the two endpoints, each with its own queue. A core restart preserves progress while the network, groups, active server and probe settings remain unchanged.

An exception on one candidate leaves the other probes running. Adapté waits for the retry delay before trying that candidate again.

**Returning to the primary tier.** A network change on a backup triggers a search of higher-priority groups on the first available cycle. On the same network the return interval applies. After the first success (1/2), the confirmation delay is 10 seconds or the return interval, whichever is shorter.

The same server with unchanged settings must pass both a short check and a Cloudflare download twice. Candidate latency normally has to be below 2000 ms. If the backup's short check fails or takes at least 1500 ms, any successful candidate response within the timeout is enough. If Google confirms the backup after an error, the 2000 ms threshold still applies.

A profile switch restarts the core inside the VPN. Open connections may drop. If the new profile fails to start, Adapté tries to restore the previous one.

### Choosing a faster server

On a healthy connection, Adapté compares up to three candidates per pass, usually at least 90 seconds apart. Below 100 ms latency it skips comparisons. A switch requires two measurements showing an improvement of at least 100 ms and 30%, candidate latency below 1500 ms and a successful download. The confirmation delay is up to 10 seconds.

Comparisons normally stay in the current group. At 2500 ms or more, or after a failed short check, they may include backups. After switching, speed comparisons pause for two minutes. Emergency failover remains available.

### Background ranking

The service caches up to 512 entries in memory. Short checks expire after 10 minutes and downloads after 5 minutes. An error clears the previous score immediately. The server becomes eligible for background checks again after 3 minutes. Network, configuration or test condition changes invalidate earlier results for ranking.

The cache helps decide who to test first. Switching requires fresh measurements. Background checks preserve profile order and stay out of the event log.

* Between routine checks the scheduler runs up to two background HTTP requests at once, leaving one of three slots for urgent work. It checks up to 120 profiles on the first pass with a one-second pause between batches, then up to two profiles every 90 seconds. Background checks skip the 64 KiB download and pause during emergency searches and switch confirmations.
* In the virtual-time test, checking 98 eligible candidates in a group of 100 must take at most 85 seconds with most simulated responses taking 450 ms. Actual time and traffic depend on the protocol, network and test endpoint.

### Probe limits

* At 16 KiB/s a 64 KiB download gets up to 4 seconds. A shorter configured timeout takes precedence. At 300-second intervals, scheduled tests alone use about 18 MiB per day, excluding overhead, retries and backup checks.
* Through the local proxy, Adapté reads the first 64 KiB without compression. Routing rules affect the path. For candidates and with the local proxy disabled, the library reports only the HTTP time including the entire body. Adapté uses the same time threshold. The response size is unknown, so a large file can make the estimated speed too low.
* A JNI call can keep running after a timeout or network change. Adapté discards late results without caching them. At most three native Auto probes can run at once, including background checks. Each holds its slot until it finishes, so waiting for a slot can extend the search.

## Active server and diagnostics

On phones, Adapté uses three bottom tabs: **Servers** (the start screen), **Traffic** and **Settings**. A floating connection bar sits above the navigation bar on **Servers** and **Settings** and hides on **Traffic**. It shows the active or selected server with its flag outline, live `Proxy` and `Direct` download speeds (or connection status), an **Auto / Pinned** button and a power button. Tap the left or middle part of the bar to open **Traffic**; long press it to locate the active server in the list.

**Traffic tab** shows a compact connection card with the server's flag, name, group, protocol, elapsed time and a latency chip in the header. Adapté checks the connection when it starts and about every 30 seconds while the app is open. Tap the latency chip to check manually. Latency up to 150 ms is green, up to 400 ms yellow and higher values red. The replacement search message appears only when Auto is looking for a backup. A server timeout alone indicates a failed check. Tap the server title area to open the server card. Below the card, two tiles show live `Proxy` and `Direct` speeds plus session totals; tap either tile for a breakdown of download, upload and total bytes (the `Direct` sheet notes that it counts traffic routed through Xray's direct outbound and excludes apps bypassed around the VPN). The bottom section lists the last two automatic server switches (tap an entry for its HTTP and 64 KiB probe measurements) and opens the full **Journal** (Diagnostics).

Adapté rejects a profile at startup or during checks if its settings cannot produce a server connection. Manual startup shows the reason. Auto skips an invalid backup and keeps the current connection.

If a selected chain lacks a server, Adapté explains why it cannot start the VPN. An existing connection continues until the next start. Subscription entry and exit servers cannot replace the selected server. If a routing rule's server was removed or cannot be configured, traffic for that rule uses the selected server or the selected group's balancer.

**Server list.** The **Servers** tab opens directly with a branded header (`Test latencies`, `Search`, `More`), compact subscription chips with server counts and a **+** button to add a subscription or server from the clipboard, a QR code, a file or **Create manually**. Above the list, a sort bar offers **Default**, **Latency**, **Name** and **Country** sorting with direction toggle plus a **Reorder / Save** toggle for manual drag-and-drop order. Non-default sort modes reorder the view without altering saved group order. Each server row shows a round flag, name, color-coded protocol/transport/security and latency (with a three-dot wave indicator while testing). Tap a server when the VPN is off to select it without starting the tunnel; tap another server while the VPN is on to switch directly without a toast banner. Tapping the running server selects it without restarting the VPN. Tap **⋮** on a row or long press it to open its card (test single server, share, edit or delete).

Each server shows its protocol, transport and security, for example `VLESS / XHTTP / REALITY`. Plain TCP and transport names that repeat the protocol are omitted. The `insecure` marker means the server certificate isn't verified. Custom JSON profiles show the protocol inside the configuration. Long names wrap to two lines.

**Manual switching.** Choosing another server keeps the VPN tunnel up as long as its settings stay the same. Connections may pause while Xray restarts. If the new server fails to start, Adapté shows an error and tries to restore the previous one. If that fails too, the VPN turns off. Changing tunnel settings such as the VPN DNS list creates a new tunnel. **More → Restart service** restarts the whole service.

**Server card.** The card shows the full name, group, protocol, transport, security and latency. Optional fields include port, SNI, fingerprint, ALPN, flow and XHTTP mode. It hides addresses, keys, passwords and SNI matching the address. Use the actions below to test latency, edit, share or delete. Opening a card leaves the VPN unchanged.

Long press a group chip or open **Settings → Subscriptions** to edit a group. The All group cannot be edited.

While the app is open, starting the VPN or switching automatically leaves the list and tab in place. Opening or resuming the app with an active VPN selects the active group, scrolls to the server and highlights it once. Rotation and returning from another screen preserve your position. Touching the list or searching cancels a pending jump. Long press the floating bar or use **More → Locate selected** to jump to the active profile manually. This also clears the search.

**Diagnostics** opens from **Settings** or from the **Traffic** tab's **Journal** row. The top of the screen explains why the server changed during the current VPN session: the time, the new server and the reason. Tap a change to see its measurements and the log entries before it. Auto checks, Server tests and the app log are below.

Select a subscription in **Server tests**. The latency test on the **Servers** tab respects search filters, and the report flags partial samples. A separate whole-group test preserves saved latencies and keeps results in memory until the next test. Tap a category to filter rows.

The report shows faster servers first after a test. In the server list, switching the sort bar back to **Default** restores the saved group order.

**Auto checks** keeps up to 100 events for the current VPN session. It shows when a search began, which server passed and whether the switch succeeded. The next return check time is the earliest possible start.

| Metric | Measurement |
| --- | --- |
| HTTP through profile | Short request time. Comparisons show only measurements used for that decision |
| 64 KiB probe | Test data request time |
| Switch | Time to prepare and start a new profile |

If the log stops at Offline after a network change, check network availability. For timeouts, check the backup and test endpoint. An emergency switch may have only a 64 KiB result for the candidate.

In settings, open **Appearance** and enable **Speed in notification**. Collapsed, the notification shows download rates for **Proxy** and **Direct** on one line; expanded, it shows separate download and upload lines for both. Direct counts traffic routed through Xray's direct outbound and excludes apps bypassed around the VPN. Turning speed display on or off takes effect without restarting the VPN. With speed hidden it reads Connected. Elapsed VPN time beside the app name continues through server changes. The notification offers Disconnect and Servers. Restart the service from the app. Counter polling pauses when the screen is off. Backup searches remain visible even with speed hidden.

With IPv6 disabled, Adapté skips IPv6 entries in the **For Android VPN** field of the DNS section when connecting. If none are usable, it uses 1.1.1.1. The saved list stays intact. Enable IPv6 and reconnect to use IPv6 addresses again.

## Settings

On phones, **Settings** is the third bottom tab (there is no side drawer). The root screen lists subscriptions, Auto, apps, routing, connection, appearance, server check, diagnostics, backup and About. The app log opens from Diagnostics, and updates are checked in About. DNS, the local proxy, fragmentation, the core, the tunnel and root are under **For advanced users**. The search at the top finds any setting by name.

**Apps**, **Routing** and **Asset files** share the same grouped Adapté layout. **Apps** lets you enable per-app selection, switch between **Bypass VPN** and **Via VPN**, search installed apps and apply changes immediately via an in-screen **Apply** banner while the VPN is running. **Routing** shows drag-reorderable rules above a fixed **Everything else → Via VPN** row, bottom sheets for presets and domain strategy, a unified rule editor and an in-screen **Apply** banner; editing, toggling, reordering, deleting or importing routing rules marks a VPN restart so changes take effect immediately on **Apply** or automatically when leaving the screen. **Asset files** displays `.dat` files with sizes and dates, a geo source selector and actions to update or add files.

## Appearance

Pop-up messages follow the theme. On Android 13+, Adapté provides a monochrome vector adaptive launcher icon that adapts to Material You wallpaper colors.

The app is gray when disconnected. Once connected, it uses the lightest saturated color from the active server's flag. Each color role has fixed brightness for legibility. Without a flag, Android supplies the Material You palette, with Adapté colors before Android 12. Choose the color source in **Appearance → App color**. **By phone wallpaper** always uses the system palette and requires Android 12.

If the name lacks a flag, Adapté looks up the exit country after connecting and shows its flag on the active row, floating bar, Traffic tab and notification. The request travels through the server to the address in **Connection check URL** over HTTPS only. Results last seven days. A flag in the name takes priority. Adapté skips the lookup for server groups and configurations where name resolution could bypass the VPN.

The wavy flag outline rotates only while the app is visible and the VPN is on in Auto mode. System animation settings and battery saver can disable movement. Android turns battery saver off while charging.

TV uses the [light and dark Adapté palettes](../V2rayNG/app/src/main/java/com/v2ray/ang/ui/mobile/compose/AdaptePalette.kt) or Dynamic Color regardless of the flag.

## Subscriptions

**Settings → Subscriptions** lists your subscriptions. Drag the handle on the right to change their order. **Update all** and **Update selected…** refresh them. Tap a subscription to change its name, updates and server filters, share it or delete it. The link, headers and proxy chain are under **Advanced**. Changes are saved at once.

The link stays hidden on these screens. To replace it, enter a new one under **Advanced → Link**. An empty field keeps the current link. Sharing a subscription reveals its link.

If the provider sends traffic, an expiry date or an announcement, a compact strip with traffic, expiry, a thin progress bar and quick **Info** and **Refresh** buttons appears above the subscription's servers. Tap **Info** for the full announcement text and the provider's support link.

## Subscription names and announcements

On import, Adapté uses the URL fragment as the name and falls back to the domain. On refresh it checks the `Profile-Title` header, an initial `#profile-title:` line and `Content-Disposition`, in that order. Manual names persist. Turn on **Use subscription name** to resume automatic updates.

Announcements from `Announce`, `#announce:` and `#notice:` appear as text. Tap to read the full message without following links. If the provider omits `Subscription-Userinfo`, Adapté leaves usage data blank. See [SubscriptionInfoParser.kt](../V2rayNG/app/src/main/java/com/v2ray/ang/handler/SubscriptionInfoParser.kt).

## WebDAV backup

Use HTTPS for WebDAV backups. HTTP can be allowed only for private, link-local and loopback IP addresses and for names ending in `.local`, `.lan` or `.home.arpa`. Adapté asks for confirmation before the first upload or restore over HTTP and again after the address changes. Over HTTP the password and server data travel unencrypted, and away from home they may end up on someone else's network. Redirects from HTTPS to HTTP are not followed. Restoring replaces all subscriptions, servers and settings, so Adapté asks for confirmation every time. An empty address turns WebDAV off.

## Ideas

These features are not implemented yet.

* Rounded subscription cards with drag handles and group actions.
* Pause the VPN on a known network where the router already runs a tunnel.
* Bind an app to a server or subscription and block traffic on failure. Switching can currently change the exit IP.

## Builds and data

The Play Store variant installs alongside the original client as `io.github.eegov.adapte`. F-Droid adds `.fdroid` and uses separate storage. Rebuilding locally leaves the phone untouched. To keep subscriptions during updates, use the same package, Android user profile and a compatible signature. Keep the debug key outside Git.

Adapté is based on [v2rayNG](https://github.com/2dust/v2rayNG). [Upstream sync](../.github/workflows/sync-upstream.yml) is scheduled daily at 03:17 UTC. For a manual merge on GitHub use **Sync fork → Update branch**. **Discard commits** removes the fork's own commits from the branch.

Adapté has its own version numbers, starting at 1.0.0. The release tag is `v` plus the number, digits only: the update check cannot read suffixes such as `-beta`. **About** also shows the v2rayNG version the build is based on. To raise the number, change `adapteVersion` in `V2rayNG/app/build.gradle.kts`. The Android version code follows it.

When distributing builds, retain the [license](../LICENSE), copyright notices and access to the corresponding source code.

* [Profile selection](../V2rayNG/app/src/main/java/com/v2ray/ang/service/AutoTierPolicy.kt)
* [Failover loop](../V2rayNG/app/src/main/java/com/v2ray/ang/service/AutoTierEngine.kt)
* [Cache and background scheduler](../V2rayNG/app/src/main/java/com/v2ray/ang/service/TierProbeCache.kt)
* [Speed comparison](../V2rayNG/app/src/main/java/com/v2ray/ang/service/TierRanking.kt)
* [Event log](../V2rayNG/app/src/main/java/com/v2ray/ang/service/TierJournal.kt)
* [Android network monitoring](../V2rayNG/app/src/main/java/com/v2ray/ang/service/AutoTierMonitor.kt)
* [Native concurrency limit](../V2rayNG/app/src/main/java/com/v2ray/ang/service/AutoTierNativeProbes.kt)
* [Defaults and ranges](../V2rayNG/app/src/main/java/com/v2ray/ang/handler/AutoTierSettings.kt)

<details>
<summary>Testing on a phone</summary>

For Wi-Fi changes use ADB over USB and an independent internet connection on the computer. Set logging to Info before starting the VPN. Look for `VPN auto tiers`. If the service process cached the old level, stop the VPN and restart the app, including the service process. Never publish raw logs, subscription links or profile data.

1. Update the debug build preserving data. Check subscriptions and saved groups. Turn off **Enabled** and confirm checks stop. In **Fine-tuning**, test range limits, empty field rejection, persistence after reopening and reset without losing selected subscriptions.
2. Test primary and backup profiles manually on each network. Confirm data transfers through the backup on mobile. Select two test groups with one regular profile each. Start on the primary and simulate its failure with the backup available. Compare the notification, selected profile and app traffic through the VPN.
3. Repeat with multiple profiles, including slow and unreachable servers. Check parallel searches, priority, queue progress and retry after all candidates fail. Include a server that answers small requests quickly but stalls during downloads. Compare the outcome with the timeout and speed threshold.
4. Test total network loss and switches between Wi-Fi and mobile data in both directions. Check for immediate probes and return after two successes. Compare notifications with speed visible and hidden, idle and transferring, and after waking the screen.
5. In separate runs, manually select another server, refresh the subscription or stop the VPN during a check. Verify late results cannot change the selection or restart the VPN.
6. Test stopping mid-switch, restarting and revoking VPN permission. Cover both TUN options. For shared lifecycle changes, also test startup, network changes and shutdown in local proxy and root modes on suitable devices.

</details>
