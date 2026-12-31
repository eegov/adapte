<img src="artwork/adapte.svg" alt="" width="80">

# Adapté

**English** · [Русский](README.ru.md)

Adapté is an Android VPN client based on [v2rayNG](https://github.com/2dust/v2rayNG). If your server stops transferring data, Adapté looks for a working backup. It returns to your preferred subscription after two successful checks.

## Connect

1. Download the file ending in `arm64-v8a.apk` from [Releases](https://github.com/eegov/adapte/releases/latest) and install it. For a 32-bit ARM phone, choose `armeabi-v7a.apk`.
2. Copy your subscription or server link. On **Servers**, tap **+ → Paste from clipboard**. Adapté does not supply servers.
3. Select a server, tap the power button on the floating bar and allow Android to set up the VPN.

## Set a backup

On phones, Auto turns on for the first eligible subscription. If your mobile network sometimes allows only certain destinations, add a subscription that works under those restrictions. Open **Settings → Auto**, turn on both subscriptions and use the up arrow to put your own server's subscription first and the backup second. Pinning a server pauses automatic switching.

Open **Traffic** to see how much data went through the proxy and how much Xray routed directly. To see why Auto changed servers, tap an event or open **Traffic → Journal**.

> [!CAUTION]
> Changing VPN settings, restarting the service or a VPN failure briefly disconnects the VPN. Apps may connect directly during that time. To prevent this, enable **Always-on VPN** and **Block connections without VPN** for Adapté in Android. When the VPN is off, all apps will lose internet access, including those you excluded from the VPN.

[Guide](docs/adapte.md) · [Source code](https://github.com/eegov/adapte) · [GPLv3](LICENSE)
