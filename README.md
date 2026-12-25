<img src="artwork/adapte.svg" alt="" width="80">

# Adapté

**English** · [Русский](README.ru.md)

A VPN client for Android based on [v2rayNG](https://github.com/2dust/v2rayNG).

Adapté checks whether your server still answers and transfers data. When the connection stops working, it looks for a backup in the current group and in the other subscriptions you picked. Once the main subscription is available again, Adapté confirms that with a second check and returns to it.

## Turn on auto failover

1. Open Subscriptions → ⋮ → Auto failover.
2. Select the groups and drag the main subscription to the top.
3. Connect to a server from one of the selected groups in VPN mode.

The main screen shows the server in use. Diagnostics shows why the server was switched, the HTTP latency and the time of a 64 KiB test download.

[Settings and limits (in Russian)](docs/adapte.md) · [GPLv3 license](LICENSE)
