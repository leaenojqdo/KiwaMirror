# KiwaMirror

- KiwaMirror is an Android-to-Android remote screen mirroring app based on [**scrcpy**](https://github.com/Genymobile/scrcpy).

- KiwaMirror mirrors the display and forwards touch controls from a remote Android device to another Android device.

- KiwaMirror uses the ADB interface to connect to the android device to be mirrored, either over the network (WiFi) or over a USB cable.

## Download

- [IzzyOnDroid](https://apt.izzysoft.de/fdroid/index/apk/org.client.scrcpy)
- [GitHub APK: scrcpy-release.apk](https://github.com/zwc456baby/ScrcpyForAndroid/releases)

## Screenshot

![home](home.jpg)

## Instructions to use (WiFi)

### Wireless debugging QR pairing (Android 11+)

- Open Scrcpy for Android on the phone that will control the other device and tap **Pair with QR code**.
- On the device to be mirrored, enable **Developer options → Wireless debugging**.
- Choose **Pair device with QR code** on that device and scan the QR displayed by this app.
- Keep both phones on the same local Wi-Fi network and leave the QR dialog open until pairing and connection finish.
- After pairing, the app discovers the separate TLS connection endpoint and starts the existing scrcpy session automatically.
- The QR secret is temporary and is not saved. The app does not need camera permission because the other phone scans the displayed QR.
- If QR pairing is unavailable, the existing manual IP/port and ADB terminal workflows remain available.


- Make sure both devices are on same local network.
- Enable **ADB-connect/ADB-wireless/ADB over network** on the device to be mirrored. 
- Open scrcpy-android app and enter ip address of device to be mirrored.
- Select display parameters and bitrate from drop-down menu(1280x720 and 2Mbps works best).
- Set **Navbar** switch if the device to be mirrored has only hardware navigation buttons.
- Hit **start** button.
- Accept and trust(check always allow from this computer) the ADB connection prompt on target device(Some custom roms don't have this prompt).
- Thats all! You should be seeing the screen of remote android device.
- To wake up the remote device, **double tap anywhere on screen**.
- To put the remote device to sleep, **close proxmity sensor and double tap anywhere on the screen**. 
- To bring back the local android system navbar while mirroring the remote device, **swipe up from the bottom edge of screen**.



## Instructions to use (USB)

- Connect the target device to this phone with a USB cable (USB-C to USB-C, or an OTG adapter).
- Enable **USB debugging** in Developer options on the target device.
- Open the app. When an ADB-capable USB device is detected, the address field is automatically pre-selected to `USB: <device>`.
  - You can also tap the address drop-down and choose the `USB:` entry manually.
- Select display parameters and bitrate from the drop-down menus, same as the WiFi flow.
- Hit **start**.
- Grant the USB permission prompt on this phone, then accept the **Allow USB debugging?** prompt on the target device (check *Always allow from this computer* to skip it next time).


## Connecting to public network devices



>  The public network port of the device needs to be open for access



### Connection Example

- 192.168.1.222

- host.example.com:5555

- [2000:2000:2000:2000::2000]:5555

## Code Reference

- [scrcpy-android](https://gitlab.com/las2mile/scrcpy-android)
- [scrcpy](https://github.com/Genymobile/scrcpy)

## Bundled adb binary

The `libadb.so` files in `app/src/main/jniLibs/` are built from
[lzhiyong/android-sdk-tools](https://github.com/lzhiyong/android-sdk-tools).

That project's sources are vendored in [`platform-tools/`](platform-tools)
(see [VENDOR.md](platform-tools/VENDOR.md)), and
[`.github/workflows/build-adb.yml`](.github/workflows/build-adb.yml) builds the four ABIs
from the vendored copy. The build no longer downloads the upstream repository,
so force-pushes there can't break it.

> Note: [`platform-tools/`](platform-tools) builds platform-tools **36.0.0**
> (API 30, Android 11+), while [`platform-tools-34/`](platform-tools-34)
> builds platform-tools **34.0.0** for **API 24 (Android 7.0+)**, matching the
> existing `jniLibs` binaries. Their workflows are
> [`build-adb.yml`](.github/workflows/build-adb.yml) and
> [`build-adb-34.yml`](.github/workflows/build-adb-34.yml).

