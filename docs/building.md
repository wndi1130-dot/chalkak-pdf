# 빌드와 검사

[README로 돌아가기](../README.md)

JDK 21, Android SDK Platform 36, Build Tools 36.0.0을 깔고 `ANDROID_HOME`을 SDK 경로로 잡아 두면 됨. 첫 빌드 때는 인터넷과 curl이 있어야 함. 공개 의존성을 내려받아 SHA-256을 맞춰 본 뒤 로컬에 캐시해 둠. 휴대폰에 설치한 앱은 따로 내려받는 게 없음. 프로젝트 루트에서 실행함.

```sh
java tools/Build.java all
```

설치할 앱은 `out/chalkak-pdf.apk`로 나옴. 처음 빌드할 때 로컬 서명키도 같이 만들어지는데, 나중에 앱을 업데이트하려면 이 키가 그대로 있어야 함. 그러니 `.local/signing/`은 잘 보관하고 밖에 올리지 말 것. 다른 키로 서명한 앱은 기존 앱 위에 덮어 설치가 안 됨.

| 명령 | 하는 일 |
| --- | --- |
| `java tools/Build.java test` | JVM에서 신경망 추론, 정지·이동 구분, 겹친 종이, 색·기울기, 취소·재시작, PDF 재저장을 검사 |
| `java tools/Build.java train` | 합성 자료로 윤곽선 분류기와 바깥 띠 결정 트리를 다시 학습하고 앱의 판정과 대조 |
| `java tools/Build.java apk` | Android 리소스와 소스를 컴파일하고 APK 2개를 서명한 뒤 검증 |

기기 검사용 `out/device-checks.apk`는 별도 패키지임. 개인 자료가 없는 시험 기기나 에뮬레이터 한 대만 연결하고 두 APK를 설치한 다음 아래 검사를 돌릴 수 있음. 여러 기기가 붙어 있으면 각 adb 명령에서 대상 기기를 지정할 것.

```sh
adb shell am instrument -w -e mode core com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode recovery com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode archive com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode import com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode tray-ui com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode ui com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode preview-speed com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode scan-speed com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode cleanup com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
```

`core`는 만들어 둔 한글 문서로 두 번째 쪽 쓰기 실패, 재시도, PDF 다시 열기, 이름 바꾸기, 공유 권한을 검사함. `recovery`는 초안 백업과 저장하다 끊긴 파일을 확인함. `ui`를 돌리려면 초안이 하나도 없어야 하고 카메라 권한이 있어야 함. 실제 후면 카메라를 쓰는 `camera` 모드는 화면 잠금을 푼 시험 기기에서 촬영음을 내며 한 번 찍고, 메모리에서 해상도만 확인함. 시험 이미지를 기기에서 지우려면 `cleanup`을 돌리면 됨.

### 1.6.0의 비교 검사

- `import`는 앱이 만든 PDF를 다시 가져와 아무것도 바꾸지 않고 저장했을 때 JPEG와 PDF 바이트가 같은지 확인함. 이어서 서류 정리 사본을 내보내고 기존 보관함의 편집 기록이 그대로인지 확인함.
- `preview-speed`는 192×256 합성 문서의 움직임이 거의 없을 때 전체 모서리 검출과 기존 경계 재확인을 9번 번갈아 재고, 두 방식의 모서리 차이와 빈 화면 거부를 확인함. 움직이는 장면에서는 전체 검출로 돌아갈 수 있음.
- `scan-speed`는 1,500×2,000 합성 JPEG 한 장을 다시 그려 PDF로 쓰는 경로와 원래 바이트를 유지하는 경로를 7번 교대 측정함. 두 출력이 실제 PDF이고 원본 보존 경로가 예상 바이트와 일치해야 함.
- 두 속도 검사는 첫 실행을 제외한 중앙값과 개별 측정값을 냄. 기기·부하에 따라 달라지므로 배수는 합격 조건으로 쓰지 않음. 촬영부터 저장 완료까지의 총시간은 별도로 확인해야 함.

`java tools/Build.java train`은 절차적으로 만든 9,600개 예시에서 가장자리 후보를 뽑아 분류기를 학습함. 별도의 2,880개 예시에서 학습 결과와 앱에 넣은 판정 규칙이 같은지도 확인함. 기존 신경망 파일은 바꾸지 않음.

보관함 검사는 세 장을 보관한 다음 세 번째와 첫 번째 사진만 그 순서로 묶고, 내보내기 전후로 원본 바이트가 같은지 대조함. 공개 CI는 한 번 쓰고 버리는 가상 기기에서, 직접 만든 시험 이미지만 써서 검사를 돌림.
