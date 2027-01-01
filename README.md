<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/brand/hero-dark.svg">
  <img src=".github/brand/hero-light.svg" alt="찰칵 PDF. 비스듬히 찍은 종이를 반듯한 PDF로. 기울어진 점선 윤곽의 한 모서리를 잡아 반듯한 A4 종이 모서리로 옮기는 그림." width="100%">
</picture>

# 찰칵 PDF

[![Android checks](https://github.com/wndi1130-dot/chalkak-pdf/actions/workflows/ci.yml/badge.svg)](https://github.com/wndi1130-dot/chalkak-pdf/actions/workflows/ci.yml)

[English](README.en.md) · [사용법](docs/usage.md) · [빌드와 검사](docs/building.md) · [공개 자료로 잰 결과](docs/benchmark.md)

찰칵 PDF는 휴대폰으로 찍은 인쇄물의 네 모서리를 찾아 원근과 밝기를 보정하고 PDF로 저장하는 안드로이드 앱임. 로그인 없이 오프라인으로 동작함.

**1.6.0**에서는 표가 기울거나 사진 가장자리에 바닥이 남았을 때 **서류 정리**를 쓰면 됨. 보관함에서 고른 여러 장에도 한 번에 적용할 수 있음. [공개 사진·영상 1,435건](docs/benchmark.md)에서 자동 자르기 통과는 1.5.0의 1,257건에서 1,281건으로 늘었고, 가장자리를 직접 확인하라고 안내한 경우도 342건에서 429건으로 늘었음.

[빌드](#시작하기) · [MIT 라이선스](LICENSE) · [측정 기준과 한계](docs/benchmark.md)

## 한눈에 보기

- Android 10 이상, 후면 카메라가 있어야 함.
- 앱이 요청하는 권한은 카메라 하나뿐임. 인터넷 권한도, 광고·분석 SDK도 없음.
- 한 파일에 100장까지 묶음. 보통 문서는 가로나 세로 A4에 넣고, 긴 영수증은 길이에 맞춘 용지에 넣음.
- 갖고 있던 사진이나 PDF를 불러와 다시 자를 수도 있음. 암호 없는 파일만 되고, 한 번에 100쪽, 파일 하나에 160MB까지 고를 수 있음.
- 보관함과 임시 초안은 앱 안쪽의 백업 제외 공간에 둠.

## 시작하기

아직 배포용 APK가 없어서 직접 빌드해야 함. JDK 21, Android SDK Platform 36, Build Tools 36.0.0을 깔고 `ANDROID_HOME`을 SDK 경로로 잡아 두면 됨. 첫 빌드 때 공개 의존성을 내려받으니 인터넷과 curl이 있어야 함. 프로젝트 루트에서 아래를 실행함.

```sh
java tools/Build.java all
```

설치할 앱은 `out/chalkak-pdf.apk`로 나옴. 처음 빌드할 때 로컬 서명키도 같이 만들어지는데, 나중에 앱을 업데이트하려면 이 키가 그대로 있어야 함. 그러니 `.local/signing/`은 잘 보관하고 밖에 올리지 말 것. 시험만 돌리는 명령과 기기 검사는 [빌드와 검사](docs/building.md)에 적어 뒀음.

## 찍어서 PDF로 만들기

1. 종이 네 모서리가 화면에 다 들어오게 맞추고 촬영 버튼을 누름.
2. 미리보기 아래의 **문서** 또는 **원본색**을 누르면 보정 방식을 고를 수 있음. **서류 정리**를 선택한 뒤 가장자리 글자와 서명을 확인할 것. 잘린 곳이 있으면 **테두리**를 조정하거나 **원본 전체**를 눌러 비교함.
3. **바로 PDF**를 누르면 **다운로드 → 찰칵 PDF**에 저장됨. 여러 장을 모을 때는 **보관하고 계속**을 누르고, 나중에 **보관함**에서 골라 묶음.

기존 사진이나 PDF는 **가져오기**로 불러옴. 여러 장을 한꺼번에 정리하려면 **보관함 → 사진 선택 → 서류 정리 → 정리본 저장** 순서로 누르면 됨. 새 PDF만 만들어지고 보관함의 원본과 편집 내용은 그대로 남음. [화면별 사용법](docs/usage.md)

## 어떻게 움직이나

```mermaid
flowchart LR
    A[촬영하거나 가져온 사진] --> B[네 모서리 예측]
    B -->|경계가 애매함| C[다른 밝기와 방향에서 재확인]
    B --> D[원근 펴기]
    C --> D
    D --> E[선택한 방식으로 보정]
    E -->|경계가 불확실| F[확인 안내]
    E --> G[PDF 저장]
    F --> G
```

네 모서리 위치는 앱에 넣어 둔 [DocAligner LCNet100](https://github.com/DocsaidLab/DocAligner) 모델이 예측함. 배경이 복잡하거나 표지가 어두우면 U²-Net 소형 모델로 물체 영역을 한 번 더 봄. 작은 문서 안의 라벨을 종이로 오인하지 않도록 바깥 윤곽과 대조하고, 종이가 겹치면 실제로 이어지는 네 변을 확인함. 테두리를 못 찾으면 사진 전체를 그대로 둠.

자동 분석이 오래 걸리면 먼저 찾은 윤곽이나 원본 전체를 검토 화면에 띄움. 이때는 연속 보관 중에도 자동으로 넘기지 않음. 더 살펴보려면 **테두리 → 다시 찾기**를 누르면 됨.

## 못 하는 것

- 손에 가린 글자나 빛이 너무 세서 날아간 글자를 채워 넣지 않음. 휘어진 책장도 못 폄.
- 글자를 검색할 수 있게 해 주는 OCR(문자 인식)은 없음.
- 가져온 PDF의 텍스트 검색, 링크, 전자서명 기능은 새 파일에 남지 않음. 원본 파일은 유지됨. 이 앱이 만든 이미지 전용 PDF는 파일 구조와 JPEG 형식이 맞고 편집하지 않은 경우 원래 JPEG를 재압축 없이 저장할 수 있음.
- 흰 바닥에 흰 종이를 놓았거나 유광 표지에 빛이 반사되면 경계를 놓칠 때가 있음. 그럴 땐 어둡고 반들거리지 않는 바탕에 놓고 다시 찍어 볼 것.
- 보관함은 앱 안에만 있음. 앱을 지우거나 데이터를 초기화하기 전에 중요한 건 PDF로 내보내 둘 것.

## 공개 자료로 잰 결과

| 같은 1,435건으로 비교 | 1.5.0 | 1.6.0 |
| --- | ---: | ---: |
| 자동 자르기 통과 | 1,257 | 1,281 |
| 경계를 확정하지 못해 원본 유지 | 32 | 20 |
| 종이 면적 15% 초과 누락 | 34 | 27 |
| 안내 없이 15% 초과 누락 | 0 | 0 |

자동 자르기는 [FairScan dataset v2.1](https://github.com/pynicolas/fairscan-dataset/releases/tag/v2.1)과 [SmartDoc 2015 Challenge 1 v2.0.0](https://github.com/jchazalon/smartdoc15-ch1-dataset/releases/tag/v2.0.0)의 사진과 영상 프레임으로 쟀음. 이 표본을 보면서 경계 처리 규칙을 고쳤기 때문에, 여기 나온 숫자를 처음 보는 사진에서의 정확도로 읽으면 안 됨. 측정 기준, 결과 표, 재현 명령, 자료 이용 조건은 [공개 실사 평가](docs/benchmark.md)에 있음.

## 더 보기

- [한 장과 여러 장의 정리, 가져오기 및 원본 관리](docs/usage.md)
- [빌드 명령과 기기별 검사 모드](docs/building.md)
- [공개 실사 평가와 재현 방법](docs/benchmark.md)

## 라이선스와 외부 구성 요소

- [DocAligner LCNet100 가중치](https://huggingface.co/kittypdf/DocAligner-ONNX)는 DocsaidLab이 Apache License 2.0으로 낸 모델임. 빌드할 때 4,767,987바이트짜리 원본 가중치가 맞는지 지문으로 확인함.
- 배경이 복잡하거나 표지가 어두울 때 쓰는 [U²-Net 소형 모델](https://github.com/NathanUA/U-2-Net)은 [rembg 배포본](https://github.com/danielgatis/rembg/releases/tag/v0.0.0)의 ONNX 파일을 가져다 씀. Apache 2.0과 MIT 고지를 APK에 넣었음.
- [ONNX Runtime 1.23.2](https://github.com/microsoft/onnxruntime/tree/v1.23.2)는 MIT 라이선스임. 구성 요소별 라이선스와 고지는 APK의 assets/licenses에 같이 들어 있음.
- 이 저장소의 코드는 [MIT 라이선스](LICENSE)를 따름.

<sub>[귀제비](https://wndi1130-dot.github.io/)가 만들었음</sub>
