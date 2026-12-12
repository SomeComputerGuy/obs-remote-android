# OBS Remote

![OBS Remote: scene switcher for OBS Studio](docs/banner.jpg)

A native Android app that remote-controls OBS Studio: switch the program
scene and see a live picture of the program output. Inspired by
[obs-web](https://github.com/Niek/obs-web).

## Install

Download the APK from GitHub Releases and install it on your phone.

## Use

In OBS, enable **Tools > WebSocket Server Settings** and note the port and
password. On first launch the app asks for the server address (e.g.
`192.168.1.10:4455` or `wss://host`) and password; you can change them later
in Settings, or tap **Scan QR code** and scan the code from **Show Connect Info** in that dialog. While connected, a foreground service keeps the connection open
in the background with a persistent notification.

Scenes are shown as a list by default: press and hold a scene to switch to
it, or drag the handle (≡) at the right of a row to reorder the list in the
app only — the order is saved per server, and **Reset scene order** in
Settings restores the OBS order. Turn off **Hold to switch & custom order**
in Settings to get back to the tap-to-switch grid.

## Build

```sh
./gradlew assembleDebug
```

## Testing

JVM unit tests run in CI: URL normalization, settings storage, auth, the
connection logic, and the websocket client against a fake OBS server.
Tested on a phone with OBS Studio: connecting by address/password and by
QR code, scene switching, the live preview, and the background
notification with Disconnect.

## License

GPL-3.0. See [LICENSE](LICENSE).
