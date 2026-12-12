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

## Build

```sh
./gradlew assembleDebug
```

## Testing

JVM unit tests run in CI: URL normalization, auth, and the websocket client
against a fake OBS server. Not yet tested on a device.

## License

GPL-3.0. See [LICENSE](LICENSE).
