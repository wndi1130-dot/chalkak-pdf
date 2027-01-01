# 빌드와 검사

[README로 돌아가기](../README.md)

JDK 21, Android SDK Platform 36, Build Tools 36.0.0을 깔고 `ANDROID_HOME`을 SDK 경로로 잡아 두면 됨. 첫 빌드 때는 인터넷과 curl이 있어야 함. 공개 의존성을 내려받아 SHA-256을 맞춰 본 뒤 로컬에 캐시해 둠. 휴대폰에 설치한 앱은 따로 내려받는 게 없음. 프로젝트 루트에서 실행함.

```sh
java tools/Build.java all
```

설치할 앱은 `out/chalkak-pdf.apk`로 나옴. 처음 빌드할 때 로컬 서명키도 같이 만들어지는데, 나중에 앱을 업데이트하려면 이 키가 그대로 있어야 함. 그러니 `.local/signing/`은 잘 보관하고 밖에 올리지 말 것. 다른 키로 서명한 앱은 기존 앱 위에 덮어 설치가 안 됨.

| 명령 | 하는 일 |
| --- | --- |
| `java tools/Build.java test` | JVM에서 신경망 추론, 모서리·색상, 보관 순서, PDF 구조와 예외 상황을 검사 |
| `java tools/Build.java train` | 보조 윤곽선 분류기를 합성 자료로 학습하고 계수를 계산 |
| `java tools/Build.java apk` | Android 리소스와 소스를 컴파일하고 APK 2개를 서명한 뒤 검증 |

기기 검사용 `out/device-checks.apk`는 따로 된 패키지임. 시험 기기에 APK 두 개를 다 깔고 나서 아래 검사를 돌릴 수 있음.

```sh
adb shell am instrument -w -e mode core com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode recovery com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode archive com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode import com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode tray-ui com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode ui com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
adb shell am instrument -w -e mode cleanup com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks
```

`core`는 만들어 둔 한글 문서로 두 번째 쪽 쓰기 실패, 재시도, PDF 다시 열기, 이름 바꾸기, 공유 권한을 검사함. `recovery`는 초안 백업과 저장하다 끊긴 파일을 확인함. `ui`를 돌리려면 초안이 하나도 없어야 하고 카메라 권한이 있어야 함. 실제 후면 카메라를 쓰는 `camera` 모드는 화면 잠금을 푼 시험 기기에서 촬영음을 내며 한 번 찍고, 메모리에서 해상도만 확인함. 시험 이미지를 기기에서 지우려면 `cleanup`을 돌리면 됨.

보관함 검사는 세 장을 보관한 다음 세 번째와 첫 번째 사진만 그 순서로 묶고, 내보내기 전후로 원본 바이트가 같은지 대조함. 공개 CI는 한 번 쓰고 버리는 가상 기기에서, 직접 만든 시험 이미지만 써서 검사를 돌림.
