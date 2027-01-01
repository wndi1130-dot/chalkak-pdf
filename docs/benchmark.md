# 공개 실사 평가

[README로 돌아가기](../README.md)

문서 윤곽이 제자리에 잡혔는지와 종이가 얼마나 잘려 나갔는지를 따로 쟀음. 사진은 긴 변을 384픽셀 이하로 줄여서 씀. 이미지 좌표에서 예측 영역과 정답 영역의 교집합을 합집합으로 나눈 값이 0.90 이상이고, 정답 영역을 93% 이상 남겼으면 통과로 셌음. 자동 경계를 못 잡아 원본을 그대로 둔 장은 통과에 넣지 않았음. 영상 프레임은 같은 문서가 되풀이되니, 아래 결과를 어떤 촬영 환경에서나 나오는 성공률로 보면 안 됨.

장수는 몇 갈래로 나눠 셌음. 겹침과 종이 보존 기준을 둘 다 넘은 장, 원본을 그대로 둔 장, 정답 영역이 15% 넘게 빠진 장, 확인 안내를 띄운 장, 전경 모델을 한 번 더 돌린 장, 그리고 확인 안내 없이 15% 넘게 잘린 장임. 확인 안내를 띄웠다고 자동 자르기가 성공한 걸로 치지는 않았음.

- 회귀 검사에는 [FairScan v2.1](https://github.com/pynicolas/fairscan-dataset/releases/tag/v2.1)의 사진 835장과, [SmartDoc 2015](https://github.com/jchazalon/smartdoc15-ch1-dataset/releases/tag/v2.0.0) 영상 150개에서 28%·68% 지점마다 한 장씩 뽑은 프레임 300장을 썼음. FairScan은 학습 폴더와 검증 폴더를 전부 평가에 썼고, 이 사진들로 모델 가중치를 학습시키지는 않았음. 다만 이 표본을 보면서 경계 처리 규칙을 고쳤으니 처음 보는 사진에서의 정확도로 쓰면 안 됨.
- 다른 시점 검사에는 SmartDoc의 같은 영상에서 10%·90% 지점의 프레임 300장을 썼음. 손이나 그림자 위치, 종이 각도가 바뀌어도 결과가 그대로인지 보려는 검사임.
- 집계에서 `manual`은 믿을 만한 테두리를 정하지 못해 사진 전체를 보여 준 경우, `cut`은 정답 종이 영역이 15% 넘게 빠진 경우임. `unflagged`는 그중에 모서리 확인 안내가 없었던 경우임. 안내를 띄웠더라도 자동 자르기가 틀렸으면 통과로 세지 않았음.
- [1.3 때 재현 범위](https://github.com/wndi1130-dot/chalkak-pdf/tree/2cee419d9ceb11981c1a87935616ebf0b9ce7da7#공개-실사-평가)와는 표본 수가 다름. SmartDoc 대회에서 쓰던 원본 문서 평면 투영 점수와도 바로 견줄 수 없음.

| 입력 | 검사 수 | 자동 자르기 통과 | 원본 유지 | 15% 초과 누락 | 안내 없이 15% 초과 누락 |
| --- | ---: | ---: | ---: | ---: | ---: |
| FairScan 검증 폴더 | 180 | 153 | 7 | 2 | 0 |
| FairScan 학습 폴더 | 655 | 506 | 25 | 32 | 0 |
| SmartDoc 기존 시점 | 300 | 299 | 0 | 0 | 0 |
| SmartDoc 다른 시점 | 300 | 299 | 0 | 0 | 0 |
| 합계 | 1435 | 1257 | 32 | 34 | 0 |

숫자는 1.5.0의 이미지 처리 코드로 쟀음. 1.4.2와 견주면 합계 통과가 1252에서 1257로, 원본 유지가 34에서 32로, 15% 초과 누락이 31에서 34로(모두 안내가 떴음), 전경 모델 추가 호출이 777에서 770으로 바뀌었고, 안내 없는 15% 초과 누락은 그대로 0임. 표에서 '안내'는 경계를 확인해야 한다고 앱이 판단했다는 뜻임. 사람이 실제 화면에서 그 경고를 보고 고치는지까지는 재지 않았음. 영상 시점이 달라도 같은 문서를 찍은 프레임이 되풀이되기 때문에, 평소 쓰는 환경에서 잘림을 전부 잡아낸다는 말은 아님.

아래 원본 자료와 이용 조건을 먼저 확인하고, 내려받은 압축 파일 두 개를 손대지 않은 채로 실행하면 됨.

```sh
java tools/Build.java benchmark fairscan-dataset-v2.1.zip frames.tar.gz
```

- [FairScan dataset v2.1](https://github.com/pynicolas/fairscan-dataset/releases/tag/v2.1) · pynicolas · [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/)
- [SmartDoc 2015 Challenge 1 v2.0.0](https://github.com/jchazalon/smartdoc15-ch1-dataset/releases/tag/v2.0.0) · J.-C. Burie 외, *ICDAR2015 Competition on Smartphone Document Capture and OCR (SmartDoc)*, ICDAR 2015 · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)

## 설계할 때 참고한 자료

[FairScan의 검출 실험](https://fairscan.org/blog/automatic-document-detection/)과 [모서리 안정화 구현](https://github.com/pynicolas/FairScan/blob/main/app/src/main/java/org/fairscan/app/ui/screens/camera/QuadStabilizer.kt)을 보고, 찍은 사진에서 후보를 견주는 일과 미리보기에서 실시간으로 따라가는 일을 나눴음. 변 가운데를 끌어 옮기는 기능과 격자 조절은 [OSS Document Scanner의 편집 도구](https://github.com/ossappscollective/OSS-DocumentScanner/blob/main/docs-site/docs/edit-and-enhance.md)를 보고 넣었음. 조명, 그림자, 기하 보정을 따로 평가하도록 항목을 나눌 때는 [DocRes](https://github.com/ZZZHANG-jx/DocRes)를 참고했음.
