package com.nauty.p3d;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.nauty.p3d.engine.ExoEngine;
import com.nauty.p3d.engine.TrackInfo;
import com.nauty.p3d.engine.VideoEngine;
import com.nauty.p3d.gl.Stereo3DView;
import com.nauty.p3d.net.SmbSubtitles;
import com.nauty.p3d.panel.Panel;
import com.nauty.p3d.panel.PlayerRemote;
import com.nauty.p3d.subtitle.SubtitleBitmap;
import com.nauty.p3d.subtitle.Subtitles;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class PlayerActivity extends Activity
        implements Stereo3DView.Callback, VideoEngine.Listener {

    public static final String EXTRA_TITLE = "title";
    /**
     * 이 URI 가 사진이라는 표시.
     *
     * 사진도 같은 화면에서 본다. 3D 로 내보내는 길이 영상과 완전히 같기 때문이다 —
     * 레터박스, SBS/TB 크롭, 수렴, 위빙, Leia 신경망 변환까지 그대로 쓴다. 다른 것은
     * 프레임을 만들어 넣는 쪽뿐이라 {@code PhotoEngine} 하나만 갈아 끼운다.
     */
    public static final String EXTRA_PHOTO = "photo";
    /**
     * 이전/다음으로 넘길 범위가 되는 폴더 경로. 없으면 전체.
     *
     * 목록 화면에서 들어간 폴더 안에서만 돌게 한다. 사진이 1883장이라 전체를 한 줄로
     * 도는 건 뜻이 없다 — 지금 보고 있던 묶음 안에서 넘기는 것이 자연스럽다.
     */
    public static final String EXTRA_FOLDER = "folder";
    /** USB 에서 연 사진: 넘겨 보기 목록을 이 트리의 이 폴더(문서 ID)에서 만든다. */
    public static final String EXTRA_USB_TREE = "usb_tree";
    public static final String EXTRA_USB_DOC = "usb_doc";
    /** 유튜브 링크에서 미리 내려받아 둔 자막(.srt) 파일 경로. MainActivity.openYoutube() 참고. */
    public static final String EXTRA_SUBTITLE_PATH = "subtitle_path";

    // play 배포판(스코프드 스토리지)에서만 쓰는 요청 코드 — 시스템 파일 선택창과 삭제 확인창.
    private static final int REQ_PICK_SUBTITLE = 41;
    private static final int REQ_DELETE        = 42;
    private Uri pendingDeleteUri;

    private static final String TAG        = "P3D";
    private static final String PREFS      = "p3d";
    private static final String KEY_FORMAT = "fmt:";
    private static final String KEY_SUB_SCALE = "sub_scale";
    private static final String KEY_SUB_Y     = "sub_y";
    private static final String KEY_SUB_DEPTH = "sub_depth";
    private static final String KEY_ASPECT    = "aspect:";
    private static final String KEY_CONV      = "conv:";
    /** 사진 뷰어의 좌우반전. 파일별이 아니라 전체 설정 — 한 번 바꾸면 다음에도 그대로다. */
    private static final String KEY_PHOTO_SWAP = "photo_swap";

    /** 끝에서 이 시간 안쪽이면 "다 봤다" 로 보고 이어보기를 하지 않는다. */
    private static final long END_MARGIN_MS  = 30_000;
    /** 이보다 앞이면 저장할 가치가 없다. */
    private static final long MIN_SAVE_MS    = 15_000;
    private static final long SAVE_EVERY_MS  = 5_000;

    /** 재생이 시작되고 길이가 확정되면 이 지점으로 이동한다. 0 이면 없음. */
    private long pendingResumeMs = 0;
    private long lastSavedAt     = 0;

    /** 사용자가 직접 고르거나 이전에 고른 값을 불러온 경우. 자동 판별보다 우선한다. */
    private boolean manualChoice = false;
    /** 픽셀 판별이 결과를 적용했는지. 해상도 기반 보정이 덮어쓰지 않게 한다. */
    private boolean detected = false;
    private String  mediaKey;

    // ---- 사진 모드
    private boolean isPhoto = false;
    private java.util.List<MediaLibrary.Item> photos;
    private int photoIndex = -1;

    /**
     * 재생을 시작해도 되는 세 가지 조건.
     *
     * 영상은 배치 판별이 재생 중에 끝나도 되지만(끝나면 갈아끼운다), 사진은 굳이
     * 그럴 이유가 없다. 원본 해상도를 열기 전에 정확히 읽을 수 있어서 <b>띄우기 전에</b>
     * 배치를 확정할 수 있고, 그러면 2D 로 한 번 나왔다가 3D 로 바뀌는 깜빡임이 없다.
     */
    private boolean surfaceReady = false;
    private boolean panelReady   = false;
    private boolean formatReady  = true;   // 영상은 처음부터 참

    private Stereo3DView glView;
    private com.nauty.p3d.panel.PanelBackend panel;
    /** 조작을 패널이 그림 곁에 그린다 (PanelBackend.takeControls). 우리 재생바·설정은 안 띄운다. */
    private boolean panelHasControls = false;
    /** 컨트롤을 토글하는 탭을 받는 뷰. 패널에 따라 GL 뷰이거나 CNSDK 뷰다. */
    private View tapTarget;
    private VideoEngine  engine;
    private Surface        videoSurface;
    private SurfaceTexture videoSurfaceTexture;
    private Uri pendingUri;
    private File videoFile;

    // 재생바
    private LinearLayout bottomBar;
    private Button btnPlay, btnList, btnSettings;
    private SeekBar seekBar;
    private TextView timeText;

    // 설정 패널
    private View settingsPanel;
    private Button btnSource, btnOutput, btnSwap, btnSubtitle, btnAspect, btnAudioTrack, btnRecent;
    private TextView statusText, subtitleName, aspectLabel, convLabel;
    private SeekBar  aspectSeek, convSeek, depthSeek, subSizeSeek, subPosSeek, subDepthSeek;
    /** 마지막 시차 측정 결과를 상태창에 남겨둔다. */
    private String convMeasured = null;

    // 자막
    private Subtitles.Track subtitleTrack;
    private String lastCueText = null;
    private float subtitleScale = 1.0f;
    /** 내장 자막 트랙을 골랐을 때만 채워진다. 있으면 tick() 의 외부 자막 경로를 건너뛴다. */
    private TrackInfo selectedEmbeddedText;
    /** 지금 고른 오디오 트랙. null 이면 기기 기본값. 표시용으로만 들고 있는다. */
    private TrackInfo selectedAudioTrack;
    /** 첫 자막의 실제 크기를 한 번만 남긴다. 크기 문제를 다시 만나면 이 줄로 판단한다. */
    private boolean subtitleLogged = false;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean seeking = false;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            tick();
            ui.postDelayed(this, 150);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUi();

        pendingUri = getIntent().getData();
        if (pendingUri == null) {
            toast(R.string.no_media, Toast.LENGTH_LONG);
            finish();
            return;
        }

        // 재생 중에는 창 밝기를 최대로 고정한다 — 기기별로 켜고 끌 수 있다
        // (R.bool.force_max_brightness, 플레이버별 res/values/bools.xml).
        //
        // Lume Pad 2 의 3D 모드는 균일 백라이트를 완전히 끄고(mode3d_ratio_2d = 0.0)
        // 회절 광원만 쓰기 때문에 같은 설정값에서도 2D 보다 어둡다. 거기에 적응형
        // 밝기까지 겹치면 더 내려간다 — 실측으로 시스템 설정은 252 인데 적응형이
        // 203 까지 내려놓고 있었다. 창 속성이라 이 화면을 벗어나면 저절로 풀린다.
        // RedMagic 에서도 같은 문제가 있는지는 아직 실기로 비교 중이라, 켠 버전과
        // 끈 버전을 각각 만들어 비교할 수 있게 리소스로 뺐다.
        if (getResources().getBoolean(R.bool.force_max_brightness)) {
            WindowManager.LayoutParams wlp = getWindow().getAttributes();
            wlp.screenBrightness = 1.0f;
            getWindow().setAttributes(wlp);
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // 패널마다 다른 것은 "마지막 한 단계" 뿐이다 (PanelBackend 주석 참고).
        panel = Panel.create(this);

        glView = new Stereo3DView(this);
        glView.setCallback(this);

        View panelOut = panel.outputView(this);
        if (panelOut != null) {
            // Lume Pad 2: CNSDK 뷰가 화면을 차지하고, 우리 GL 은 SBS 를 만들어 넘기기만 한다.
            // 그래도 GL 컨텍스트를 얻으려면 계층 안에 있어야 해서 1x1 로 깔아 둔다.
            root.addView(panelOut, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(glView, new FrameLayout.LayoutParams(1, 1));
            tapTarget = panelOut;
        } else {
            root.addView(glView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            tapTarget = glView;
        }
        panel.attach(this, glView);

        // 재생바는 아래, 설정 패널은 오른쪽 — 서로 겹치지 않는다.
        // 둘 다 네비게이션 바 높이만큼 띄운다 (navBarHeight() 주석 참고).
        int navH = navBarHeight();

        panelHasControls = panel.takeControls(new Remote());

        View bar = buildBottomBar();
        if (panelHasControls) bar.setVisibility(View.GONE);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        barLp.bottomMargin = navH;
        root.addView(bar, barLp);

        settingsPanel = buildSettingsPanel();
        settingsPanel.setVisibility(View.GONE);
        settingsPanel.setPadding(0, 0, 0, navH);
        root.addView(settingsPanel, new FrameLayout.LayoutParams(
                dp(300), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));

        tapTarget.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (panelHasControls) return;
                hideSystemUi();      // 네비게이션 바가 올라와 있으면 다시 내린다
                if (settingsPanel.getVisibility() == View.VISIBLE) {
                    settingsPanel.setVisibility(View.GONE);
                } else {
                    bottomBar.setVisibility(
                            bottomBar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                }
            }
        });

        // 사진: 좌우로 밀어 다음 / 이전 장. 밀어서 넘길 때는 파일 이름을 띄우지 않는다
        // (그림만 이어서 보려는 것이라 글자가 방해된다). 톡 누르기는 그대로 재생바를 여닫는다.
        tapTarget.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private boolean tracking;

            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                if (!isPhoto || panelHasControls) return false;
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        downX = e.getX();
                        downY = e.getY();
                        tracking = true;
                        break;
                    case android.view.MotionEvent.ACTION_POINTER_DOWN:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        tracking = false;   // 두 손가락이나 취소는 넘기기가 아니다
                        break;
                    case android.view.MotionEvent.ACTION_UP: {
                        if (!tracking) break;
                        tracking = false;
                        float dx = e.getX() - downX;
                        float dy = e.getY() - downY;
                        boolean swipe = Math.abs(dx) >= dp(60) && Math.abs(dx) > 2f * Math.abs(dy);
                        if (swipe && photos != null && photos.size() > 1) {
                            // 누르기로 처리되지 않게 여기서 끝낸다 (재생바가 같이 열리지 않도록).
                            v.setPressed(false);
                            v.cancelLongPress();
                            showPhoto(dx < 0 ? 1 : -1, true);   // 왼쪽으로 밀면 다음 장
                            return true;
                        }
                        break;
                    }
                    default:
                        break;
                }
                return false;
            }
        });

        setContentView(root);

        String name = getIntent().getStringExtra(EXTRA_TITLE);
        if (name == null) name = pendingUri.getLastPathSegment();
        mediaKey = name == null ? "" : name;
        itemKey = Recents.keyOf(this, pendingUri, getIntent().getStringExtra(EXTRA_USB_TREE));

        isPhoto = getIntent().getBooleanExtra(EXTRA_PHOTO, false) || looksLikePhoto(pendingUri);

        if (isPhoto) {
            // 이전/다음 사진으로 넘기려면 목록이 필요하다. 목록 화면과 같은 정렬을
            // 다시 돌려서 지금 사진의 자리를 찾는다 (MediaLibrary 주석 참고).
            String usbTree = getIntent().getStringExtra(EXTRA_USB_TREE);
            String usbDoc = getIntent().getStringExtra(EXTRA_USB_DOC);
            if (usbTree != null && usbDoc != null) {
                // USB 드라이브는 MediaStore 에 없다 — 같은 USB 폴더의 사진으로 목록을 만든다.
                photos = UsbLibrary.photos(this, Uri.parse(usbTree), usbDoc);
            } else {
                String folder = getIntent().getStringExtra(EXTRA_FOLDER);
                // 다른 앱이 인텐트로 넘겨준 사진이면 폴더를 모른다. 파일 경로에서 되찾는다.
                if (folder == null) folder = MediaLibrary.folderOf(this, pendingUri);
                photos = MediaLibrary.list(this, MediaLibrary.Kind.IMAGE, folder);
            }
            photoIndex = MediaLibrary.indexOf(photos, pendingUri);
            // 사진은 좌우반전이 기본으로 켜져 있고, 사용자가 바꾼 값은 저장돼 다음에도 유지된다.
            glView.setSwapLR(getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getBoolean(KEY_PHOTO_SWAP, true));
            beginPhoto();
            applySavedSubtitlePrefs();
            videoFile = resolveMediaFile(pendingUri);
            refreshLabels();
            return;
        }

        SourceFormat saved = loadSavedFormat(mediaKey);
        if (saved != null) {
            // 전에 사용자가 직접 고른 값. 이건 무엇보다 우선한다.
            manualChoice = true;
            applySourceFormat(saved);
        } else {
            // 파일명은 참고만 한다 — 틀리게 붙어 있는 경우가 흔하다.
            // 판별이 끝날 때까지의 임시값으로만 쓰고, 결과가 나오면 픽셀 판별로 덮어쓴다.
            SourceFormat byName = SourceFormat.fromName(mediaKey);
            // 판별이 끝날 때까지의 임시값이다. 패널에는 알리지 않는다 —
            // 이 추측만 보고 Leia 변환기를 만들기 시작하면, 0.5초 뒤 판별이
            // 3D 라고 답할 때 이미 만들어지고 있는 엔진과 출력면을 두고 다툰다.
            glView.setSourceFormat(byName != null ? byName : SourceFormat.MONO_2D);
            startStereoDetection();
        }

        applySavedSubtitlePrefs();
        videoFile = resolveMediaFile(pendingUri);
        autoLoadSubtitle();
        refreshLabels();
    }

    /**
     * 저장된 자막 설정을 적용한다.
     * SeekBar 는 setProgress 시점에 리스너가 없어서 콜백이 안 오고,
     * 슬라이더 생성 도중엔 아직 만들어지지 않은 버튼이 있어 refreshLabels 도 못 부른다.
     * 그래서 화면 구성이 끝난 뒤 여기서 한 번에 적용한다.
     */
    private void applySavedSubtitlePrefs() {
        android.content.SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        subtitleScale = Math.max(0.4f, sp.getInt(KEY_SUB_SCALE, 100) / 100f);
        glView.setSubtitleY(sp.getInt(KEY_SUB_Y, 4) / 100f);
        glView.setSubtitleDepth(sp.getInt(KEY_SUB_DEPTH, 0));
        applySavedGeometryPrefs();
    }

    /**
     * 파일마다 따로 기억하는 값 (화면 비, 수렴).
     *
     * 전역으로 두면 안 된다. 화면 비는 그 파일이 어떻게 눌려 담겼느냐의 문제이고,
     * 수렴은 그 소스를 만들 때 쓴 설정의 문제라 둘 다 파일마다 다르다. 사진은
     * 한 화면에서 계속 넘겨 보므로 넘길 때마다 다시 읽어야 한다.
     */
    private void applySavedGeometryPrefs() {
        android.content.SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        glView.setAspectOverride(sp.getFloat(KEY_ASPECT + mediaKey, 0f));
        glView.setConvergence(sp.getFloat(KEY_CONV + mediaKey, 0f));
        syncAspectUi();
        syncConvergenceUi();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------ 사진

    /** 인텐트로 열렸을 때는 사진이라는 표시가 없다. MIME 과 확장자로 알아본다. */
    private boolean looksLikePhoto(Uri uri) {
        try {
            String t = getContentResolver().getType(uri);
            if (t != null) return t.startsWith("image/");
        } catch (Exception ignored) { }
        return MediaLibrary.isPhotoName(uri.getLastPathSegment());
    }

    /**
     * 사진의 스테레오 배치를 정하고, 정해지면 띄운다.
     *
     * 영상과 달리 재생을 먼저 시작하지 않는다. 사진은 원본 해상도를 여는 즉시
     * 정확히 읽을 수 있어서(inJustDecodeBounds) half/full 을 틀릴 일이 없고,
     * 판별도 프레임 한 장이면 끝난다. 확정한 뒤에 띄우면 화면이 한 번도 안 튄다.
     */
    private void beginPhoto() {
        rememberRecent();
        SourceFormat saved = loadSavedFormat(mediaKey);
        if (saved != null) {
            manualChoice = true;
            applySourceFormat(saved);
            formatReady = true;
            maybeStartPlayback();
            return;
        }

        formatReady = false;
        final Uri uri = pendingUri;
        new Thread(new Runnable() {
            @Override public void run() {
                final SourceFormat f = StereoDetect.detectImage(PlayerActivity.this, uri);
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (uri != pendingUri) return;   // 그 사이 다른 사진으로 넘어갔다
                        if (!manualChoice) {
                            detected = (f != null);
                            applySourceFormat(f == null ? SourceFormat.MONO_2D : f);
                        }
                        formatReady = true;
                        maybeStartPlayback();
                        refreshLabels();
                    }
                });
            }
        }, "photo-detect").start();
    }

    /** 목록에서 delta 만큼 떨어진 사진으로 넘어간다. 끝에서는 반대편으로 돈다. */
    private void showPhoto(int delta) {
        showPhoto(delta, false);
    }

    /** quiet: 몇 번째 / 파일 이름 알림을 띄우지 않는다 (밀어서 넘길 때). */
    private void showPhoto(int delta, boolean quiet) {
        if (photos == null || photos.isEmpty()) return;
        if (photoIndex < 0) photoIndex = 0;
        int n = photos.size();
        photoIndex = ((photoIndex + delta) % n + n) % n;

        MediaLibrary.Item it = photos.get(photoIndex);
        pendingUri = it.uri;
        mediaKey   = it.name;
        itemKey    = Recents.keyOf(this, pendingUri, getIntent().getStringExtra(EXTRA_USB_TREE));

        // 엔진을 먼저 놓는다. 배치가 바뀌면 패널이 출력면을 갈아끼우는데,
        // 그때 프레임이 들어오고 있으면 서피스를 두고 다투게 된다.
        if (engine != null) { engine.release(); engine = null; }

        manualChoice = false;
        detected     = false;
        convMeasured = null;
        selectedEmbeddedText = null;   // 사진에는 트랙이 없다 — 표시만 정리
        selectedAudioTrack   = null;
        applySavedGeometryPrefs();
        videoFile = resolveMediaFile(pendingUri);

        if (!quiet) {
            toast((photoIndex + 1) + " / " + n + "  " + it.name, Toast.LENGTH_SHORT);
        }
        beginPhoto();
        refreshLabels();
    }

    /** 세 조건이 다 서면 띄운다 ({@link #surfaceReady} 주석 참고). */
    private void maybeStartPlayback() {
        if (!surfaceReady || !panelReady || !formatReady) return;
        startPlayback();
    }

    // ---------------------------------------------------------- 이어보기

    /** 지금 파일의 열쇠 (Recents). 기기 파일도 USB 도 아니면 null. */
    private String itemKey;

    /** 이 파일을 마지막으로 본 지점. 없으면 0. */
    private long loadResumeMs() {
        return Recents.position(this, itemKey, mediaKey);
    }

    /** 목록 화면의 이어보기 줄에 나올 "마지막으로 본 것"으로 적는다. */
    private void rememberRecent() {
        if (itemKey == null) return;
        Recents.Entry e = new Recents.Entry();
        e.key = itemKey;
        e.uri = pendingUri;
        e.title = mediaKey;
        e.photo = isPhoto;
        e.usbTree = getIntent().getStringExtra(EXTRA_USB_TREE);
        e.usbDoc = getIntent().getStringExtra(EXTRA_USB_DOC);
        if (e.usbTree == null) e.folder = MediaLibrary.folderOf(this, pendingUri);
        if (isPhoto && photos != null && photoIndex >= 0) {
            e.note = (photoIndex + 1) + " / " + photos.size();
        }
        Recents.remember(this, e);
    }

    /**
     * 재생 위치를 주기적으로 저장한다. 매 틱(150ms)마다 쓰면 낭비라 5초 간격으로만 기록한다.
     * 끝까지 본 파일은 기록을 지워서 다음에 처음부터 시작하게 한다.
     */
    private void savePositionPeriodically(long pos, long dur) {
        if (dur <= 0 || seeking) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastSavedAt < SAVE_EVERY_MS) return;
        lastSavedAt = now;
        writePosition(pos, dur);
    }

    private void writePosition(long pos, long dur) {
        if (isPhoto || dur <= 0) return;
        // 이어 볼 자리로 아직 옮기기 전이다. 지금 위치(맨 앞)를 적으면 그 자리를 잃는다.
        if (pendingResumeMs > 0) return;
        boolean started = pos >= MIN_SAVE_MS;
        boolean finished = started && pos >= dur - END_MARGIN_MS;
        Recents.savePosition(this, itemKey, mediaKey, pos, dur, started, finished);
        if (finished) Recents.forget(this, itemKey);      // 이어 볼 것이 없다
        else if (started) rememberRecent();
    }

    /** 앱을 벗어나거나 닫을 때는 즉시 기록한다. */
    private void savePositionNow() {
        if (engine == null) return;
        writePosition(engine.getPosition(), engine.getDuration());
    }

    /** 현재 위치에서 상대 이동. 사진이면 이전/다음 장으로 넘어간다. */
    private void skip(long deltaMs) {
        if (isPhoto) {
            // 30초 -> 한 장, 5분 -> 열 장.
            int step = Math.abs(deltaMs) >= 300_000L ? 10 : 1;
            showPhoto(deltaMs > 0 ? step : -step);
            return;
        }
        if (engine == null) return;
        long dur = engine.getDuration();
        long target = engine.getPosition() + deltaMs;
        if (target < 0) target = 0;
        if (dur > 0 && target > dur - 1000) target = Math.max(0, dur - 1000);
        engine.seekTo(target);
        lastCueText = null;                     // 자막 다시 계산
        toast((deltaMs > 0 ? "▶▶ " : "◀◀ ") + fmt(target), Toast.LENGTH_SHORT);
    }

    // ------------------------------------------------------------ 재생바

    private View buildBottomBar() {
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(Color.argb(200, 0, 0, 0));
        bottomBar.setPadding(dp(12), dp(6), dp(12), dp(6));
        bottomBar.setClickable(true);          // 터치가 glView 로 새지 않게

        btnList = new Button(this);
        btnList.setText(R.string.btn_list);
        btnList.setAllCaps(false);
        btnList.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { backToList(); }
        });
        bottomBar.addView(btnList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 빠른 이동. 짧게 = 30초, 길게 = 5분.
        // 사진이면 시간이 없으니 같은 버튼을 이전/다음 장으로 쓴다 (길게 = 10장).
        addSkipButton(bottomBar, "◀◀", -30_000L, -300_000L);

        btnPlay = new Button(this);
        btnPlay.setText("❚❚");
        btnPlay.setAllCaps(false);
        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (engine == null) return;
                if (engine.isPlaying()) engine.pause(); else engine.play();
                refreshLabels();
            }
        });
        bottomBar.addView(btnPlay, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        addSkipButton(bottomBar, "▶▶", 30_000L, 300_000L);

        seekBar = new SeekBar(this);
        seekBar.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                if (engine != null) engine.seekTo(s.getProgress() * 1000L);
                lastCueText = null;                 // 자막 다시 계산
            }
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = dp(12);
        sp.rightMargin = dp(12);
        bottomBar.addView(seekBar, sp);

        timeText = new TextView(this);
        timeText.setTextColor(Color.WHITE);
        timeText.setTextSize(14f);
        timeText.setText("00:00 / 00:00");
        bottomBar.addView(timeText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        btnSettings = new Button(this);
        btnSettings.setText(R.string.btn_settings);
        btnSettings.setAllCaps(false);
        btnSettings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean show = settingsPanel.getVisibility() != View.VISIBLE;
                if (show) {
                    // 재생바를 가리지 않도록 패널을 그 위에서 끝낸다.
                    FrameLayout.LayoutParams lp =
                            (FrameLayout.LayoutParams) settingsPanel.getLayoutParams();
                    lp.bottomMargin = bottomBar.getHeight();
                    settingsPanel.setLayoutParams(lp);
                }
                settingsPanel.setVisibility(show ? View.VISIBLE : View.GONE);
                refreshLabels();
            }
        });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gp.leftMargin = dp(12);
        bottomBar.addView(btnSettings, gp);

        return bottomBar;
    }

    /** 빠른 이동 버튼. 짧게 누르면 short, 길게 누르면 long 만큼 이동한다. */
    private void addSkipButton(LinearLayout parent, String label,
                               final long shortMs, final long longMs) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { skip(shortMs); }
        });
        b.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { skip(longMs); return true; }
        });
        parent.addView(b, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void backToList() {
        savePositionNow();
        if (engine != null) { engine.pause(); }
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
    }

    // ---------------------------------------------------------- 설정 패널

    private View buildSettingsPanel() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.argb(230, 16, 20, 24));
        scroll.setClickable(true);

        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(16), dp(16), dp(16), dp(16));

        statusText = new TextView(this);
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(12f);
        p.addView(statusText);

        p.addView(header(getString(R.string.hdr_3d)));
        btnSource = panelButton(p, getString(R.string.btn_source, ""), new View.OnClickListener() {
            @Override public void onClick(View v) {
                manualChoice = true;
                applySourceFormat(glView.getSourceFormat().next());
                refreshLabels();
            }
        });
        btnOutput = panelButton(p, getString(R.string.btn_output, ""), new View.OnClickListener() {
            @Override public void onClick(View v) {
                Stereo3DView.Output[] cycle = {
                        Stereo3DView.Output.THREE_D,
                        Stereo3DView.Output.TWO_D,
                        Stereo3DView.Output.SBS_DEBUG};
                Stereo3DView.Output cur = glView.getOutput();
                int i = 0;
                for (int k = 0; k < cycle.length; k++) if (cycle[k] == cur) i = k;
                applyOutput(cycle[(i + 1) % cycle.length]);
                refreshLabels();
            }
        });
        btnSwap = panelButton(p, getString(R.string.btn_swap_off), new View.OnClickListener() {
            @Override public void onClick(View v) {
                glView.setSwapLR(!glView.isSwapLR());
                if (isPhoto) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putBoolean(KEY_PHOTO_SWAP, glView.isSwapLR()).apply();
                }
                refreshLabels();
            }
        });

        // 소스를 잘못 건드리면 그 선택이 이 파일에 저장돼 이후 자동 판별이 막힌다.
        // 되돌릴 방법이 있어야 한다.
        panelButton(p, getString(R.string.btn_redetect), new View.OnClickListener() {
            @Override public void onClick(View v) { redetect(); }
        });

        // 소스 비율이 틀리게 담긴 파일이 흔하다 (2.39:1 영화를 16:10 에 늘려 담은 것 등).
        // 자주 쓰는 컨트롤이라 자막 설정보다 위, 기하 그룹에 둔다.
        btnAspect = panelButton(p, getString(R.string.btn_aspect, ""), new View.OnClickListener() {
            @Override public void onClick(View v) { cycleAspect(1); }
        });

        // 프리셋만으로는 부족하다. 소스를 만든 사람이 임의 비율로 눌러 담은 파일이 있어서
        // (2.39:1 을 16:10 에 채워 넣은 것 등) 눈으로 맞출 수 있어야 한다.
        // 1.00 ~ 3.00 을 100 단위로 훑는다. 움직이면 프리셋 대신 이 값이 쓰인다.
        aspectLabel = label(aspectSliderText());
        p.addView(aspectLabel);
        aspectSeek = slider(200, aspectSliderInit(), new OnValue() {
            @Override public void set(int v) {
                float a = (100 + v) / 100f;          // 1.00 .. 3.00
                glView.setAspectOverride(a);
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putFloat(KEY_ASPECT + mediaKey, a).apply();
                if (aspectLabel != null) aspectLabel.setText(aspectSliderText());
                refreshLabels();
            }
        });
        p.addView(aspectSeek);

        p.addView(label(getString(R.string.lbl_depth)));
        depthSeek = slider(300, 100, new OnValue() {
            @Override public void set(int v) {
                glView.setDepth(v / 100f);
                if (panel != null) panel.setConversionStrength(v / 100f);
                refreshLabels();
            }
        });
        p.addView(depthSeek);

        // 수렴 보정.
        //
        // 게임에서 뽑은 SBS 는 만들 때의 화면과 convergence 설정이 픽셀 수로 굳어 있다.
        // 그것을 태블릿 눈 상자(1920px)에 맞춰 늘리거나 줄이면 시차도 같은 비율로 변해
        // 소스마다 입체가 다르게 느껴진다. 여기서 화면 기준으로 다시 맞춘다.
        convLabel = label(convText());
        p.addView(convLabel);
        convSeek = slider(CONV_STEPS, convSliderInit(), new OnValue() {
            @Override public void set(int v) { setConvergence(v - CONV_MID, true); }
        });
        p.addView(convSeek);

        panelButton(p, getString(R.string.btn_auto_converge), new View.OnClickListener() {
            @Override public void onClick(View v) { autoConverge(); }
        });

        p.addView(header(getString(R.string.hdr_subtitle)));
        subtitleName = new TextView(this);
        subtitleName.setTextColor(Color.LTGRAY);
        subtitleName.setTextSize(11f);
        p.addView(subtitleName);

        // 자막 선택과 오디오 트랙을 한 줄에 나란히 — 컨테이너 안의 두 트랙 종류를
        // 같은 자리에서 다루는 것이 자연스럽다 (HANDOFF 1-① 참고).
        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);

        btnSubtitle = new Button(this);
        btnSubtitle.setText(R.string.btn_pick_subtitle);
        btnSubtitle.setAllCaps(false);
        btnSubtitle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickSubtitle(); }
        });
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        subRow.addView(btnSubtitle, subLp);

        btnAudioTrack = new Button(this);
        btnAudioTrack.setText(R.string.btn_pick_audio);
        btnAudioTrack.setAllCaps(false);
        btnAudioTrack.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickAudioTrack(); }
        });
        LinearLayout.LayoutParams audioLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        audioLp.leftMargin = dp(8);
        subRow.addView(btnAudioTrack, audioLp);

        p.addView(subRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 자막 관련 값은 저장해 둔다. 매번 다시 맞추게 하면 안 된다.
        final android.content.SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);

        p.addView(label(getString(R.string.lbl_sub_size)));
        subSizeSeek = slider(200, sp.getInt(KEY_SUB_SCALE, 100), new OnValue() {
            @Override public void set(int v) {
                subtitleScale = Math.max(0.4f, v / 100f);
                lastCueText = null;                 // 다시 그리게
                sp.edit().putInt(KEY_SUB_SCALE, v).apply();
            }
        });
        p.addView(subSizeSeek);

        p.addView(label(getString(R.string.lbl_sub_pos)));
        subPosSeek = slider(40, sp.getInt(KEY_SUB_Y, 4), new OnValue() {
            @Override public void set(int v) {
                glView.setSubtitleY(v / 100f);
                sp.edit().putInt(KEY_SUB_Y, v).apply();
            }
        });
        p.addView(subPosSeek);

        p.addView(label(getString(R.string.lbl_sub_depth)));
        subDepthSeek = slider(60, sp.getInt(KEY_SUB_DEPTH, 0), new OnValue() {
            @Override public void set(int v) {
                glView.setSubtitleDepth(v);
                sp.edit().putInt(KEY_SUB_DEPTH, v).apply();
            }
        });
        p.addView(subDepthSeek);

        // 엔진 선택 버튼은 없다. 영상은 ExoPlayer 하나뿐이다 (VideoEngine 주석 참고).

        p.addView(header(getString(R.string.hdr_file)));
        // 목록 화면의 이어보기 줄. 무엇을 봤는지 첫 화면에 보이는 것이 싫으면 끈다.
        btnRecent = panelButton(p, recentLabel(), new View.OnClickListener() {
            @Override public void onClick(View v) {
                Recents.setOn(PlayerActivity.this, !Recents.isOn(PlayerActivity.this));
                if (Recents.isOn(PlayerActivity.this) && isPhoto) rememberRecent();
                btnRecent.setText(recentLabel());
            }
        });
        panelButton(p, getString(R.string.btn_delete_file), new View.OnClickListener() {
            @Override public void onClick(View v) { confirmDeleteCurrentFile(); }
        });

        scroll.addView(p);
        return scroll;
    }

    private String recentLabel() {
        return getString(Recents.isOn(this) ? R.string.recent_btn_on : R.string.recent_btn_off);
    }

    private interface OnValue { void set(int v); }

    private SeekBar slider(int max, int initial, final OnValue cb) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setProgress(initial);
        s.setOnSeekBarChangeListener(new SimpleSeek() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { cb.set(p); }
        });
        return s;
    }

    private TextView header(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextColor(Color.parseColor("#00D8FF"));
        tv.setTextSize(13f);
        tv.setPadding(0, dp(14), 0, dp(4));
        return tv;
    }

    private TextView label(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextColor(Color.LTGRAY);
        tv.setTextSize(11f);
        tv.setPadding(0, dp(8), 0, 0);
        return tv;
    }

    private Button panelButton(LinearLayout parent, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        parent.addView(b, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    // -------------------------------------------------------------- 자막

    /**
     * content:// / file:// 에서 실제 파일 경로를 얻는다 (자막을 옆에서 찾기 위해).
     * 사진에도 그대로 쓴다 — MediaStore 의 DATA 컬럼 이름("_data")이 영상과 같다.
     */
    private File resolveMediaFile(Uri uri) {
        try {
            if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
                return new File(uri.getPath());
            }
            if ("content".equals(uri.getScheme())) {
                Cursor c = getContentResolver().query(
                        uri, new String[]{MediaStore.Video.Media.DATA}, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst()) {
                            String path = c.getString(0);
                            if (path != null) return new File(path);
                        }
                    } finally { c.close(); }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    // -------------------------------------------------------------- 파일 삭제

    /**
     * SMB·DLNA·유튜브 등 네트워크 소스는 뺀다 — resolveMediaFile() 이 file/content
     * 스킴만 처리하므로 videoFile 이 null 이면 로컬 파일이 아니라는 뜻이다.
     */
    private void confirmDeleteCurrentFile() {
        if (videoFile == null) {
            toast(R.string.delete_unsupported, Toast.LENGTH_LONG);
            return;
        }
        final Uri uri = pendingUri;
        final File file = videoFile;
        // play 배포판(스코프드 스토리지): 남의 파일은 우리가 못 지운다 — 시스템 확인창을
        // 띄우는 삭제 요청으로 넘기고, 결과는 onActivityResult(REQ_DELETE) 로 온다.
        if (BuildConfig.PLAY && Build.VERSION.SDK_INT >= 30 && "content".equals(uri.getScheme())) {
            try {
                android.app.PendingIntent pi = MediaStore.createDeleteRequest(
                        getContentResolver(), Collections.singletonList(uri));
                pendingDeleteUri = uri;
                startIntentSenderForResult(pi.getIntentSender(), REQ_DELETE, null, 0, 0, 0);
            } catch (Exception e) {
                toast(getString(R.string.delete_failed, mediaKey), Toast.LENGTH_LONG);
            }
            return;
        }
        if (panel != null && panel.showQuestion(getString(R.string.dlg_delete_title),
                getString(R.string.dlg_delete_message, mediaKey), getString(R.string.action_delete),
                () -> performDelete(uri, file))) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_delete_title)
                .setMessage(getString(R.string.dlg_delete_message, mediaKey))
                .setPositiveButton(R.string.action_delete, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { performDelete(uri, file); }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /** MediaStore 로 먼저 지운다(인덱스+실파일 동시 제거). 안 되면 실경로로 직접 지운다. */
    private void performDelete(Uri uri, File file) {
        boolean ok;
        try {
            ok = getContentResolver().delete(uri, null, null) > 0;
        } catch (Exception e) {
            ok = false;
        }
        if (!ok) {
            try { ok = file.delete(); } catch (Exception ignored) { ok = false; }
        }
        if (!ok) {
            toast(getString(R.string.delete_failed, mediaKey), Toast.LENGTH_LONG);
            return;
        }
        afterDelete(uri);
    }

    /** 지워진 뒤: 사진은 다음 장으로, 영상은 목록으로. */
    private void afterDelete(Uri uri) {
        Recents.forget(this, itemKey);
        if (isPhoto) {
            if (photos != null) {
                int idx = MediaLibrary.indexOf(photos, uri);
                if (idx >= 0) photos.remove(idx);
            }
            if (photos == null || photos.isEmpty()) { finish(); return; }
            if (photoIndex >= photos.size()) photoIndex = photos.size() - 1;
            showPhoto(0);   // 삭제로 당겨진 자리를 다시 그린다
        } else {
            // 영상은 다음/이전 넘기기가 없어 목록 화면으로 돌아간다.
            finish();
        }
    }

    private void autoLoadSubtitle() {
        String ytSub = getIntent().getStringExtra(EXTRA_SUBTITLE_PATH);
        if (ytSub != null) { loadSubtitle(new File(ytSub)); return; }

        // SMB 소스는 java.io.File 이 아니라(resolveMediaFile() 이 file/content 스킴만
        // 처리한다) videoFile 이 null 이라 findSibling() 이 아무것도 못 찾는다 —
        // 실기에서 같은 폴더에 같은 이름의 .smi 가 있는데도 자막이 전혀 안 잡히던
        // 원인이 이거였다. SMB 는 네트워크 호출이라 따로 배경 스레드에서 처리한다.
        if (pendingUri != null && "smb".equals(pendingUri.getScheme())) {
            autoLoadSubtitleSmb(pendingUri);
            return;
        }

        // USB 드라이브의 영상도 파일 경로가 없다 (UsbLibrary 주석). 같은 USB 폴더를
        // 폴더 선택 허락으로 훑어 이름이 겹치는 자막을 찾는다.
        final String usbTree = getIntent().getStringExtra(EXTRA_USB_TREE);
        final String usbDoc = getIntent().getStringExtra(EXTRA_USB_DOC);
        if (usbTree != null && usbDoc != null) {
            final Uri videoUri = pendingUri;
            final String videoName = mediaKey;
            new Thread(new Runnable() {
                @Override public void run() {
                    final File f = UsbLibrary.findSubtitle(PlayerActivity.this,
                            Uri.parse(usbTree), usbDoc, videoName);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (isStaleRequest(videoUri)) return;
                            if (f != null) loadSubtitle(f); else updateSubtitleName();
                        }
                    });
                }
            }, "usb-subtitle-auto").start();
            return;
        }

        File sub = Subtitles.findSibling(videoFile);
        if (sub != null) loadSubtitle(sub);
        else updateSubtitleName();
    }

    /** 내장 자막을 자동으로 켜 볼지 (영상마다 한 번). */
    private boolean embeddedAutoTried = false;

    /**
     * 외부 자막이 없으면 영상 안에 든 자막을 자동으로 켠다 — 한국어가 있으면 그것, 없으면
     * 첫 텍스트 자막. 지금까지는 내장 자막이 기본으로 꺼져 있어(ExoEngine) 메뉴에서 직접
     * 골라야만 나왔다. 외부 자막이 나중에 잡히면 loadSubtitle 이 내장 쪽을 끈다.
     */
    private void autoSelectEmbeddedSubtitle() {
        if (embeddedAutoTried || engine == null || isPhoto) return;
        if (subtitleTrack != null || selectedEmbeddedText != null) return;
        List<TrackInfo> tracks = engine.textTracks();
        if (tracks == null || tracks.isEmpty()) return;
        embeddedAutoTried = true;
        TrackInfo pick = null;
        for (TrackInfo t : tracks) {
            if (t.imageBased) continue;
            String l = t.label == null ? "" : t.label.toLowerCase(Locale.US);
            if (l.contains("ko") || l.contains("한국") || l.contains("kor")) { pick = t; break; }
            if (pick == null) pick = t;
        }
        if (pick == null) return;
        selectedEmbeddedText = pick;
        engine.selectTextTrack(pick);
        updateSubtitleName();
        toast(getString(R.string.sub_embedded_prefix, pick.label), Toast.LENGTH_SHORT);
    }

    private void autoLoadSubtitleSmb(final Uri videoUri) {
        new Thread(new Runnable() {
            @Override public void run() {
                Uri sub = SmbSubtitles.findSibling(PlayerActivity.this, videoUri);
                final File f = sub != null ? SmbSubtitles.download(PlayerActivity.this, sub) : null;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isStaleRequest(videoUri)) return;   // 그 사이 다른 영상으로 넘어갔다
                        if (f != null) loadSubtitle(f); else updateSubtitleName();
                    }
                });
            }
        }, "smb-subtitle-auto").start();
    }

    /** 배경 스레드가 끝났을 때 이미 다른 영상으로 넘어갔는지 본다. */
    private boolean isStaleRequest(Uri requested) {
        return pendingUri == null || !pendingUri.equals(requested);
    }

    private void loadSubtitle(File f) {
        // 외부 자막이 들어오면 자동으로 켰던 내장 자막은 끈다 (겹쳐 보이지 않게).
        if (selectedEmbeddedText != null) {
            selectedEmbeddedText = null;
            if (engine != null) engine.selectTextTrack(null);
        }
        subtitleTrack = Subtitles.load(f);
        lastCueText = null;
        glView.setSubtitleBitmap(null);
        if (subtitleTrack == null) {
            toast(getString(R.string.sub_load_failed, f.getName()), Toast.LENGTH_LONG);
        } else {
            toast(getString(R.string.sub_loaded,
                    subtitleTrack.name, subtitleTrack.size()), Toast.LENGTH_SHORT);
        }
        updateSubtitleName();
    }

    private void updateSubtitleName() {
        if (subtitleName == null) return;
        String txt = selectedEmbeddedText != null ? selectedEmbeddedText.label
                : subtitleTrack == null ? getString(R.string.sub_none) : subtitleTrack.name;
        subtitleName.setText(txt);
    }

    /**
     * 영상 폴더·흔한 폴더에서 찾은 외부 자막 파일과, 컨테이너 안의 내장 자막 트랙을
     * 한 목록에 같이 보여준다 (HANDOFF 1-① 참고). 사진이나 아직 트랙을 못 읽은
     * 상태면 내장 쪽은 그냥 빈 목록이라 외부 파일만 남는다.
     */
    private void pickSubtitle() {
        // SMB 는 videoFile 이 없어(자세한 이유는 autoLoadSubtitle() 주석 참고) 아래
        // 로컬 폴더 훑기가 전혀 안 먹힌다 — 목록도 네트워크 호출이라 배경 스레드로 뺀다.
        if (pendingUri != null && "smb".equals(pendingUri.getScheme())) {
            pickSubtitleSmb();
            return;
        }

        // play 배포판(targetSdk 35)은 스코프드 스토리지라 남의 .srt/.smi 를 폴더째 훑을 수
        // 없다 — 대신 "파일에서 고르기…" 항목으로 시스템 파일 선택창을 연다.
        final boolean saf = BuildConfig.PLAY;
        final List<File> found = new ArrayList<>();
        // USB 영상: 같은 USB 폴더의 자막 (캐시로 복사해 둔 것).
        String usbTree = getIntent().getStringExtra(EXTRA_USB_TREE);
        String usbDoc = getIntent().getStringExtra(EXTRA_USB_DOC);
        if (usbTree != null && usbDoc != null) {
            found.addAll(UsbLibrary.allSubtitles(this, Uri.parse(usbTree), usbDoc));
        }
        if (!saf) {
            List<File> dirs = new ArrayList<>();
            if (videoFile != null && videoFile.getParentFile() != null) dirs.add(videoFile.getParentFile());
            dirs.add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES));
            dirs.add(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS));
            dirs.add(new File(Environment.getExternalStorageDirectory(), "Subtitles"));

            for (File d : dirs) {
                if (d == null || !d.isDirectory()) continue;
                File[] fs = d.listFiles();
                if (fs == null) continue;
                for (File f : fs) {
                    if (f.isFile() && Subtitles.isSubtitle(f.getName().toLowerCase(Locale.US))
                            && !found.contains(f)) {
                        found.add(f);
                    }
                }
            }
        }

        final List<TrackInfo> embedded = engine == null
                ? Collections.<TrackInfo>emptyList() : engine.textTracks();

        if (!saf && found.isEmpty() && embedded.isEmpty()) {
            toast(R.string.sub_not_found, Toast.LENGTH_LONG);
            return;
        }

        final int safSlot  = saf ? 1 : 0;      // 항목 1 = "파일에서 고르기…"
        final int extCount = found.size();
        final String[] items = new String[1 + safSlot + extCount + embedded.size()];
        items[0] = getString(R.string.sub_none);
        if (saf) items[1] = getString(R.string.sub_pick_file);
        for (int i = 0; i < extCount; i++) items[1 + safSlot + i] = found.get(i).getName();
        for (int i = 0; i < embedded.size(); i++) {
            TrackInfo t = embedded.get(i);
            items[1 + safSlot + extCount + i] = getString(R.string.sub_embedded_prefix, t.label)
                    + (t.imageBased ? getString(R.string.sub_image_suffix) : "");
        }

        choose(R.string.btn_pick_subtitle, items, (d, which) -> {
                    if (which == 0) {
                        selectedEmbeddedText = null;
                        subtitleTrack = null;
                        lastCueText = null;
                        glView.setSubtitleBitmap(null);
                        if (engine != null) engine.selectTextTrack(null);
                        updateSubtitleName();
                    } else if (saf && which == 1) {
                        openSubtitlePicker();
                    } else if (which <= safSlot + extCount) {
                        // 외부 파일을 고르면 내장 자막은 반드시 꺼야 한다 — 안 그러면
                        // onEmbeddedCue 가 계속 들어와 외부 자막과 겹친다.
                        selectedEmbeddedText = null;
                        if (engine != null) engine.selectTextTrack(null);
                        loadSubtitle(found.get(which - 1 - safSlot));
                    } else {
                        TrackInfo t = embedded.get(which - 1 - safSlot - extCount);
                        if (t.imageBased) {
                            toast(R.string.sub_image_unsupported, Toast.LENGTH_LONG);
                            return;
                        }
                        subtitleTrack = null;
                        lastCueText = null;
                        glView.setSubtitleBitmap(null);
                        selectedEmbeddedText = t;
                        if (engine != null) engine.selectTextTrack(t);
                        updateSubtitleName();
                    }
                });
    }

    /** play 배포판: 시스템 파일 선택창으로 .srt/.smi 를 고르게 한다 (스코프드 스토리지). */
    private void openSubtitlePicker() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_PICK_SUBTITLE);
        } catch (Exception e) {
            toast(R.string.sub_not_found, Toast.LENGTH_LONG);
        }
    }

    /**
     * 고른 문서를 캐시로 복사해 기존 파일 로더에 넘긴다. 파서가 확장자로 SRT/SMI 를 가르므로
     * 원래 이름을 살린다. 선택창에서 돌아오면 시스템 바가 올라와 있어 다시 내린다.
     */
    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        hideSystemUi();
        if (req == REQ_DELETE) {
            Uri uri = pendingDeleteUri;
            pendingDeleteUri = null;
            if (result == RESULT_OK && uri != null) afterDelete(uri);
            return;
        }
        if (req != REQ_PICK_SUBTITLE || result != RESULT_OK || data == null || data.getData() == null) return;
        final Uri doc = data.getData();
        new Thread(new Runnable() {
            @Override public void run() {
                final File f = copyDocumentToCache(doc);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (f == null) {
                            toast(R.string.sub_load_failed_generic, Toast.LENGTH_LONG);
                            return;
                        }
                        selectedEmbeddedText = null;
                        if (engine != null) engine.selectTextTrack(null);
                        loadSubtitle(f);
                    }
                });
            }
        }, "subtitle-copy").start();
    }

    private File copyDocumentToCache(Uri doc) {
        String name = null;
        Cursor c = null;
        try {
            c = getContentResolver().query(doc, new String[]{android.provider.OpenableColumns.DISPLAY_NAME},
                    null, null, null);
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        if (name == null || name.isEmpty()) name = "subtitle.srt";
        if (!Subtitles.isSubtitle(name.toLowerCase(Locale.US))) return null;
        try {
            File out = new File(getCacheDir(), "picked_" + name);
            try (java.io.InputStream in = getContentResolver().openInputStream(doc);
                 java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                if (in == null) return null;
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** {@link #pickSubtitle()} 의 SMB 판. 폴더 목록을 배경 스레드에서 받아온 뒤 같은 모양의 대화상자를 띄운다. */
    private void pickSubtitleSmb() {
        final Uri videoUri = pendingUri;
        new Thread(new Runnable() {
            @Override public void run() {
                final List<SmbSubtitles.Candidate> found =
                        SmbSubtitles.listSubtitles(PlayerActivity.this, videoUri);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isStaleRequest(videoUri)) return;   // 그 사이 다른 영상으로 넘어갔다
                        showSmbSubtitleDialog(found);
                    }
                });
            }
        }, "smb-subtitle-list").start();
    }

    private void showSmbSubtitleDialog(final List<SmbSubtitles.Candidate> found) {
        final List<TrackInfo> embedded = engine == null
                ? Collections.<TrackInfo>emptyList() : engine.textTracks();

        if (found.isEmpty() && embedded.isEmpty()) {
            toast(R.string.sub_not_found, Toast.LENGTH_LONG);
            return;
        }

        final int extCount = found.size();
        final String[] items = new String[1 + extCount + embedded.size()];
        items[0] = getString(R.string.sub_none);
        for (int i = 0; i < extCount; i++) items[1 + i] = found.get(i).name;
        for (int i = 0; i < embedded.size(); i++) {
            TrackInfo t = embedded.get(i);
            items[1 + extCount + i] = getString(R.string.sub_embedded_prefix, t.label)
                    + (t.imageBased ? getString(R.string.sub_image_suffix) : "");
        }

        choose(R.string.btn_pick_subtitle, items, (d, which) -> {
                    if (which == 0) {
                        selectedEmbeddedText = null;
                        subtitleTrack = null;
                        lastCueText = null;
                        glView.setSubtitleBitmap(null);
                        if (engine != null) engine.selectTextTrack(null);
                        updateSubtitleName();
                    } else if (which <= extCount) {
                        selectedEmbeddedText = null;
                        if (engine != null) engine.selectTextTrack(null);
                        downloadAndLoadSmbSubtitle(found.get(which - 1).uri);
                    } else {
                        TrackInfo t = embedded.get(which - 1 - extCount);
                        if (t.imageBased) {
                            toast(R.string.sub_image_unsupported, Toast.LENGTH_LONG);
                            return;
                        }
                        subtitleTrack = null;
                        lastCueText = null;
                        glView.setSubtitleBitmap(null);
                        selectedEmbeddedText = t;
                        if (engine != null) engine.selectTextTrack(t);
                        updateSubtitleName();
                    }
                });
    }

    private void downloadAndLoadSmbSubtitle(final Uri subtitleUri) {
        toast(R.string.sub_downloading, Toast.LENGTH_SHORT);
        new Thread(new Runnable() {
            @Override public void run() {
                final File f = SmbSubtitles.download(PlayerActivity.this, subtitleUri);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (f != null) {
                            loadSubtitle(f);
                        } else {
                            toast(getString(R.string.sub_load_failed,
                                    subtitleUri.getLastPathSegment()), Toast.LENGTH_LONG);
                        }
                    }
                });
            }
        }, "smb-subtitle-download").start();
    }

    /** 컨테이너 안의 오디오 트랙을 고른다. 사진이나 트랙이 없으면 안내만 한다. */
    private void pickAudioTrack() {
        if (engine == null) return;
        final List<TrackInfo> tracks = engine.audioTracks();
        if (tracks.isEmpty()) {
            toast(R.string.audio_track_none, Toast.LENGTH_SHORT);
            return;
        }

        final String[] items = new String[tracks.size() + 1];
        items[0] = getString(R.string.audio_track_default);
        for (int i = 0; i < tracks.size(); i++) items[i + 1] = tracks.get(i).label;

        choose(R.string.btn_pick_audio, items, (d, which) -> {
                    TrackInfo t = which == 0 ? null : tracks.get(which - 1);
                    selectedAudioTrack = t;
                    if (engine != null) engine.selectAudioTrack(t);
                    toast(getString(R.string.audio_track_selected, items[which]), Toast.LENGTH_SHORT);
                });
    }

    // ---------------------------------------------- 알림·고르기 (패널이 맡을 수 있다)

    private void toast(int text, int length) { toast(getString(text), length); }

    private void toast(CharSequence text, int length) {
        if (panel == null || !panel.showMessage(text)) Toast.makeText(this, text, length).show();
    }

    private void choose(int title, CharSequence[] items, DialogInterface.OnClickListener pick) {
        if (panel != null && panel.showChoices(getString(title), items, pick)) return;
        new AlertDialog.Builder(this).setTitle(title).setItems(items, pick).show();
    }

    /** 조작을 맡은 패널이 쓰는 리모컨. 값은 설정 패널의 슬라이더를 움직여서 바꾼다. */
    private final class Remote implements PlayerRemote {
        @Override public boolean isPhoto()   { return isPhoto; }
        @Override public boolean isPlaying() { return engine != null && engine.isPlaying(); }
        @Override public long duration()     { return engine == null ? 0 : engine.getDuration(); }

        @Override public String photoPosition() {
            return isPhoto ? timeText.getText().toString() : null;
        }

        @Override public void backToList()         { PlayerActivity.this.backToList(); }
        @Override public void togglePlay()         { btnPlay.performClick(); }
        @Override public void skip(long deltaMs)   { PlayerActivity.this.skip(deltaMs); }
        @Override public void swipePhoto(int d)    { showPhoto(d, true); }

        @Override public void seekTo(long ms) {
            if (engine != null) engine.seekTo(ms);
            lastCueText = null;                     // 자막 다시 계산
        }

        @Override public SourceFormat sourceFormat() { return glView.getSourceFormat(); }

        @Override public String sourceOrigin() {
            return getString(manualChoice ? R.string.status_manual
                    : detected ? R.string.status_auto : R.string.status_detecting);
        }

        @Override public void setSourceFormat(SourceFormat f) {
            manualChoice = true;
            applySourceFormat(f);
            refreshLabels();
        }

        @Override public void redetectSource() { redetect(); }

        @Override public boolean isThreeD() { return glView.getOutput() != Stereo3DView.Output.TWO_D; }

        @Override public void setThreeD(boolean on) {
            applyOutput(on ? Stereo3DView.Output.THREE_D : Stereo3DView.Output.TWO_D);
            refreshLabels();
        }

        @Override public boolean isSwapped() { return glView.isSwapLR(); }
        @Override public void toggleSwap()   { btnSwap.performClick(); }

        @Override public String dialValue(Dial d) {
            switch (d) {
                case ASPECT:       return aspectLabel(glView.getAspectOverride());
                case ASPECT_FINE:
                    float a = glView.getAspectOverride();
                    return a > 0f ? String.format(Locale.US, "%.2f : 1", a) : getString(R.string.aspect_auto);
                case DEPTH:        return depthSeek.getProgress() + "%";
                case CONVERGENCE:
                    float c = glView.getConvergence();
                    if (c == 0f) return "0";
                    return String.format(Locale.US, "%+.0f  ", c)
                            + getString(c > 0 ? R.string.conv_behind : R.string.conv_front);
                case SUB_SIZE:     return Math.max(40, subSizeSeek.getProgress()) + "%";
                case SUB_POSITION: return subPosSeek.getProgress() + "%";
                default:           return String.valueOf(subDepthSeek.getProgress());
            }
        }

        @Override public void turn(Dial d, int steps) {
            switch (d) {
                case ASPECT:       cycleAspect(steps); break;
                case ASPECT_FINE:  move(aspectSeek, 2 * steps); break;
                case DEPTH:        move(depthSeek, 10 * steps); break;
                case CONVERGENCE:
                    setConvergence(glView.getConvergence() + 8 * steps, true);
                    syncConvergenceUi();
                    break;
                case SUB_SIZE:     move(subSizeSeek, 10 * steps); break;
                case SUB_POSITION: move(subPosSeek, 2 * steps); break;
                default:           move(subDepthSeek, 4 * steps); break;
            }
            refreshLabels();
        }

        private void move(SeekBar s, int by) { s.setProgress(s.getProgress() + by); }

        @Override public void autoConverge() { PlayerActivity.this.autoConverge(); }

        @Override public String subtitleName() {
            return subtitleName == null ? "" : PlayerActivity.this.subtitleName.getText().toString();
        }
        @Override public void pickSubtitle()   { PlayerActivity.this.pickSubtitle(); }
        @Override public void pickAudioTrack() { PlayerActivity.this.pickAudioTrack(); }

        @Override public boolean isRecentShown() { return Recents.isOn(PlayerActivity.this); }
        @Override public void toggleRecent()     { btnRecent.performClick(); }
        @Override public void deleteFile()       { confirmDeleteCurrentFile(); }
    }

    // -------------------------------------------------------------- 갱신

    private void tick() {
        if (engine == null) return;

        long pos = engine.getPosition();
        long dur = engine.getDuration();

        // 이어보기: 길이가 확정된 뒤에야 이동할 수 있다.
        // 엔진에 따라 seek 가 비율 기반이라 길이를 모르면 무시되기도 한다.
        if (pendingResumeMs > 0 && dur > 0) {
            long target = pendingResumeMs;
            pendingResumeMs = 0;
            if (target < dur - END_MARGIN_MS) {
                engine.seekTo(target);
                lastCueText = null;                    // 자막 다시 계산
                toast(getString(R.string.toast_resume, fmt(target)), Toast.LENGTH_SHORT);
            }
        }

        if (!seeking && dur > 0) {
            seekBar.setMax((int) (dur / 1000));
            seekBar.setProgress((int) (pos / 1000));
            timeText.setText(fmt(pos) + " / " + fmt(dur));
        }
        if (dur > 0) panel.onPosition(pos, dur);

        savePositionPeriodically(pos, dur);

        // 자막.
        //
        // 크기 기준을 뷰가 아니라 "눈 하나" 로 잡는다. 뷰 크기를 쓰면 Lume Pad 2 에서
        // 자막이 눈곱만 하게 나온다 — 그 기기는 화면을 CNSDK 뷰가 차지하고 우리
        // GLSurfaceView 는 1x1 로 깔려 있어서, 글자 18px · 폭 64px 짜리 비트맵이
        // 만들어지고 한 줄에 한두 글자씩 끊긴다 (코랄라인·스파이더맨에서 확인).
        int subW = glView.eyeWidthPx(), subH = glView.eyeHeightPx();
        if (subW <= 0 || subH <= 0) return;      // 아직 표면이 없다. 다음 틱에 다시.

        // 내장 자막을 골랐으면 그건 onEmbeddedCue() 가 이벤트로 그린다.
        // 여기서 같이 돌리면 subtitleTrack==null 인 cue=null 이 lastCueText 를
        // 지워버려 방금 그린 내장 자막이 바로 사라진다.
        if (selectedEmbeddedText != null) return;

        String cue = subtitleTrack == null ? null : subtitleTrack.textAt(pos);
        if (cue == null ? lastCueText != null : !cue.equals(lastCueText)) {
            lastCueText = cue;
            Bitmap bmp = cue == null ? null
                    : SubtitleBitmap.render(cue, subW, subH, subtitleScale);
            if (bmp != null && !subtitleLogged) {
                subtitleLogged = true;
                Log.i(TAG, "자막 기준 상자 " + subW + "x" + subH
                        + " -> 비트맵 " + bmp.getWidth() + "x" + bmp.getHeight()
                        + " (배율 " + subtitleScale + ")");
            }
            glView.setSubtitleBitmap(bmp);
        }
    }

    private static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600;
        long m = (s % 3600) / 60;
        s = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, s)
                     : String.format(Locale.US, "%02d:%02d", m, s);
    }

    @SuppressLint("SetTextI18n")
    /**
     * 화면 비 선택지. 0 = 소스 해상도가 시키는 대로 (기본).
     *
     * 소스 비율 정보가 틀렸거나 (SBS 를 half/full 로 잘못 잡은 경우 등) 위아래 검은 띠가
     * 싫을 때 쓰라고 둔다. 자동 판별이 맞으면 손댈 일이 없다.
     */
    private static final float[] ASPECTS = {
            0f, 16f / 9f, 2.40f, 1.85f, 4f / 3f, Stereo3DView.ASPECT_FILL
    };

    private String aspectLabel(float a) {
        if (a == 0f)                        return getString(R.string.aspect_auto);
        if (a == Stereo3DView.ASPECT_FILL)  return getString(R.string.aspect_fill);
        if (Math.abs(a - 16f / 9f)  < 0.01f) return "16:9";
        if (Math.abs(a - 2.40f)     < 0.01f) return "2.40:1";
        if (Math.abs(a - 1.85f)     < 0.01f) return "1.85:1";
        if (Math.abs(a - 4f / 3f)   < 0.01f) return "4:3";
        return String.format(Locale.US, "%.2f:1", a);
    }

    /** 저장된 화면 비를 패널 UI 에 반영한다. 패널은 저장값을 적용하기 전에 만들어진다. */
    private void syncAspectUi() {
        if (aspectLabel != null) aspectLabel.setText(aspectSliderText());
        if (aspectSeek  != null) aspectSeek.setProgress(aspectSliderInit());
    }

    /** 슬라이더 위치 -> 표시용 문구. 자동이면 소스가 시키는 대로라는 뜻이다. */
    private String aspectSliderText() {
        float a = glView == null ? 0f : glView.getAspectOverride();
        if (a <= 0f) return getString(R.string.lbl_aspect_off);
        return getString(R.string.lbl_aspect_on, a);
    }

    private int aspectSliderInit() {
        float a = glView == null ? 0f : glView.getAspectOverride();
        if (a <= 0f) a = 1.78f;                       // 자동이면 16:9 근처에서 시작
        return Math.max(0, Math.min(200, Math.round(a * 100f) - 100));
    }

    // ---------------------------------------------------------- 수렴 보정

    /** 슬라이더 눈금. 화면 시차 -320 ~ +320 px 을 2px 단위로 훑는다. */
    private static final int CONV_MID   = (int) Stereo3DView.CONVERGENCE_MAX;
    private static final int CONV_STEPS = CONV_MID * 2;

    private String convText() {
        float c = glView == null ? 0f : glView.getConvergence();
        if (c == 0f) return getString(R.string.lbl_conv_off);
        return getString(R.string.lbl_conv_on, c,
                getString(c > 0 ? R.string.conv_behind : R.string.conv_front));
    }

    private int convSliderInit() {
        float c = glView == null ? 0f : glView.getConvergence();
        return Math.max(0, Math.min(CONV_STEPS, Math.round(c) + CONV_MID));
    }

    private void setConvergence(float px, boolean save) {
        glView.setConvergence(px);
        if (save && mediaKey != null && !mediaKey.isEmpty()) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putFloat(KEY_CONV + mediaKey, glView.getConvergence()).apply();
        }
        if (convLabel != null) convLabel.setText(convText());
        refreshLabels();
    }

    /** 저장값을 슬라이더에 반영한다. 사진을 넘길 때마다 값이 바뀐다. */
    private void syncConvergenceUi() {
        if (convLabel != null) convLabel.setText(convText());
        if (convSeek  != null) convSeek.setProgress(convSliderInit());
    }

    /**
     * 지금 그림의 시차를 재서 수렴을 맞춘다.
     *
     * 규칙은 하나다 — <b>가장 앞에 있는 것을 화면 평면에 놓는다</b>. 그러면 장면
     * 전체가 화면 뒤로 들어가 창틀 충돌(화면 가장자리에서 잘리는 물체가 앞으로
     * 튀어나와 보이는 모순)이 사라진다. 거기서 슬라이더를 음수 쪽으로 당기면
     * 원하는 만큼 앞으로 끌어낼 수 있다.
     *
     * 재는 값이 화면 픽셀이라 소스 해상도가 3344 든 5120 이든 결과가 같다.
     */
    private void autoConverge() {
        final SourceFormat f = glView.getSourceFormat();
        if (f == SourceFormat.MONO_2D) {
            toast(R.string.toast_no_parallax_2d, Toast.LENGTH_SHORT);
            return;
        }
        final int eyeW = glView.eyeWidthPx();
        if (eyeW <= 0) {
            toast(R.string.toast_screen_not_ready, Toast.LENGTH_SHORT);
            return;
        }
        toast(R.string.toast_measuring, Toast.LENGTH_SHORT);

        new Thread(new Runnable() {
            @Override public void run() {
                final Bitmap frame = currentFrame();
                final Disparity.Result r = Disparity.measure(frame, f);
                // 사진은 엔진이 들고 있는 원본이라 여기서 버리면 안 된다.
                if (frame != null && !isPhoto && !frame.isRecycled()) frame.recycle();

                ui.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (r == null) {
                            convMeasured = null;
                            toast(R.string.toast_measure_failed, Toast.LENGTH_LONG);
                            refreshLabels();
                            return;
                        }
                        int near = r.nearPx(eyeW), far = r.farPx(eyeW);
                        int mid  = r.medianPx(eyeW);
                        convMeasured = getString(R.string.conv_measured,
                                near, far, mid, r.samples);
                        setConvergence(r.centerOnScreen(eyeW), true);
                        syncConvergenceUi();
                        toast(getString(R.string.conv_applied, convMeasured), Toast.LENGTH_LONG);
                    }
                });
            }
        }, "converge").start();
    }

    /** 시차를 잴 한 장. 사진은 이미 들고 있고, 영상은 지금 지점을 다시 뜯는다. */
    private Bitmap currentFrame() {
        if (isPhoto) {
            return (engine instanceof com.nauty.p3d.engine.PhotoEngine)
                    ? ((com.nauty.p3d.engine.PhotoEngine) engine).frame() : null;
        }
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(this, pendingUri);
            long at = engine == null ? 0 : engine.getPosition();
            return r.getFrameAtTime(at * 1000L,
                    android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        } catch (Throwable t) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    private void dumpFrame(final int ms) {
        new Thread(new Runnable() {
            @Override public void run() {
                android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
                try {
                    r.setDataSource(PlayerActivity.this, pendingUri);
                    Bitmap bmp = r.getFrameAtTime(ms * 1000L,
                            android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (bmp == null) { Log.e(TAG, "프레임을 못 얻었다"); return; }
                    File out = new File(Environment.getExternalStorageDirectory(), "p3d_frame.png");
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                    fos.close();
                    Log.i(TAG, "프레임 저장 " + out + "  " + bmp.getWidth() + "x" + bmp.getHeight());
                } catch (Throwable t) {
                    Log.e(TAG, "프레임 저장 실패", t);
                } finally {
                    try { r.release(); } catch (Exception ignored) { }
                }
            }
        }).start();
    }

    private void cycleAspect(int dir) {
        float cur = glView.getAspectOverride();
        int i = 0;
        for (int k = 0; k < ASPECTS.length; k++) {
            if (ASPECTS[k] == cur) { i = k; break; }
        }
        float next = ASPECTS[(i + dir + ASPECTS.length) % ASPECTS.length];
        glView.setAspectOverride(next);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putFloat(KEY_ASPECT + mediaKey, next).apply();
        syncAspectUi();
        refreshLabels();
    }

    /**
     * 출력 모드를 바꾼다. 패널에도 알려야 한다.
     *
     * ProMa 는 우리가 화면까지 그리니 뷰 안에서 끝나지만, Lume Pad 2 는 위빙을
     * CNSDK 가 하므로 우리가 인터레이스를 건너뛸 수단이 없다. 대신 두 눈에 같은
     * 그림을 넣어 평면으로 만들고(Stereo3DView), 백라이트도 2D 로 되돌린다.
     */
    private void applyOutput(Stereo3DView.Output o) {
        glView.setOutput(o);
        if (panel != null) panel.setThreeD(o != Stereo3DView.Output.TWO_D);
    }

    private void refreshLabels() {
        btnPlay.setText(engine != null && engine.isPlaying() ? "❚❚" : "▶");

        // 사진에는 시간축이 없다. 재생/탐색 자리에 몇 번째 장인지를 대신 보여준다.
        if (isPhoto) {
            btnPlay.setVisibility(View.GONE);
            seekBar.setVisibility(View.GONE);
            // 다른 앱이 인텐트로 넘겨준 사진은 목록에 없을 수 있다 (photoIndex < 0).
            int n = photos == null ? 0 : photos.size();
            timeText.setText(n == 0 || photoIndex < 0
                    ? getString(R.string.photo_label) : (photoIndex + 1) + " / " + n);
        }

        if (btnSource == null || btnSwap == null) return;   // 패널 구성 전이면 건너뛴다
        panel.onPlayerChanged();

        String fmt = glView.getSourceFormat().label(this);
        btnSource.setText(getString(R.string.btn_source, fmt));

        String out;
        switch (glView.getOutput()) {
            case THREE_D: out = getString(R.string.out_3d);  break;
            case TWO_D:   out = getString(R.string.out_2d);  break;
            default:      out = getString(R.string.out_sbs); break;
        }
        btnOutput.setText(getString(R.string.btn_output, out));
        btnSwap.setText(glView.isSwapLR() ? R.string.btn_swap_on : R.string.btn_swap_off);
        if (btnAspect != null) {
            btnAspect.setText(getString(R.string.btn_aspect,
                    aspectLabel(glView.getAspectOverride())));
        }
        String engineName = getString(currentKind().labelRes);
        updateSubtitleName();

        // 지금 소스 포맷이 어디서 왔는지 보여준다. 수동으로 잘못 고른 상태를 알아채야 하기 때문.
        String how = getString(manualChoice ? R.string.status_manual
                : (detected ? R.string.status_auto : R.string.status_detecting));

        statusText.setText(getString(R.string.status_line,
                engineName, fmt, out, how,
                glView.getDepth(), glView.getConvergence(),
                convMeasured == null ? "" : "\n" + convMeasured));
    }

    /** 이 파일에 저장된 소스 선택을 지우고 픽셀 판별을 다시 돌린다. */
    private void redetect() {
        if (mediaKey != null && !mediaKey.isEmpty()) {
            getSharedPreferences(PREFS, MODE_PRIVATE)
                    .edit().remove(KEY_FORMAT + mediaKey).apply();
        }
        manualChoice = false;
        detected = false;
        toast(R.string.toast_redetect, Toast.LENGTH_SHORT);
        startStereoDetection();
        refreshLabels();
    }

    /**
     * 프레임을 뜯어 스테레오 배치를 판별한다. 파일이 크면 몇 초 걸리므로 백그라운드로 돌린다.
     * 사용자가 그 사이 직접 골랐으면 결과를 버린다.
     */
    private void startStereoDetection() {
        final Uri uri = pendingUri;
        new Thread(new Runnable() {
            @Override public void run() {
                final SourceFormat f = StereoDetect.detect(PlayerActivity.this, uri);
                if (f == null) {
                    // 판별 실패(스트림 등). 임시 추측은 그대로 두되, 그 사실을 패널에 알린다.
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (isFinishing() || manualChoice || detected || panel == null) return;
                            panel.onSourceUndetected(
                                    glView.getSourceFormat() == SourceFormat.MONO_2D);
                        }
                    });
                    return;
                }
                ui.post(new Runnable() {
                    @Override public void run() {
                        // 그 사이 사용자가 직접 골랐으면 그쪽이 우선.
                        // 파일명으로 임시 적용한 값은 여기서 덮어쓴다 (이름은 틀릴 수 있다).
                        if (isFinishing() || manualChoice) return;
                        detected = true;
                        SourceFormat before = glView.getSourceFormat();
                        glView.setSourceFormat(f);   // 자동 판별이므로 저장은 하지 않는다
                        if (panel != null) panel.setMonoSource(f == SourceFormat.MONO_2D);
                        refreshLabels();
                        if (f != before) {
                            toast(getString(R.string.toast_detected, f.label(PlayerActivity.this)), Toast.LENGTH_SHORT);
                        }
                    }
                });
            }
        }, "stereo-detect").start();
    }

    private void applySourceFormat(SourceFormat f) {
        // 패널에 따라 2D 는 출력 경로가 다르다 (Lume Pad 2 는 Leia 변환기를 끼운다).
        if (panel != null) panel.setMonoSource(f == SourceFormat.MONO_2D);
        glView.setSourceFormat(f);
        if (manualChoice && mediaKey != null && !mediaKey.isEmpty()) {
            getSharedPreferences(PREFS, MODE_PRIVATE)
                    .edit().putString(KEY_FORMAT + mediaKey, f.name()).apply();
        }
    }

    private SourceFormat loadSavedFormat(String key) {
        if (key == null || key.isEmpty()) return null;
        String v = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_FORMAT + key, null);
        if (v == null) return null;
        try {
            return SourceFormat.valueOf(v);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * 네비게이션 바가 차지하는 높이.
     *
     * hideSystemUi() 가 LAYOUT_HIDE_NAVIGATION 을 걸어서 레이아웃이 화면 끝(1600px)까지
     * 뻗는다 — 자막 이음매를 없애려면 GL 표면이 패널 전체를 덮어야 하기 때문이다.
     * 그런데 그 상태에서 네비게이션 바가 다시 올라오면 화면 맨 아래에 있는 재생바가
     * 그 밑에 깔려 보이지도, 눌리지도 않는다. 그래서 재생바만 이만큼 띄워둔다.
     */
    private int navBarHeight() {
        int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    /**
     * 몰입 모드는 포커스를 잃으면 풀린다 (다이얼로그, 알림 내리기, 앱 전환 등).
     * 그대로 두면 네비게이션 바가 올라온 채로 남는다. 돌아올 때마다 다시 건다.
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    // -------------------------------------------------------------- 엔진

    /**
     * 소스 가로 해상도. 컨테이너 헤더만 읽으므로 프레임 디코딩보다 훨씬 싸다.
     * 네트워크 URL 에서는 시간이 걸릴 수 있어 로컬 스킴에서만 본다.
     */
    private int[] probeVideoSize(Uri uri) {
        String s = uri.getScheme();
        if (s != null && !"content".equals(s) && !"file".equals(s)) return null;
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            r.setDataSource(this, uri);
            int w = metaInt(r, android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            int h = metaInt(r, android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            return (w > 0 && h > 0) ? new int[]{w, h} : null;
        } catch (Throwable t) {
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    private static int metaInt(android.media.MediaMetadataRetriever r, int key) {
        try {
            String v = r.extractMetadata(key);
            return v == null ? 0 : Integer.parseInt(v.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** 지금 무엇으로 재생 중인가. 영상은 ExoPlayer 하나뿐이고 사진은 PhotoEngine 이다. */
    private VideoEngine.Kind currentKind() {
        return engine != null ? engine.kind() : VideoEngine.Kind.EXO;
    }

    @Override
    public void onSurfaceReady(Surface surface, SurfaceTexture surfaceTexture) {
        videoSurface        = surface;
        videoSurfaceTexture = surfaceTexture;
        surfaceReady = true;
        // 패널이 3D 를 낼 준비가 될 때까지 재생을 미룬다.
        // (PanelBackend.whenReady 주석 참고 — ProMa 는 즉시 실행된다)
        if (panel != null) {
            panel.whenReady(new Runnable() {
                @Override public void run() {
                    panelReady = true;
                    maybeStartPlayback();
                }
            });
        } else {
            panelReady = true;
            maybeStartPlayback();
        }
    }

    private void startPlayback() {
        if (videoSurface == null || pendingUri == null || engine != null) return;

        // 디버그: --ei conv N 이면 수렴 보정을 N px 로 고정한다 (슬라이더와 같은 눈금).
        // 보정이 실제로 걸리는지는 값을 손으로 고정해서 재봐야 확인이 된다.
        int convPx = getIntent().getIntExtra("conv", Integer.MIN_VALUE);
        if (convPx != Integer.MIN_VALUE) setConvergence(convPx, false);

        // 사진은 디코딩할 것도, 고를 엔진도 없다. 한 장을 정지 프레임으로 흘려보내면
        // 그 아래 3D 경로는 영상과 완전히 같다 (PhotoEngine 주석 참고).
        if (isPhoto) {
            engine = new com.nauty.p3d.engine.PhotoEngine();
            engine.open(this, pendingUri, videoSurface, videoSurfaceTexture, this);
            ui.removeCallbacks(ticker);
            ui.post(ticker);
            refreshLabels();
            // 디버그: --ez autoconv true 면 뜨자마자 수렴을 재서 맞춘다.
            // 버튼을 눌러줄 사람 없이 로그로 확인할 수 있어야 한다.
            if (getIntent().getBooleanExtra("autoconv", false)) {
                ui.postDelayed(new Runnable() {
                    @Override public void run() { autoConverge(); }
                }, 800);
            }
            return;
        }

        // 컨테이너 헤더에서 소스 크기를 미리 읽어 둔다.
        //
        // 크기 통지가 아예 오지 않는 소스가 있는데, 그러면 크기를 모른 채 기본값
        // 16:9 로 배치돼 화면이 눌린다. 미리 알아낸 값으로 먼저 맞춰 둔다.
        int[] size = probeVideoSize(pendingUri);
        if (size != null) {
            Log.i(TAG, "소스 " + size[0] + "x" + size[1]);
            onVideoSize(size[0], size[1]);
        }

        engine = new ExoEngine();
        try {
            engine.open(this, pendingUri, videoSurface, videoSurfaceTexture, this);
            engine.play();
        } catch (Throwable t) {
            Log.e(TAG, "재생 시작 실패", t);
            toast(getString(R.string.play_error, String.valueOf(t.getMessage())), Toast.LENGTH_LONG);
        }
        // 이어보기 예약. 실제 이동은 길이가 확정된 뒤 tick() 에서 한다.
        pendingResumeMs = loadResumeMs();

        ui.removeCallbacks(ticker);
        ui.post(ticker);
        refreshLabels();

        // 디버그: --ei depth N 이면 2D→3D 시차 강도를 N% 로 시작한다 (슬라이더와 같은 단위).
        // 시어 램프를 측정하려면 값을 손으로 맞추지 않고 고정할 수 있어야 한다.
        // 디버그: --ei dumpframe <ms> 면 그 지점의 원본 프레임을 PNG 로 저장한다.
        // 깊이 추정 실험처럼 화면 처리(레터박스/위빙)를 거치지 않은 소스가 필요할 때 쓴다.
        int dumpMs = getIntent().getIntExtra("dumpframe", -1);
        if (dumpMs >= 0) dumpFrame(dumpMs);

        float aspectX = getIntent().getFloatExtra("aspect", Float.NaN);
        if (!Float.isNaN(aspectX)) glView.setAspectOverride(aspectX);

        int depthPct = getIntent().getIntExtra("depth", -1);
        if (depthPct >= 0) glView.setDepth(depthPct / 100f);

        // 디버그: --es output THREE_D|TWO_D|SBS_DEBUG.
        // SBS_DEBUG 는 인터레이스 전 FBO 를 좌우로 그대로 보여준다. 두 눈이 분리돼 나오므로
        // 눈별 시어량을 따로 잴 수 있다 — 인터레이스된 화면으로는 크로스토크 때문에 못 잰다.
        String outMode = getIntent().getStringExtra("output");
        if (outMode != null) {
            try {
                applyOutput(Stereo3DView.Output.valueOf(outMode.toUpperCase(Locale.US)));
            } catch (IllegalArgumentException ignored) { }
        }

        // 디버그: --ei freezems N 이면 그 지점으로 이동해 정지시킨다.
        // 마스크 반응을 측정하려면 매 캡처가 같은 프레임이어야 하기 때문.
        final int freezeMs = getIntent().getIntExtra("freezems", 0);
        if (freezeMs > 0) {
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    if (engine == null) return;
                    engine.seekTo(freezeMs);
                    ui.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (engine != null) engine.pause();
                            android.util.Log.i("P3D", "디버그 정지: " + freezeMs + "ms");
                        }
                    }, 1500);
                }
            }, 2500);
        }
    }

    // --------------------------------------------------- VideoEngine.Listener

    @Override
    public void onVideoHdr(final int mode) {
        ui.post(new Runnable() {
            @Override public void run() { glView.setHdrMode(mode); }
        });
    }

    @Override
    public void onVideoSize(final int width, final int height) {
        ui.post(new Runnable() {
            @Override public void run() {
                glView.setVideoSize(width, height);
                SourceFormat byAspect = SourceFormat.fromAspect(width, height);
                if (!manualChoice && byAspect != null) {
                    if (!detected) {
                        applySourceFormat(byAspect);
                    } else {
                        // 픽셀 판별은 배치(SBS/TB/2D)만 정하게 하고, half 냐 full 이냐는
                        // 디코더가 실제로 알려준 해상도가 정하게 한다. 판별용 썸네일은
                        // 축소돼 올 수 있어서 (3840x1080 이 1920x1080 으로) full 을
                        // half 로 잘못 잡는다. 눌린 화면으로 보이는 원인이었다.
                        SourceFormat cur = glView.getSourceFormat();
                        if (byAspect == SourceFormat.SBS_FULL && cur == SourceFormat.SBS_HALF) {
                            applySourceFormat(SourceFormat.SBS_FULL);
                        } else if (byAspect == SourceFormat.TB_FULL && cur == SourceFormat.TB_HALF) {
                            applySourceFormat(SourceFormat.TB_FULL);
                        }
                    }
                }
                refreshLabels();
                // 트랙 목록이 다 잡힌 뒤에 본다. 외부 자막 찾기(USB·SMB)가 아직 진행 중이면
                // 그쪽이 끝날 시간을 조금 준다.
                ui.postDelayed(new Runnable() {
                    @Override public void run() { autoSelectEmbeddedSubtitle(); }
                }, 1500);
            }
        });
    }

    @Override
    public void onAudioUnsupported() {
        ui.post(new Runnable() {
            @Override public void run() {
                // 다른 엔진으로 바꿔도 안 된다. 이 기기는 DTS 를 디코딩은 해도
                // 오디오 출력단에서 막혀서 결국 무음이다. 헛된 안내를 하지 않는다.
                toast(R.string.audio_unsupported, Toast.LENGTH_LONG);
            }
        });
    }

    @Override
    public void onError(final String message) {
        ui.post(new Runnable() {
            @Override public void run() {
                toast(getString(R.string.play_error, message), Toast.LENGTH_LONG);
            }
        });
    }

    /**
     * 내장 자막 트랙을 골랐을 때만 온다 (ExoEngine.open() 에서 텍스트 트랙을
     * 기본으로 꺼 두었으므로). 외부 자막과 같은 비트맵 경로(SubtitleBitmap ->
     * 좌/우 눈)를 그대로 타야 위빙 후에도 두 눈이 같은 글자를 본다.
     */
    @Override
    public void onEmbeddedCue(final String text) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (selectedEmbeddedText == null) return;   // 그 사이 꺼졌으면 무시
                if (text == null ? lastCueText != null : !text.equals(lastCueText)) {
                    lastCueText = text;
                    int subW = glView.eyeWidthPx(), subH = glView.eyeHeightPx();
                    Bitmap bmp = (text == null || subW <= 0 || subH <= 0) ? null
                            : SubtitleBitmap.render(text, subW, subH, subtitleScale);
                    glView.setSubtitleBitmap(bmp);
                }
            }
        });
    }

    // ------------------------------------------------------------ lifecycle

    @Override
    public void onBackPressed() {
        if (settingsPanel != null && settingsPanel.getVisibility() == View.VISIBLE) {
            settingsPanel.setVisibility(View.GONE);
            return;
        }
        backToList();
    }

    /** onPause 에서 멈추지 않고 넘어갔다 — 멈출 일은 onStop 이 맡는다 (PanelBackend.playsWhilePaused). */
    private boolean playingWhilePaused = false;

    @Override
    protected void onPause() {
        super.onPause();
        savePositionNow();
        if (panel != null && panel.playsWhilePaused()) {
            // 그림이 다른 창에 나오는 패널: 초점만 잃은 것이고 화면은 계속 보인다.
            playingWhilePaused = true;
            return;
        }
        pausePlayback();
    }

    private void pausePlayback() {
        if (engine != null) engine.pause();
        if (panel != null) panel.onPause();
        glView.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (playingWhilePaused) {
            playingWhilePaused = false;
            savePositionNow();
            pausePlayback();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        playingWhilePaused = false;
        hideSystemUi();
        glView.onResume();
        if (panel != null) panel.onResume();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(ticker);
        savePositionNow();
        if (engine != null) { engine.release(); engine = null; }
        if (panel != null) panel.onDestroy();
    }

    private abstract static class SimpleSeek implements SeekBar.OnSeekBarChangeListener {
        @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {}
        @Override public void onStartTrackingTouch(SeekBar s) {}
        @Override public void onStopTrackingTouch(SeekBar s) {}
    }
}
