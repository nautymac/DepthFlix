# PICO 헤드셋 판 (PICO OS 6, Space Pro)

브랜치 `pico`, 플레이버 `pico` (변형 `picoGithub`). 2026-12-14 PICO 에뮬레이터 6.3.0 에서 시작했고
실기에서는 아직 돌려 보지 않았다.

## 무엇인가

앱은 평범한 안드로이드 앱 그대로다. PICO OS 가 액티비티들을 평면 창으로 띄운다. 추가된 것은 창 하나,
**입체 화면**이다. 영상 `Surface` 를 받아 프레임의 왼쪽 절반을 왼눈에, 오른쪽 절반을 오른눈에 보여 준다.
우리 GL 이 늘 하던 대로 SBS 프레임을 만들어 그 서피스에 그린다. 화면을 캡처하지 않는다.

```
3D 소스 (SBS·TB)   GL 이 SBS 로 다시 짠 프레임 ──► 입체 화면
2D 소스            GL 이 모노 한 장 ──► 헤드셋 2D→3D 변환기 ──► 입체 화면
                   변환기를 못 쓰면 ──► GL 의 시어 2D→3D (다른 기기와 같은 방식) ──► 입체 화면
유튜브·스트림       판별을 못 하므로, 제목에 3D 표시가 없으면 2D 로 보고 변환기로 보낸다
```

| 조각 | 위치 |
|---|---|
| 입체 화면 창, 눈별 패널, 변환기 연결, 시험 화면 | `app3d/picostereo/` (Kotlin, PICO Spatial SDK 6.3.4) |
| PICO 용 패널 백엔드 | `app3d/app/src/pico/java/com/nauty/p3d/panel/PicoBackend.java` |
| 공용 코드에서 바꾼 것 | `PanelBackend` 에 기본 메서드 둘(`playsWhilePaused`, `onSourceUndetected`), `PlayerActivity` 의 onPause/onStop |

`picostereo/` 는 Lumelight 3D 의 PICO 판(nautymac/Lumelight-3D `pico-main` 브랜치)과 파일 단위로 같다.
한쪽에서 고치면 다른 쪽에 복사한다.

## 이 브랜치에서 구조가 바뀐 것

- **Leia 전용 소스가 `src/github` 에서 `src/leiaGithub` 로 옮겨졌다** (시험 액티비티 4개, Leia 용
  `Panel.java`, 그 매니페스트). `lumepadGithub`·`redmagicGithub` 변형이 이 폴더와 `src/leiabridge` 를 쓴다.
  pico 변형에는 CNSDK 가 없어 이것들이 컴파일되면 안 되기 때문이다. `YouTube.java` 는 `src/github` 에 남아
  pico 도 같이 쓴다.
- AGP 8.4.0 → 8.13.0, Gradle 8.11.1 → 8.13, `compileSdk` 34 → 36. Spatial SDK 때문이다. `targetSdk` 는 그대로다.
- `picoPlay` 변형은 만들지 않는다.

## 빌드·설치

```
cd app3d
gradlew :app:assemblePicoGithubDebug        # JDK 17
adb install -r app/build/outputs/apk/picoGithub/debug/app-pico-github-debug.apk
```

패키지 `com.nauty.p3d.pico`. 빌드에는 다른 변형과 마찬가지로 `app3d/ffmpeg/src/main/jni/ffmpeg/`
(FFmpeg 정적 라이브러리, 저장소에 없음)가 있어야 한다. Leia 커넥터는 필요 없다.

## 시험 화면 (파일 없이)

```
adb shell am start -n com.nauty.p3d.pico/com.nautymac.picostereo.PicoStereoTestActivity --es mode sbs
adb shell am start -n com.nauty.p3d.pico/com.nautymac.picostereo.PicoStereoTestActivity --es make sbs
```

`mode` 는 `sbs`·`tb`·`mono`·`convert`. `make` 는 `Movies/PicoStereoTest` 에 6초짜리 시험 영상을 만든다
(`sbs` 또는 `mono`). 앱 목록에서 그 영상을 열면 파일→디코더→입체 화면 전체가 확인된다.

## 헤드셋의 2D→3D 변환기

PICO 는 변환기를 Spatial SDK 가 아니라 자체 영상 플레이어(`com.picoxr.videoplayer`) 안에 넣어 두었고
인터페이스를 공개하지 않았다. `PicoConverter` 가 헤드셋에 설치된 그 플레이어의 코드를 우리 프로세스에
올려 `Mono2StereoManager` 를 이름으로 부른다. PICO 의 것은 아무것도 앱에 넣지 않고 고치지도 않는다.

- **에뮬레이터에서는 PICO 코드가 스스로 거부한다.** `initAlgorithm` 이 `EmulatorDetector` 를 먼저 보고
  네이티브 쪽을 건드리지 않은 채 -1 을 돌려준다. 그래서 에뮬레이터에서는 그 호출 직전까지만 확인된다.
- 우리가 디코딩한 프레임에만 쓸 수 있다. 보호된 영상은 여기까지 오지 않는다.
- 플레이어가 업데이트로 이름을 바꾸면 실패하고, 그때는 시어 2D→3D 로 돌아간다.

## PICO OS 가 하는 일 중 알아야 할 것

- **입체 화면이 열리면 플레이어 액티비티가 일시정지된다.** 한 앱에서 초점을 가진 창의 액티비티만
  재개 상태이고 나머지는 보이는 채로 일시정지된다. 그래서 pico 에서는 onPause 가 아니라 onStop 에서
  재생을 멈춘다 (`PanelBackend.playsWhilePaused`). 이걸 빼면 화면이 검게 나온다 — 실제로 겪었다.
- 입체 화면은 앱 창 위쪽에 열린다 (`Placement.top`).
- 사진은 좌우 바꿈이 기본으로 켜져 있다 (기존 동작 그대로). 설정의 Swap L/R 로 바꾼다.

## 확인한 것과 못 한 것

에뮬레이터에서 확인: 빌드, 실행, 파일 권한, SBS 사진, 2D 사진(변환기 시도 → 시어로 대체), SBS 영상
파일 재생과 자동 판별, 앱 창으로 초점이 옮겨가도 화면이 유지되는 것, 설정 패널.

확인 못 함: 변환기가 실제로 쌍을 만드는 것(헤드셋 필요), 유튜브 링크(에뮬레이터에서 yt-dlp 미시험),
SMB·DLNA·USB, 자막, 화면 창을 재생 중에 닫았을 때.
