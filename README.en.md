<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/brand/hero-dark.svg">
  <img src=".github/brand/hero-light.svg" alt="Chalkak PDF. A page shot at an angle becomes a straight PDF. The drawing shows one corner of a tilted dotted outline being dragged onto the corner of a square A4 sheet." width="100%">
</picture>

# Chalkak PDF

[![Android checks](https://github.com/wndi1130-dot/chalkak-pdf/actions/workflows/ci.yml/badge.svg)](https://github.com/wndi1130-dot/chalkak-pdf/actions/workflows/ci.yml)

[한국어](README.md) · [Usage (Korean)](docs/usage.md) · [Building and checks (Korean)](docs/building.md) · [Public dataset results (Korean)](docs/benchmark.md)

When you photograph a printed page with your phone, the page comes out skewed and the desk underneath ends up in the shot too. Chalkak PDF is an Android app that finds the page's four corners, flattens it, evens out the light and colour, and saves it as a PDF. It works offline with no sign-in. You can keep pages in a tray and later bundle just the ones you want into a single file.

The app's interface and the docs in `docs/` are in Korean. Button names below are given in Korean first, with a translation in brackets.

## At a glance

- Needs Android 10 or later and a rear camera.
- The only permission the app asks for is the camera. It has no internet permission and no ad or analytics SDKs.
- One PDF holds up to 100 pages. Ordinary documents go on portrait or landscape A4. Long receipts get a page cut to their length.
- You can also import existing photos or PDFs and crop them again. Files must not be password-protected, and you can pick up to 100 pages at a time and 160 MB per file.
- The tray and unsaved drafts live in the app's private storage, which is excluded from backups.

## Getting started

There's no release APK yet, so you'll need to build it yourself. Install JDK 21, Android SDK Platform 36 and Build Tools 36.0.0, and point `ANDROID_HOME` at the SDK. The first build downloads public dependencies, so you need an internet connection and curl. Run this from the project root:

```sh
java tools/Build.java all
```

The installable app ends up at `out/chalkak-pdf.apk`. On its first run the build script creates a local signing key. Updating the app later needs that same key, so keep `.local/signing/` somewhere safe and never upload it. Test-only commands and the on-device checks are in [Building and checks](docs/building.md).

## From photo to PDF

1. Line up the page so all four corners are on screen, then press the shutter.
2. Check the text and edges in the large preview. If something got cut off, move the corners under **테두리** (Border) or tap **원본 전체** (Whole original).
3. Tap **바로 PDF** (PDF now) and the file is saved to **다운로드 → 찰칵 PDF** (Downloads → Chalkak PDF). To collect several pages, tap **보관하고 계속** (Keep and continue), then pick and bundle them later in **보관함** (Tray).

**가져오기** (Import), at the bottom right of the camera screen, loads existing photos or PDFs. The [usage guide](docs/usage.md) walks through each screen.

## How it works

```mermaid
flowchart LR
    A[Photo taken or imported] --> B[Predict four corners]
    B -->|not found| C[Retry with rotated input]
    B --> D[Flatten perspective]
    C --> D
    D --> E[Even out light and colour]
    E -->|edge uncertain| F[Ask user to check]
    E --> G[Save PDF]
    F --> G
```

A [DocAligner LCNet100](https://github.com/DocsaidLab/DocAligner) model bundled with the app predicts where the four corners are. On busy backgrounds or dark covers, a small U²-Net model double-checks the object's outline. If the app still can't find the border, it leaves the whole photo as it is.

## What it can't do

- It won't fill in text hidden under a finger or washed out by glare. It can't flatten a curved book page either.
- There's no OCR, so the PDFs aren't text-searchable.
- Imported PDFs are processed page by page as images. Text search, links and signatures from the original don't carry over to the new file. The original file is never modified.
- A white page on a white surface, or glare on a glossy cover, can make it miss the edge. If that happens, try again on a dark, matte surface.
- The tray only exists inside the app. Export anything important as a PDF before you uninstall the app or clear its data.

## Results on public datasets

I measured auto-cropping on photos and video frames from [FairScan dataset v2.1](https://github.com/pynicolas/fairscan-dataset/releases/tag/v2.1) and [SmartDoc 2015 Challenge 1 v2.0.0](https://github.com/jchazalon/smartdoc15-ch1-dataset/releases/tag/v2.0.0). I tuned the edge-handling rules while looking at these same samples, so don't read the numbers as accuracy on photos the app has never seen. The criteria, result table, reproduction command and dataset terms are in [Public dataset evaluation](docs/benchmark.md).

## More

- [Usage](docs/usage.md) (Korean): saving one page, bundling several, importing, common gestures, correction and privacy
- [Building and checks](docs/building.md) (Korean): build commands, JVM tests, on-device check modes
- [Public dataset evaluation](docs/benchmark.md) (Korean): criteria and results, references I used for the design

## License and third-party components

- The [DocAligner LCNet100 weights](https://huggingface.co/kittypdf/DocAligner-ONNX) are an Apache License 2.0 model from DocsaidLab. The build checks the fingerprint of the original 4,767,987-byte weights file.
- The [small U²-Net model](https://github.com/NathanUA/U-2-Net) used for busy backgrounds and dark covers comes as an ONNX file from the [rembg release](https://github.com/danielgatis/rembg/releases/tag/v0.0.0). Its Apache 2.0 and MIT notices are included in the APK.
- [ONNX Runtime 1.23.2](https://github.com/microsoft/onnxruntime/tree/v1.23.2) is MIT-licensed. Licenses and notices for all components ship in the APK under assets/licenses.
- The code in this repository itself is not released under any open-source license.

<sub>Made by [Gwijebi](https://wndi1130-dot.github.io/).</sub>
