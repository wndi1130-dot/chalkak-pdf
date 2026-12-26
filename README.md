# 찰칵 PDF

인쇄물을 카메라로 찍고 바로 PDF로 저장하거나, 한 장씩 보관한 뒤 원하는 사진을 골라 PDF 한 파일로 묶는 안드로이드 앱입니다. 로그인 없이 오프라인에서 작동합니다.

## 한 장만 저장할 때

1. 카메라를 허용하고 종이의 네 모서리가 보이게 맞춥니다.
2. 촬영 버튼을 누른 뒤 큰 미리보기에서 글자와 가장자리를 확인합니다.
3. **바로 PDF**를 누릅니다. **다운로드 → 찰칵 PDF**에서 파일을 찾거나 완료 화면에서 열기, 이름 변경, 공유를 선택합니다.

## 여러 장을 모아 한 파일로 만들 때

1. 문서를 찍고 **보관하고 계속**을 누릅니다. 다음 장을 찍거나 앱을 닫아도 됩니다.
2. 카메라 왼쪽 아래 **보관함**에서 보관한 장을 확인합니다.
3. 모두 묶으려면 **전체 N장 PDF 만들기**를 누릅니다. 일부만 필요하면 원하는 사진을 누르고 **N장 PDF 만들기**를 누릅니다.
4. 기본 순서는 먼저 보관한 순서입니다. **누른 순서**로 바꾸면 선택한 순서대로 저장합니다. 사진 위에 표시된 숫자가 PDF 페이지 번호입니다.

PDF를 만든 뒤에도 보관함에는 원본과 편집 내용이 남습니다. 보관함에서 **편집**을 누르면 가장자리와 색상을 다시 조정할 수 있습니다. 선택한 원본을 지우려면 휴지통을 누르고 확인합니다. 이미 저장한 PDF는 유지됩니다.

| 할 일 | 조작 |
| --- | --- |
| 한 번에 여러 장 촬영 | 검토 화면의 **장 추가**를 누르고 마지막에 **바로 PDF** |
| 잘린 부분 복원 | **테두리**에서 네 점을 옮기거나 **전체** 선택 |
| 작은 글자 확인 | 두 번 누르거나 두 손가락으로 확대 |
| 색상과 대비 변경 | **문서 → 원본 → 흑백** 순으로 전환 |
| 가로 방향 맞추기 | **회전**을 누를 때마다 시계 방향으로 90도 회전 |
| 다시 찍기 | **재촬영** 직후 8초 안에 이전 사진 복구 |
| 아직 저장하지 않은 작업 보존 | 검토 화면에서 뒤로 가기를 누르고 **임시 보관** 선택 |

## 보정과 개인정보

- Android 10 이상과 후면 카메라가 필요합니다. 앱은 카메라 권한만 요청합니다. 인터넷 권한이나 광고·분석 SDK가 없습니다.
- 앱에 포함된 [DocAligner LCNet100](https://github.com/DocsaidLab/DocAligner)이 네 모서리의 위치를 각각 예측합니다. 어두운 사진은 모델에 넣는 영상의 노출을 조절합니다. 실제 종이의 밝기와 네 변의 선을 별도로 찾아 안쪽 표나 그림을 종이로 잘못 자르는 경우를 줄입니다.
- 확신이 낮으면 전체 사진을 유지합니다. 접힌 모서리나 종이와 배경이 비슷한 경우 직접 확인하세요. 4점 원근 변환과 부분별 밝기 보정을 적용합니다. 손에 가려진 글자를 복원하거나 굽은 책장을 펼 수는 없습니다.
- 한 파일에 최대 100장까지 순차 기록합니다. 가로·세로 A4에 원래 비율을 유지한 이미지 PDF로 저장합니다. 글자 검색용 OCR은 포함하지 않습니다.
- 보관함과 임시 초안은 앱 내부의 백업 제외 공간에 있습니다. 앱 삭제나 데이터 초기화 전에 중요한 자료는 PDF로 내보내세요. 일반 초안은 PDF를 다시 열어 모든 페이지를 확인한 뒤 정리합니다. 보관함의 원본은 직접 삭제할 때까지 유지합니다.

## 빌드와 검사

JDK 21, Android SDK Platform 36, Build Tools 36.0.0을 설치하고 `ANDROID_HOME`을 SDK 경로로 설정합니다. 첫 빌드에는 인터넷과 curl이 필요합니다. 공개 의존성을 내려받아 SHA-256을 확인하고 로컬에 캐시합니다. 설치한 휴대폰에서는 추가 다운로드가 없습니다. 프로젝트 루트에서 실행합니다.

```sh
java tools/Build.java all
```

`out/chalkak-pdf.apk`가 설치용 앱입니다. 빌드 도구가 첫 실행에 로컬 서명키를 만듭니다. 앱을 업데이트하려면 같은 키가 필요하므로 `.local/signing/`을 안전하게 보관하고 외부에 올리지 마세요. 다른 키로 서명한 앱을 기존 앱 위에 설치할 수 없습니다.

| 명령 | 동작 |
| --- | --- |
| `java tools/Build.java test` | JVM에서 신경망 추론, 모서리·색상, 보관 순서, PDF 구조와 예외 검사 |
| `java tools/Build.java train` | 보조 윤곽선 분류기의 합성 학습과 계수 계산 |
| `java tools/Build.java apk` | Android 리소스와 소스를 컴파일하고 APK 2개 서명 및 검증 |

기기 검사용 `out/device-checks.apk`는 별도 패키지입니다. 시험 기기에 두 APK를 설치한 뒤 다음 검사를 실행할 수 있습니다.

```sh
adb shell am instrument -w -e mode core com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode recovery com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode archive com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode tray-ui com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode ui com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode cleanup com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
```

`core`는 생성한 한글 문서로 두 번째 페이지 쓰기 실패, 재시도, PDF 재열기, 이름 변경과 공유 권한을 검사합니다. `recovery`는 초안 백업과 저장 도중 중단된 파일을 확인합니다. `ui`는 초안이 없는 상태와 카메라 권한이 필요합니다. 실제 후면 카메라 검사인 `camera` 모드는 화면 잠금을 해제한 시험 기기에서 촬영음을 내며 한 번 촬영하고 메모리에서 해상도만 확인합니다. 시험 이미지를 기기에서 지울 때는 `cleanup`을 실행합니다.

보관함 검사는 세 장을 보관한 뒤 세 번째와 첫 번째 사진만 순서대로 묶고, 출력 전후의 원본 바이트를 대조합니다. 공개 CI는 생성한 시험 이미지만 사용하는 일회용 가상 기기에서 검사를 실행합니다.

## 외부 구성 요소

- [DocAligner LCNet100 가중치](https://huggingface.co/kittypdf/DocAligner-ONNX)는 DocsaidLab의 Apache License 2.0 모델입니다. 빌드에서 4,767,987바이트의 원본 가중치를 지문으로 확인합니다.
- [ONNX Runtime 1.23.2](https://github.com/microsoft/onnxruntime/tree/v1.23.2)는 MIT 라이선스입니다. 두 구성 요소의 라이선스와 고지는 APK의 assets/licenses에 함께 들어 있습니다.
- 이 저장소 자체 코드에는 별도의 오픈소스 이용 허락이 부여되어 있지 않습니다.
