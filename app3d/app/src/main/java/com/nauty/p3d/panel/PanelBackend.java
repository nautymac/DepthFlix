package com.nauty.p3d.panel;

import android.app.Activity;
import android.content.DialogInterface;
import android.view.View;

import com.nauty.p3d.gl.Stereo3DView;

/**
 * 패널마다 다른 "마지막 한 단계" 를 가린다.
 *
 * 우리 파이프라인은 어느 기기에서든 SBS 까지 똑같이 만든다. 그것을 화면에 어떻게
 * 내보내느냐만 갈린다.
 *
 * <pre>
 * ProMa P10   렌티큘러. 고정 마스크라 우리가 직접 인터레이스해서 우리 GLSurfaceView 에 그린다.
 * Lume Pad 2  8방향 회절 + 얼굴추적. 고정 패턴이 불가능해 위빙을 CNSDK 에 넘긴다.
 * </pre>
 *
 * 구현은 제품 플레이버가 고른다 ({@code Panel.create()}). CNSDK 는 재배포할 수 없어서
 * proma 빌드에는 들어가지 않아야 하므로, 이 심이 없으면 소스가 갈리지 않는다.
 */
public interface PanelBackend {

    /**
     * 3D 출력을 담당하는 뷰. null 이면 {@link Stereo3DView} 자체가 화면에 나간다(ProMa).
     * null 이 아니면 그 뷰가 화면을 차지하고 Stereo3DView 는 숨겨진다(Lume Pad 2).
     */
    View outputView(Activity a);

    /**
     * 패널이 3D 를 제대로 낼 준비가 되면 실행한다. 이미 준비돼 있으면 즉시.
     *
     * Lume Pad 2 는 백라이트가 3D 로 넘어가고 얼굴추적이 붙기까지 1초쯤 걸린다.
     * 그 전에 그림을 띄우면 기본 시점으로 짜다가 추적이 붙는 순간 위빙이 제자리를
     * 찾으면서 화면이 한 번 튄다. 재생을 그때까지 미루면 그 튐이 보이지 않는다.
     */
    void whenReady(Runnable r);

    /** GL 뷰를 만든 직후. 외부 출력이 필요하면 여기서 연결한다. */
    void attach(Activity a, Stereo3DView gl);

    /**
     * 3D 로 내보낼지 여부. 패널이 백라이트를 갈아야 하는 기기가 있다.
     *
     * Lume Pad 2 는 3D 모드에서 균일 백라이트를 끄고 회절 광원만 켜므로 화면이
     * 어두워진다. 2D 출력으로 볼 때까지 그 상태로 두면 손해다.
     */
    void setThreeD(boolean on);

    /**
     * 지금 소스가 2D 인지 알려준다.
     *
     * Lume Pad 2 는 2D 일 때 마지막 단계를 Leia 의 신경망 변환기로 갈아 끼운다.
     * 우리 GL 은 모노 한 장까지만 그리고, 시차는 그쪽이 만든다.
     * 우리 시어보다 확실히 낫다 — 같은 프레임으로 진짜 스테레오와 비교해 확인했다.
     */
    void setMonoSource(boolean mono);

    /**
     * 소스 판별을 못 했다고 알려준다 (스트림·유튜브처럼 프레임을 미리 뜯어 볼 수 없는 소스).
     *
     * 그때 {@link #setMonoSource} 는 불리지 않는다 — 임시 추측으로는 부르지 않는 것이 규칙이라서다.
     * 엔진을 갈아 끼우는 데 비용이 드는 패널(Leia)은 그대로 두는 편이 낫고, 그래서 기본은
     * 아무 일도 하지 않는다. 추측만으로 움직여도 손해가 없는 패널이 받아서 쓴다.
     *
     * @param looksMono 파일명·제목으로 본 임시 추측이 2D 인지
     */
    default void onSourceUndetected(boolean looksMono) { }

    /**
     * 2D→3D 시차 강도. 슬라이더와 같은 눈금(1.0 = 기본).
     * 시어를 쓰는 기기는 뷰가 직접 받으므로 할 일이 없다.
     */
    void setConversionStrength(float v);


    /**
     * 플레이어 창이 일시정지(onPause)돼도 그림이 계속 보이는 패널이면 true.
     *
     * PICO 헤드셋은 그림이 이 앱의 창이 아니라 따로 뜬 "입체 화면" 창에 나온다. 보는 사람이
     * 그 창을 보면 초점이 그리로 가고, PICO OS 는 그것만으로 플레이어 액티비티를 일시정지
     * 상태로 둔다 — 창은 그대로 보이는데도. 그때 재생을 멈추면 화면을 보는 순간 영상이
     * 서 버린다. true 면 플레이어는 onPause 에서 멈추지 않고, 정말 안 보이게 되는 onStop
     * 에서 멈춘다. 패널이 화면을 직접 차지하는 기기(Leia, ProMa)는 false 다.
     */
    default boolean playsWhilePaused() { return false; }

    // --- 조작을 그림 곁에 직접 그리는 패널 (PICO 헤드셋) ---
    //
    // 아래는 전부 기본 구현이 "안 한다" 다. 그러면 플레이어가 지금까지처럼 자기 창에
    // 재생바·설정 패널·대화상자·토스트를 띄운다.

    /**
     * 조작을 패널이 맡으면 true. 플레이어는 자기 재생바와 설정 패널을 띄우지 않는다.
     * {@link #attach} 뒤에 한 번 불린다.
     */
    default boolean takeControls(PlayerRemote remote) { return false; }

    /** 재생 상태나 설정값이 바뀌었다 ({@link PlayerRemote} 로 다시 읽으면 된다). */
    default void onPlayerChanged() { }

    /** 재생 위치. 재생 중 계속 불린다. */
    default void onPosition(long positionMs, long durationMs) { }

    /** 짧은 안내를 그림 곁에 띄웠으면 true. false 면 플레이어가 토스트로 띄운다. */
    default boolean showMessage(CharSequence text) { return false; }

    /** 고르기 목록을 그림 곁에 띄웠으면 true. 고르면 pick 에 순번이 온다. */
    default boolean showChoices(CharSequence title, CharSequence[] items,
                                DialogInterface.OnClickListener pick) { return false; }

    /** 확인 질문을 그림 곁에 띄웠으면 true. */
    default boolean showQuestion(CharSequence title, CharSequence message,
                                 CharSequence yes, Runnable onYes) { return false; }

    void onResume();
    void onPause();
    void onDestroy();
}
