# ScanLab

Standalone Android app for comparing QR decoders against the same camera and label. It installs alongside PIS Floor and does not require a PIS login or connect to the PIS backend.

Choose **Current app**, **720p**, or **1080p**. The screen shows the actual frame size negotiated by CameraX. Use **Replay image** to test multiple decoders on the same input.

## Build

Use JDK 17 and Android SDK 34:

```sh
./gradlew :app:assembleCommunityDebug
```

The APK in `app/build/outputs/apk/community/debug/` supports `arm64-v8a` and `armeabi-v7a`. It includes ML Kit, ZXing-C++, ZBar, and both WeChatQRCode modes and installs alongside the full lab.

### Full internal build

`./gradlew :app:assembleFullDebug` retains the experimental modes. Supply the following assets locally:

| Mode | Local asset path |
|---|---|
| QReader | `app/src/full/assets/qreader/qrdet-s.ort` — [QRDet small](https://github.com/Eric-Canas/qrdet) export with image input `images`, box and mask outputs, converted using ONNX Runtime 1.23.2 |
| ADNet | `app/src/full/assets/adnet/{le,eg}.onnx` — [ADNet](https://github.com/leejianping/ADNet) QR-trained branches, FP32 opset 17, 160×160; required digests are in `AdNetDecoder.kt` |
| Dynamsoft Dense QR | `app/src/full/assets/dynamsoft/ReadDenseQRCode.json` — [vendor template](https://github.com/Dynamsoft/barcode-reader-python-samples/blob/master/CustomTemplates/ReadDenseQRCode.json) |

Dynamsoft modes use the vendor's public evaluation license and require internet for activation. Do not redistribute builds containing commercial SDKs or separately obtained models without checking their terms.

Native ZXing-C++, ZBar, and libiconv source archives and build scripts are under `app/src/main/cpp`. Third-party notices are bundled with the relevant components.
