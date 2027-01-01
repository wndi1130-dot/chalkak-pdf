<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/brand/hero-dark.svg">
  <img src=".github/brand/hero-light.svg" alt="Chalkak PDF. A page shot at an angle becomes a straight PDF. The drawing shows one corner of a tilted dotted outline being dragged onto the corner of a square A4 sheet." width="100%">
</picture>

# Chalkak PDF

[![Android checks](https://github.com/wndi1130-dot/chalkak-pdf/actions/workflows/ci.yml/badge.svg)](https://github.com/wndi1130-dot/chalkak-pdf/actions/workflows/ci.yml)

[한국어](README.md) · [Usage (Korean)](docs/usage.md) · [Building and checks (Korean)](docs/building.md) · [Public dataset results (Korean)](docs/benchmark.md)

Chalkak PDF is an offline Android scanner. It finds the corners of a printed page, corrects perspective and uneven lighting, and saves one or more pages as a PDF. No sign-in is required.

**Version 1.6.0** adds **서류 정리** (Form cleanup) for tilted table rules and stray strips of background along the page edges. It works on individual pages and selections in the tray. On [1,435 public images and video frames](docs/benchmark.md), automatic crops meeting both quality thresholds rose from 1,257 to 1,281. The app recommended more checks as well, up from 342 to 429.

[Build the app](#getting-started) · [MIT licence](LICENSE) · [Evaluation method and limitations](docs/benchmark.md)

The app's interface and the docs in `docs/` are in Korean. Button names below are given in Korean first, with a translation in brackets.

## At a glance

- Needs Android 10 or later and a rear camera.
- The only permission the app asks for is the camera. It has no internet permission and no ad or analytics SDKs.
- One PDF holds up to 100 pages. Ordinary documents go on portrait or landscape A4. Long receipts get a page cut to their length.
- You can also import existing photos or PDFs and crop them again. Files must not be password-protected, and you can pick up to 100 pages at a time and 160 MB per file.
- The tray and unsaved drafts live in the app's private storage, which is excluded from backups.

## Getting started

There's no release APK yet, so you'll need to build it yourself. Install JDK 21, Android SDK Platform 36 and Build Tools 36.0.0, and point `ANDROID_HOME` at the SDK. The first build downloads public dependencies, so you need an internet connection and curl. Run the following command from the project root.

```sh
java tools/Build.java all
```

The installable app ends up at `out/chalkak-pdf.apk`. On its first run the build script creates a local signing key. Updating the app later needs that same key, so keep `.local/signing/` somewhere safe and never upload it. Test-only commands and the on-device checks are in [Building and checks](docs/building.md).

## From photo to PDF

1. Line up the page so all four corners are on screen, then press the shutter.
2. Tap the current colour mode below the preview and choose **서류 정리** (Form cleanup) if needed. Check text and signatures near the edges. Use **테두리** (Border) to adjust the corners or **원본 전체** (Whole original) to compare.
3. Tap **바로 PDF** (PDF now) and the file is saved to **다운로드 → 찰칵 PDF** (Downloads → Chalkak PDF). To collect several pages, tap **보관하고 계속** (Keep and continue), then pick and bundle them later in **보관함** (Tray).

Tap **가져오기** (Import) to open existing photos or PDFs. To clean up several pages, select them in **보관함** (Tray), then choose **서류 정리** (Form cleanup) and **정리본 저장** (Save cleaned copy). The originals and your edits stay in the tray. See the [usage guide](docs/usage.md) for the full workflow.

## How it works

```mermaid
flowchart LR
    A[Photo taken or imported] --> B[Predict four corners]
    B -->|uncertain| C[Check alternate lighting and orientation]
    B --> D[Flatten perspective]
    C --> D
    D --> E[Apply selected corrections]
    E -->|edge uncertain| F[Ask user to check]
    E --> G[Save PDF]
    F --> G
```

A [DocAligner LCNet100](https://github.com/DocsaidLab/DocAligner) model bundled with the app predicts where the four corners are. On busy backgrounds or dark covers, a small U²-Net model double-checks the object's outline. The scanner checks for a larger outline around small labels and follows visible edges where two sheets overlap. If it cannot confirm a border, it keeps the entire photo.

When automatic analysis takes too long, you can review the initial outline or full photo. Continuous capture pauses for these pages. **테두리 → 다시 찾기** (Border → Find again) runs the full search.

## What it can't do

- It won't fill in text hidden under a finger or washed out by glare. It can't flatten a curved book page either.
- There's no OCR, so the PDFs aren't text-searchable.
- Imported PDFs lose text search, links and digital signatures in the new file. The original file stays intact. For an unchanged image-only PDF in the app's own format, the app can reuse the original JPEGs after checking the complete file structure and the image format.
- A white page on a white surface, or glare on a glossy cover, can make it miss the edge. If that happens, try again on a dark, matte surface.
- The tray only exists inside the app. Export anything important as a PDF before you uninstall the app or clear its data.

## Results on public datasets

| Same 1,435 samples | 1.5.0 | 1.6.0 |
| --- | ---: | ---: |
| Automatic crops passing both thresholds | 1,257 | 1,281 |
| Whole photos retained because the boundary was uncertain | 32 | 20 |
| Crops missing over 15% of the sheet | 34 | 27 |
| Such crops without a review flag | 0 | 0 |

I measured auto-cropping on photos and video frames from [FairScan dataset v2.1](https://github.com/pynicolas/fairscan-dataset/releases/tag/v2.1) and [SmartDoc 2015 Challenge 1 v2.0.0](https://github.com/jchazalon/smartdoc15-ch1-dataset/releases/tag/v2.0.0). I tuned the edge-handling rules while looking at these same samples, so don't read the numbers as accuracy on photos the app has never seen. The criteria, result table, reproduction command and dataset terms are in [Public dataset evaluation](docs/benchmark.md).

## More

- [Page editing, batch cleanup and privacy](docs/usage.md) (Korean)
- [Build commands and on-device checks](docs/building.md) (Korean)
- [Public datasets, scoring rules and results](docs/benchmark.md) (Korean)

## License and third-party components

- The [DocAligner LCNet100 weights](https://huggingface.co/kittypdf/DocAligner-ONNX) are an Apache License 2.0 model from DocsaidLab. The build checks the fingerprint of the original 4,767,987-byte weights file.
- The [small U²-Net model](https://github.com/NathanUA/U-2-Net) used for busy backgrounds and dark covers comes as an ONNX file from the [rembg release](https://github.com/danielgatis/rembg/releases/tag/v0.0.0). Its Apache 2.0 and MIT notices are included in the APK.
- [ONNX Runtime 1.23.2](https://github.com/microsoft/onnxruntime/tree/v1.23.2) is MIT-licensed. Licenses and notices for all components ship in the APK under assets/licenses.
- The code in this repository is under the [MIT License](LICENSE).

<sub>Made by [Gwijebi](https://wndi1130-dot.github.io/).</sub>
