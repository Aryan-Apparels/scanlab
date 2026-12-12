# ScanLab

**Compare QR decoders on the Android hardware you actually use.**

ScanLab is a camera test bench for tiny, blurred, or hard-to-read QR labels. Change the camera resolution for live tests, or replay one image through different decoders to see which reads it and how long decoding takes.

[**Download the Community APK**](https://github.com/Aryan-Apparels/scanlab/releases/latest) · Android 7.0+ · 32-bit and 64-bit ARM

No account required. ScanLab installs alongside PIS Floor and does not connect to the PIS backend.

![Illustrated QR calibration target on a dark test bench](docs/scanlab-hero.webp)

## Run a comparison

| To compare… | Do this |
| --- | --- |
| **Decoders** | Open **Replay image**, pick a photo, then switch **Decoder**. ScanLab reruns the same image each time. Check the decoded text, not just whether a result appeared. |
| **Camera modes** | Use the live camera and select **Current app** (640 × 480 target), **720p**, or **1080p**. Keep the label, lighting, and distance fixed. Record **Actual camera frame**: a tablet can deliver a different size from the one requested. |

The on-screen time is for decoding one frame. It does not include camera startup, focusing, or time spent waiting for a usable frame.

![ScanLab replaying a synthetic roll label with WeChatQRCode and displaying the decoded text and elapsed time](docs/scanlab-replay.png)

### Community decoders

| Decoder | What it gives you |
| --- | --- |
| **ML Kit** | Baseline used by the PIS Floor scanner. |
| **ZXing-C++** | Native QR decoder for comparison with the ML Kit baseline. |
| **ZBar** | Independent native QR decoder. |
| **WeChatQRCode** | QR detection and decoding, with two modes so you can test whether super-resolution helps on your labels. |

All five modes run on-device. The public APK does not include QReader, ADNet, or Dynamsoft.

## Build from source

With **JDK 17** and **Android SDK 34** installed, run:

```sh
./gradlew :app:assembleCommunityDebug
```

Install the result on a connected Android device:

```sh
adb install -r app/build/outputs/apk/community/debug/app-community-debug.apk
```

### Optional: full research build

Use `./gradlew :app:assembleFullDebug`. To exercise all experimental modes, supply these assets locally; they are not included in the repository or the public APK.

| Mode | Local asset | Requirements |
| --- | --- | --- |
| QReader | `app/src/full/assets/qreader/qrdet-s.ort` | [QRDet small](https://github.com/Eric-Canas/qrdet) export with input `images` and box/mask outputs, converted with ONNX Runtime 1.23.2. |
| ADNet | `app/src/full/assets/adnet/{le,eg}.onnx` | [ADNet](https://github.com/leejianping/ADNet) QR-trained branches, FP32 opset 17, 160 × 160. See the expected digests in [`AdNetDecoder.kt`](app/src/full/java/qr/lab/AdNetDecoder.kt). |
| Dynamsoft Dense QR | `app/src/full/assets/dynamsoft/ReadDenseQRCode.json` | [Vendor template](https://github.com/Dynamsoft/barcode-reader-python-samples/blob/master/CustomTemplates/ReadDenseQRCode.json). |

Dynamsoft requires internet for trial activation. Check the applicable SDK and model terms before redistributing a full build.

Native sources and build scripts for ZXing-C++, ZBar, and libiconv are in [`app/src/main/cpp`](app/src/main/cpp). Third-party notices ship with their respective components.
