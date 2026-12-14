package com.nauty.p3d.panel;

import android.app.Activity;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.nauty.p3d.R;
import com.nauty.p3d.gl.Stereo3DView;
import com.nautymac.picostereo.PicoScreen;
import com.nautymac.picostereo.PicoStereo;

/**
 * PICO 헤드셋의 "마지막 한 단계".
 *
 * 헤드셋은 패널이 아니라 눈마다 화면이 따로 있어서 위빙이 없다. 우리 GL 이 늘 하던 대로
 * 좌우(SBS) 프레임을 만들고, 그것을 헤드셋의 입체 화면 창(:picostereo 모듈)이 내준
 * 서피스에 그린다. 그 창이 왼쪽 절반을 왼눈에, 오른쪽 절반을 오른눈에 보여 준다.
 * 화면을 캡처하는 것이 아니라 우리가 디코딩한 프레임을 직접 그리는 것이다.
 *
 * <pre>
 * 3D 소스 (SBS·TB)  GL 이 SBS 로 다시 짠 프레임 → 입체 화면 (좌우 분리)
 * 2D 소스           GL 이 모노 한 장만 그림 → 헤드셋 자체의 2D→3D 변환기 → 입체 화면
 *                   변환기를 못 쓰면(에뮬레이터 등) 다른 기기에서 하던 대로 우리 GL 의
 *                   시어(shear) 2D→3D 로 SBS 를 만들어 보낸다.
 * 2D 출력을 고르면   변환기를 거치지 않는다 (GL 이 두 눈에 같은 그림을 그린다).
 * </pre>
 *
 * 유튜브·스트림처럼 판별을 못 하는 소스는 제목에 3D 표시가 없으면 2D 로 보고 변환기로 보낸다
 * ({@link #onSourceUndetected}).
 *
 * Leia 백엔드와 같은 자리를 차지한다: 이 앱의 창에는 재생 조작만 남고(outputView),
 * Stereo3DView 는 GL 스레드를 얻으려고 1x1 로 깔린다 — PlayerActivity 가 그렇게 한다.
 */
public final class PicoBackend implements PanelBackend, PicoScreen.Listener {

    private static final String TAG = "PicoBackend";

    /** 눈 하나의 그림 크기. SBS 프레임은 가로가 그 두 배다. */
    private static final int EYE_W = 1920;
    private static final int EYE_H = 1080;
    private static final float EYE_ASPECT = (float) EYE_W / EYE_H;

    /** 화면이 뜨지 않아도 재생은 시작한다 (소리라도 나오게). */
    private static final long READY_TIMEOUT_MS = 4000;

    private final Handler main = new Handler(Looper.getMainLooper());

    private Activity     activity;
    private Stereo3DView gl;
    private PicoScreen   screen;

    private boolean known;              // 소스 종류가 정해졌는지
    private boolean wantMono;           // 소스가 2D 인지
    private boolean wantThreeD = true;  // 플레이어의 출력 설정(3D/2D)
    private boolean monoLayout;         // 지금 화면이 모노 한 장을 받아 변환기로 보내는 구성인지
    private boolean converterBroken;    // 변환기가 한 번 실패했다 — 이 재생에서는 다시 청하지 않는다

    private boolean  hasSurface;
    private Runnable pendingReady;

    public PicoBackend() {}

    @Override
    public View outputView(Activity a) {
        // 그림은 입체 화면 창에 있으므로 이 창에는 안내 한 줄만 둔다. 탭은 이 뷰가 받는다.
        FrameLayout box = new FrameLayout(a);
        box.setBackgroundColor(Color.BLACK);
        TextView hint = new TextView(a);
        hint.setText(R.string.pico_player_hint);
        hint.setTextColor(Color.LTGRAY);
        hint.setTextSize(18);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        return box;
    }

    @Override
    public void attach(Activity a, Stereo3DView gl) {
        this.activity = a;
        this.gl = gl;
        // 소스 판별이 끝나기 전에는 3D 로 가정한다 — 변환기를 미리 올렸다가 뒤집으면
        // 서피스를 두 번 갈아야 한다. 2D 로 판별되면 setMonoSource 가 그때 바꾼다.
        monoLayout = false;
        screen = PicoStereo.open(a, config(false), this);
    }

    /** 2D 소스를 3D 로 보려 하고, 변환기가 아직 멀쩡할 때만 헤드셋 변환기를 쓴다. */
    private boolean wantsConverter() {
        return known && wantMono && wantThreeD && !converterBroken;
    }

    private PicoScreen.Config config(boolean converter) {
        if (converter) {
            // 모노 한 장을 변환기에 넘긴다. 시차는 헤드셋이 만든다.
            return new PicoScreen.Config(EYE_W, EYE_H, EYE_ASPECT,
                    PicoScreen.LAYOUT_MONO, true, true, 30f);
        }
        // 두 눈이 나란히 담긴 전체 프레임. TB 소스도, 2D 의 시어 변환도, 2D 출력(두 눈에 같은
        // 그림)도 전부 우리 GL 이 이 모양으로 짠다.
        return new PicoScreen.Config(EYE_W * 2, EYE_H, EYE_ASPECT,
                PicoScreen.LAYOUT_SBS, false, true, 60f);
    }

    private void reconfigure() {
        if (screen == null) return;
        boolean converter = wantsConverter();
        if (converter == monoLayout) return;
        monoLayout = converter;
        Log.i(TAG, "화면 구성 변경: " + (converter ? "2D → 헤드셋 변환" : "SBS (GL 이 직접)"));
        screen.reconfigure(config(converter));
    }

    @Override
    public void whenReady(Runnable r) {
        if (hasSurface) { r.run(); return; }
        pendingReady = r;
        main.postDelayed(fireReady, READY_TIMEOUT_MS);
    }

    private final Runnable fireReady = new Runnable() {
        @Override public void run() {
            Runnable r = pendingReady;
            pendingReady = null;
            if (r != null) r.run();
        }
    };

    @Override
    public void setThreeD(boolean on) {
        if (wantThreeD == on) return;
        wantThreeD = on;
        // 3D 소스는 2D 출력일 때 우리 GL 이 두 눈에 같은 그림을 그리므로 할 일이 없다.
        // 2D 소스만 변환기를 거칠지 말지가 갈린다.
        reconfigure();
    }

    /**
     * 판별이 끝난 뒤에만 불린다(임시 추측으로는 부르지 않는다 — PanelBackend 주석).
     */
    @Override
    public void setMonoSource(boolean mono) {
        known = true;
        wantMono = mono;
        reconfigure();
    }

    /** 판별을 못 한 소스(유튜브·스트림): 제목에 3D 표시가 없으면 2D 로 보고 변환기로 보낸다. */
    @Override
    public void onSourceUndetected(boolean looksMono) {
        if (known || !looksMono) return;
        Log.i(TAG, "판별 못 한 소스 — 2D 로 보고 헤드셋 변환기로 보낸다");
        setMonoSource(true);
    }

    /** 헤드셋 변환기는 강도를 받지 않는다. */
    @Override public void setConversionStrength(float v) { }

    /** 그림은 입체 화면 창에 있다. 이 창이 초점을 잃어도 재생은 이어진다. */
    @Override public boolean playsWhilePaused() { return screen != null; }

    @Override public void onResume() { }

    @Override public void onPause() { }

    @Override
    public void onDestroy() {
        main.removeCallbacks(fireReady);
        PicoScreen closing = screen;
        screen = null;
        if (closing != null) {
            if (gl != null && hasSurface) {
                hasSurface = false;
                gl.detachExternalTarget();
            }
            closing.close();
        }
    }

    // --- PicoScreen.Listener (모두 메인 스레드) ---

    @Override
    public void onSurfaceReady(Surface surface, int width, int height) {
        if (gl == null || screen == null) return;
        hasSurface = true;
        if (monoLayout) {
            // 변환기의 입력이든 평면 화면이든, 우리가 그릴 것은 눈 하나 크기의 한 장이다.
            gl.setExternalMonoTarget(surface, width, height);
        } else {
            gl.setExternalSbsTarget(surface, width, height);
        }
        Log.i(TAG, "입체 화면 서피스 연결: " + width + "x" + height
                + (monoLayout ? " (모노)" : " (SBS)"));
        main.removeCallbacks(fireReady);
        fireReady.run();
    }

    @Override
    public void onSurfaceLost() {
        // 한 서피스에 EGL 윈도우 표면을 둘이 만들 수 없다. 화면이 다시 만들어지기 전에
        // 우리가 먼저 놓는다.
        if (gl != null && hasSurface) {
            hasSurface = false;
            gl.detachExternalTarget();
        }
    }

    @Override
    public void onScreenClosed() {
        screen = null;
        Activity a = activity;
        if (a != null && !a.isFinishing()) {
            Toast.makeText(a, R.string.pico_screen_closed, Toast.LENGTH_LONG).show();
            a.finish();
        }
    }

    @Override
    public boolean onConverterFailed(String reason) {
        Log.w(TAG, "헤드셋 2D→3D 변환기를 쓸 수 없다: " + reason + " — 우리 GL 의 시어 변환으로 돌아간다");
        // 우리는 GL 로 그리므로 서피스를 언제든 갈아탈 수 있다. 화면을 SBS 구성으로 되돌려
        // 다른 기기에서 하던 대로 시어 2D→3D 를 직접 그린다. 화면이 지금 하던 일을 마친 뒤에
        // 바꾸도록 한 박자 미룬다.
        converterBroken = true;
        main.post(new Runnable() {
            @Override public void run() { reconfigure(); }
        });
        return false;
    }

    /** 그림 위를 꼬집는 것은 아직 아무 일도 하지 않는다. 조작은 이 앱의 창에서 한다. */
    @Override
    public boolean onTouch(int action, float x, float y) {
        return false;
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        // 화면 창을 보고 있어도 재생 키(스페이스·방향키·미디어 키)가 먹게 한다.
        Activity a = activity;
        return a != null && !a.isFinishing() && a.dispatchKeyEvent(event);
    }

    @Override
    public boolean onMotionEvent(MotionEvent event) {
        return false;
    }
}
