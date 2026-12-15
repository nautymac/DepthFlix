package com.nauty.p3d;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.nauty.p3d.net.Dlna;
import com.nauty.p3d.net.SmbBrowser;
import com.nauty.p3d.net.SmbCredentials;
import com.nauty.p3d.net.SmbDiscovery;
import com.nauty.p3d.net.SmbUri;
import com.nauty.p3d.net.Ssdp;
import com.nauty.p3d.net.YouTube;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 목록 화면. 폴더 -> 파일 두 단계다.
 *
 * 한 줄로 늘어놓던 것을 폴더로 나눈 이유는 단순하다. 사진이 1883장이고 연도 폴더로
 * 정리돼 있는데 평평한 목록으로는 찾을 수가 없었다. 영상도 같은 방식으로 묶는다.
 */
public class MainActivity extends Activity {

    private static final int REQ_PERM = 1;
    private static final int REQ_USB = 2;

    // ---- USB 드라이브 (UsbLibrary) ----
    /** USB 를 둘러보는 중인가. 그동안 목록은 USB 의 폴더·파일이다. */
    private boolean usbMode = false;
    private Uri usbTree;
    /** 들어온 폴더들: {문서 ID, 이름}. 맨 앞이 고른 폴더(뿌리). */
    private final List<String[]> usbPath = new ArrayList<>();
    private List<UsbLibrary.Entry> usbEntries = new ArrayList<>();
    /** 늦게 끝난 목록 읽기가 그 사이 옮겨 간 화면을 덮어쓰지 않게. */
    private int usbLoadSeq = 0;
    /** 마지막으로 보여준 USB 폴더. 다른 폴더로 옮겼을 때만 맨 위로 보낸다. */
    private String usbShownDoc;

    private final List<String> titles = new ArrayList<>();
    private final List<Uri>    uris   = new ArrayList<>();
    private List<MediaLibrary.Folder> folders = new ArrayList<>();

    private AbsListView list;
    private TextView empty, crumb;
    private Button   btnMode;

    /** 영상 목록이냐 사진 목록이냐. 목록만 갈릴 뿐 여는 화면은 같다. */
    private MediaLibrary.Kind kind = MediaLibrary.Kind.VIDEO;

    /** null 이면 폴더 목록, 아니면 그 폴더의 파일 목록. */
    private String openFolder = null;

    /**
     * 어댑터는 한 번만 만들고 내용만 갈아 끼운다.
     *
     * setAdapter 로 새 어댑터를 줄 때마다 ListView 는 스크롤을 맨 위로 되돌린다.
     * 플레이어에서 뒤로 나올 때마다 onResume -> reload 가 도는데, 그때마다 사진
     * 800장짜리 목록이 처음으로 튀어서 보던 자리를 다시 찾아 내려가야 했다. 같은
     * 어댑터의 데이터만 바꾸면 ListView 가 보던 위치를 그대로 지킨다 — 따로
     * 스크롤을 옮길 필요가 없다. 다른 폴더나 다른 종류로 옮겨 갈 때만 맨 위로 보낸다
     * ({@link #reload()} 의 sameView).
     */
    private ArrayAdapter<String> adapter;
    private boolean shownOnce = false;
    private MediaLibrary.Kind shownKind;
    private String shownFolder;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        if (getResources().getBoolean(R.bool.headset_ui)) buildHeadsetUi();
        else buildTabletUi();

        if (!hasStoragePermission()) {
            requestPermissions(storagePermissions(), REQ_PERM);
        } else {
            reload();
        }

        handleShareIntent(getIntent());
    }

    private void buildTabletUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        btnMode = addButton(row, getString(R.string.mode_photos), new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (usbMode) {
                    // USB 에서 나와 기기 목록으로 돌아간다. 종류는 그대로.
                    usbMode = false;
                } else {
                    kind = (kind == MediaLibrary.Kind.VIDEO)
                            ? MediaLibrary.Kind.IMAGE : MediaLibrary.Kind.VIDEO;
                }
                openFolder = null;
                reload();
            }
        });
        addButton(row, getString(R.string.open_url), new View.OnClickListener() {
            @Override public void onClick(View v) { chooseNetworkSource(); }
        });
        // USB 드라이브 해제. 이 기기들에서는 USB 의 영상이 기기 목록에 이미 나오므로
        // (미디어 색인이 USB 도 읽는다) 따로 둘러볼 필요가 없다 — 누르면 바로 해제 화면이다.
        // 길게 누르면 USB 안을 DepthFlix 안에서 폴더째 둘러본다. 둘러보는 중에 다시 누르면
        // 둘러보기를 끝내고 해제한다.
        Button usb = addButton(row, getString(R.string.usb), new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (usbMode) {
                    if (android.os.SystemClock.elapsedRealtime() - usbEnteredAt > USB_AGAIN_MS) {
                        releaseUsb();
                    }
                    return;
                }
                String volume = UsbLibrary.mountedVolume(MainActivity.this);
                if (volume == null) {
                    toastLong(R.string.usb_not_attached);
                    showUsbButton();
                } else {
                    openReleaseScreen(UsbLibrary.volumeTree(volume));
                }
            }
        });
        usbButton = usb;
        usb.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { openUsb(usbMode); return true; }
        });
        ((LinearLayout.LayoutParams) usb.getLayoutParams()).weight = 0.8f;
        root.addView(row);

        crumb = new TextView(this);
        crumb.setTextColor(Color.parseColor("#00D8FF"));
        crumb.setTextSize(13f);
        crumb.setPadding(0, dp(8), 0, dp(4));
        root.addView(crumb);

        // 이어보기: 마지막으로 본 것 한 줄 (Recents).
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        recentBox.setVisibility(View.GONE);
        root.addView(recentBox);

        empty = new TextView(this);
        empty.setTextColor(Color.GRAY);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, 48, 0, 48);
        empty.setText(R.string.searching);
        root.addView(empty);

        list = new ListView(this);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (usbMode) {
                    onUsbItem(pos);
                    return;
                }
                if (openFolder == null) {
                    if (pos >= 0 && pos < folders.size()) {
                        openFolder = folders.get(pos).path;
                        reload();
                    }
                } else if (pos >= 0 && pos < uris.size()) {
                    open(uris.get(pos), titles.get(pos));
                }
            }
        });
        // 자주 여는 폴더는 위로 고정한다. 길게 눌러 켜고 끈다.
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                if (usbMode || openFolder != null || pos < 0 || pos >= folders.size()) return false;
                String path = folders.get(pos).path;
                boolean on = MediaLibrary.toggleFavorite(MainActivity.this, path);
                Toast.makeText(MainActivity.this,
                        getString(on ? R.string.folder_pinned : R.string.folder_unpinned,
                                MediaLibrary.shortPath(MainActivity.this, path)),
                        Toast.LENGTH_SHORT).show();
                reload();
                return true;
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    // ---------------------------------------------------------- 헤드셋용 화면

    private static final String KEY_CARDS = "list_cards";

    /** 헤드셋용 목록. 태블릿 화면이면 null — 그때는 아래 것들도 전부 쓰이지 않는다. */
    private LibraryGrid grid;
    private final List<LibraryGrid.Row> rows = new ArrayList<>();
    private TextView tabVideos, tabPhotos, tabUsb, backButton, viewCards, viewSimple;

    /**
     * 시선과 꼬집기로 쓰는 화면. 하는 일은 태블릿 화면과 같고, 거기서 길게 눌러야 하던 것
     * (폴더 고정, USB 둘러보기, 이어보기 지우기)과 뒤로 가기가 여기서는 보이는 버튼이다 —
     * 헤드셋에는 안드로이드의 뒤로 버튼이 없다.
     */
    private void buildHeadsetUi() {
        int gap = dp(12);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF1D1E20);
        root.setPadding(dp(28), dp(24), dp(28), dp(12));

        LinearLayout tabs = headsetRow();
        tabVideos = addPill(tabs, R.string.lib_videos, v -> showKind(MediaLibrary.Kind.VIDEO));
        tabPhotos = addPill(tabs, R.string.lib_photos, v -> showKind(MediaLibrary.Kind.IMAGE));
        tabUsb = addPill(tabs, R.string.lib_usb, v -> { if (!usbMode) openUsb(false); });
        addPill(tabs, R.string.lib_open_url, v -> chooseNetworkSource());
        tabs.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        viewSimple = addPill(tabs, R.string.lib_simple, v -> setCards(false));
        viewCards = addPill(tabs, R.string.lib_cards, v -> setCards(true));
        root.addView(tabs);

        LinearLayout where = headsetRow();
        backButton = addPill(where, R.string.lib_back, v -> onBackPressed());
        crumb = new TextView(this);
        crumb.setTextColor(Color.WHITE);
        crumb.setTextSize(20f);
        crumb.setSingleLine(true);
        crumb.setEllipsize(android.text.TextUtils.TruncateAt.START);
        crumb.setPadding(dp(8), 0, dp(8), 0);
        where.addView(crumb, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        usbButton = addPill(where, R.string.usb, v -> {
            if (usbMode) { releaseUsb(); return; }
            String volume = UsbLibrary.mountedVolume(MainActivity.this);
            if (volume != null) openReleaseScreen(UsbLibrary.volumeTree(volume));
            else toastLong(R.string.usb_not_attached);
        });
        where.setMinimumHeight(dp(56));
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wp.topMargin = gap;
        wp.bottomMargin = gap;
        root.addView(where, wp);

        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        recentBox.setVisibility(View.GONE);
        root.addView(recentBox);

        empty = new TextView(this);
        empty.setTextColor(0xFFB5B8BD);
        empty.setTextSize(18f);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, dp(48), 0, dp(48));
        empty.setText(R.string.searching);
        root.addView(empty);

        grid = new LibraryGrid(this, new LibraryGrid.Listener() {
            @Override public void onOpen(int position) { openItem(position); }
            @Override public void onPin(int position)  { togglePin(position); }
        });
        grid.setPadding(0, dp(4), 0, dp(16));
        list = grid;
        root.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        setCards(getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_CARDS, false));
    }

    private LinearLayout headsetRow() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private TextView addPill(LinearLayout row, int text, View.OnClickListener click) {
        TextView t = LibraryGrid.pill(this, getString(text), click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(10);
        row.addView(t, lp);
        return t;
    }

    private void setCards(boolean on) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_CARDS, on).apply();
        LibraryGrid.select(viewCards, on);
        LibraryGrid.select(viewSimple, !on);
        grid.setCards(on);
    }

    private void showKind(MediaLibrary.Kind k) {
        usbMode = false;
        kind = k;
        openFolder = null;
        reload();
    }

    /** 화면 위쪽 버튼들을 지금 보는 것에 맞춘다. */
    private void updateHeadsetBar() {
        if (grid == null) return;
        LibraryGrid.select(tabVideos, !usbMode && kind == MediaLibrary.Kind.VIDEO);
        LibraryGrid.select(tabPhotos, !usbMode && kind == MediaLibrary.Kind.IMAGE);
        LibraryGrid.select(tabUsb, usbMode);
        // 폴더가 하나뿐이면 바로 그 안을 보여주므로 돌아갈 곳이 없다.
        boolean inside = usbMode || (openFolder != null && folders.size() != 1);
        backButton.setVisibility(inside ? View.VISIBLE : View.GONE);
    }

    private void openItem(int pos) {
        if (usbMode) {
            onUsbItem(pos);
        } else if (openFolder == null) {
            if (pos < 0 || pos >= folders.size()) return;
            openFolder = folders.get(pos).path;
            reload();
        } else if (pos >= 0 && pos < uris.size()) {
            open(uris.get(pos), titles.get(pos));
        }
    }

    private void togglePin(int pos) {
        if (usbMode || openFolder != null || pos < 0 || pos >= folders.size()) return;
        MediaLibrary.toggleFavorite(this, folders.get(pos).path);
        reload();
    }

    private LibraryGrid.Row fileRow(String name, String detail, Uri image, boolean photo) {
        LibraryGrid.Row r = new LibraryGrid.Row();
        r.title = name;
        r.image = image;
        r.photo = photo;
        r.format = SourceFormat.fromName(name);
        String kindOf = photo || r.format == null ? "" : r.format.label(this);
        r.detail = kindOf.isEmpty() ? detail : detail.isEmpty() ? kindOf : kindOf + "  ·  " + detail;
        return r;
    }

    /**
     * play 배포판(targetSdk 35)은 READ_EXTERNAL_STORAGE 가 아무 뜻이 없고 미디어 종류별
     * 권한을 받아야 MediaStore 가 남의 파일을 보여준다. github 판(targetSdk 28)은 예전대로.
     */
    private static String[] storagePermissions() {
        if (BuildConfig.PLAY && Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_VIDEO,
                                Manifest.permission.READ_MEDIA_IMAGES};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT < 23) return true;
        for (String p : storagePermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    /**
     * 유튜브에서 "공유" -> 이 앱을 고르면 온다(매니페스트의 SEND 인텐트 필터 참고).
     * singleTask 라서 이미 떠 있을 때는 onNewIntent() 로 온다.
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    private void handleShareIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text == null) return;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("https?://\\S+").matcher(text);
        if (!m.find()) return;
        String url = m.group();
        if (YouTube.isYoutubeUrl(url)) {
            boolean wantSubtitle = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getBoolean(KEY_YT_WANT_SUBTITLE, true);
            openYoutube(url, wantSubtitle);
        } else {
            // 유튜브가 아닌 일반 영상/스트림 URL 도 공유로 받아 바로 재생한다 —
            // "Open URL" 버튼의 비-유튜브 경로(open())와 같다. 재생 못 하는 주소면
            // PlayerActivity 가 알아서 오류 처리한다. 2D→3D 변환은 소스와 무관하게
            // 재생 쪽에서 동일하게 적용되므로 여기서 따로 손댈 것이 없다.
            open(Uri.parse(url), url);
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] r) {
        if (req == REQ_PERM) reload();
    }

    /** 폴더 목록에서 뒤로 = 앱 종료, 파일 목록에서 뒤로 = 폴더 목록. */
    @Override
    public void onBackPressed() {
        if (usbMode) {
            // 한 단계 위로. 고른 폴더(뿌리)에서 더 나가면 기기 목록으로 돌아간다.
            if (usbPath.size() > 1) {
                usbPath.remove(usbPath.size() - 1);
            } else {
                usbMode = false;
            }
            reload();
            return;
        }
        if (openFolder != null) {
            openFolder = null;
            reload();
            return;
        }
        super.onBackPressed();
    }

    /**
     * 돌아올 때마다 다시 읽는다. 다른 앱으로 영상을 받아온 직후에도 목록에 나와야 한다.
     */
    /** USB 를 꽂거나 빼면 버튼 둘째 줄과 목록을 바로 고친다. */
    private final android.content.BroadcastReceiver mediaWatch = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            if (hasStoragePermission()) reload();
            else showUsbButton();
        }
    };

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(mediaWatch);
        } catch (Exception ignored) { }
    }

    @Override
    protected void onResume() {
        super.onResume();
        android.content.IntentFilter media = new android.content.IntentFilter();
        media.addAction(Intent.ACTION_MEDIA_MOUNTED);
        media.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        media.addAction(Intent.ACTION_MEDIA_EJECT);
        media.addAction(Intent.ACTION_MEDIA_REMOVED);
        media.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
        media.addDataScheme("file");
        registerReceiver(mediaWatch, media);
        checkUsbReleased();
        if (!hasStoragePermission()) return;
        reload();
        // 스코프드 스토리지(play)에서는 저장소를 직접 훑을 수 없다 — MediaStore 가 색인한
        // 파일만 보인다. 색인은 Android 의 미디어 스캐너가 한다.
        if (!BuildConfig.PLAY) scanUnindexed();
    }

    private void reload() {
        boolean photo = (kind == MediaLibrary.Kind.IMAGE);
        showUsbButton();
        showRecent(photo);
        if (usbMode) {
            // USB 에서는 이 버튼이 "기기 목록으로" 다.
            if (btnMode != null) btnMode.setText(photo ? R.string.mode_photos : R.string.mode_videos);
            updateHeadsetBar();
            loadUsb();
            return;
        }
        if (btnMode != null) btnMode.setText(photo ? R.string.mode_videos : R.string.mode_photos);

        if (openFolder == null) loadFolders(photo);
        else                    loadFiles(photo);
        updateHeadsetBar();
    }

    /**
     * 직전에 보여준 것과 같은 화면인가 (같은 종류, 같은 폴더 — 폴더 목록끼리도 같은
     * 화면이다). 같으면 스크롤을 건드리지 않고, 다르면 맨 위로 보낸다.
     * loadFolders 가 폴더 하나뿐일 때 openFolder 를 바꾼 뒤 loadFiles 를 부르므로,
     * reload() 시점이 아니라 show() 시점의 openFolder 로 판단해야 한다.
     */
    private boolean sameView() {
        return shownOnce && shownKind == kind
                && (openFolder == null ? shownFolder == null : openFolder.equals(shownFolder));
    }

    private void loadFolders(boolean photo) {
        folders = MediaLibrary.folders(this, kind);
        titles.clear();
        uris.clear();

        // 폴더가 하나뿐이면 한 단계를 아낄 이유가 있다. 눌러 들어갈 곳이 하나뿐이다.
        if (folders.size() == 1) {
            openFolder = folders.get(0).path;
            loadFiles(photo);
            return;
        }

        if (grid != null) crumb.setText(photo ? R.string.lib_photo_folders : R.string.lib_video_folders);
        else crumb.setText(photo ? R.string.crumb_photo_folders : R.string.crumb_video_folders);
        List<String> display = new ArrayList<>();
        rows.clear();
        for (MediaLibrary.Folder f : folders) {
            display.add(f.display(this));
            LibraryGrid.Row r = new LibraryGrid.Row();
            r.title = MediaLibrary.shortPath(this, f.path);
            r.detail = getString(R.string.lib_count, f.count);
            r.folder = true;
            r.photo = photo;
            r.pinned = f.favorite;
            r.coverOf = f.path;
            rows.add(r);
        }
        show(display, getString(photo ? R.string.empty_photos : R.string.empty_videos));
    }

    private void loadFiles(boolean photo) {
        titles.clear();
        uris.clear();
        List<MediaLibrary.Item> items = MediaLibrary.list(this, kind, openFolder);
        List<String> display = new ArrayList<>();
        rows.clear();
        for (MediaLibrary.Item it : items) {
            rows.add(fileRow(it.name, photo ? "" : Recents.progress(this, Recents.fileKey(it.path), it.name),
                    it.uri, photo));
            titles.add(it.name);
            uris.add(it.uri);
            // 영상은 이름으로 3D 를 추측해 같이 보여준다. 사진은 그럴 필요가 없다 —
            // 원본 해상도를 정확히 읽을 수 있어서 뷰어가 열면서 바로 판별한다.
            SourceFormat f = photo ? null : SourceFormat.fromName(it.name);
            String line = f == null ? it.name : it.name + "   [" + f.label(this) + "]";
            display.add(photo ? line : withProgress(line, Recents.fileKey(it.path), it.name));
        }
        crumb.setText(getString(grid != null ? R.string.lib_in_folder : R.string.crumb_in_folder,
                MediaLibrary.shortPath(this, openFolder), items.size()));
        show(display, getString(R.string.empty_folder));
        if (focusRecent != null) {
            List<String> keys = new ArrayList<>();
            for (MediaLibrary.Item it : items) keys.add(Recents.fileKey(it.path));
            focusOn(keys);
        }
    }

    /**
     * MediaStore 가 모르는 영상·사진 파일을 찾아 미디어 스캐너에 넘긴다.
     *
     * 목록은 MediaStore 를 조회해서 만드는데, 파일을 만든 앱이 스캔을 요청하지 않으면
     * 그 파일은 색인되지 않아 목록에 나오지 않는다. 실제로 Download/Seal/ 의 두 mkv 중
     * 하나만 색인돼 있었다 — 받아온 영상이 안 보이던 이유가 이것이다. adb 로 밀어 넣은
     * 스크린샷 폴더도 같은 이유로 통째로 안 보일 수 있다.
     *
     * 색인만 시켜주면 그 뒤로는 평소 경로(content://)로 열리므로, 자막 탐색이나
     * 이어보기 키 같은 나머지 동작은 손댈 필요가 없다.
     */
    private void scanUnindexed() {
        new Thread(new Runnable() {
            @Override public void run() {
                final List<String> missing = new ArrayList<>();
                try {
                    java.util.Set<String> known = new java.util.HashSet<>();
                    collectKnown(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            MediaStore.Video.Media.DATA, known);
                    collectKnown(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            MediaStore.Images.Media.DATA, known);
                    collect(android.os.Environment.getExternalStorageDirectory(),
                            0, known, missing);
                } catch (Throwable t) {
                    return;   // 색인은 보조 기능이다. 실패해도 조용히 넘어간다
                }
                if (missing.isEmpty()) return;

                final String[] paths = missing.toArray(new String[0]);
                final int[] done = {0};
                android.media.MediaScannerConnection.scanFile(
                        MainActivity.this, paths, null,
                        new android.media.MediaScannerConnection.OnScanCompletedListener() {
                            @Override public void onScanCompleted(String path, Uri uri) {
                                synchronized (done) {
                                    if (++done[0] < paths.length) return;
                                }
                                runOnUiThread(new Runnable() {
                                    @Override public void run() {
                                        reload();
                                        Toast.makeText(MainActivity.this,
                                                getString(R.string.scanned_new, paths.length),
                                                Toast.LENGTH_SHORT).show();
                                    }
                                });
                            }
                        });
            }
        }).start();
    }

    private void collectKnown(Uri content, String dataCol, java.util.Set<String> out) {
        Cursor c = getContentResolver().query(content, new String[]{dataCol}, null, null, null);
        if (c == null) return;
        try {
            while (c.moveToNext()) {
                String d = c.getString(0);
                if (d != null) out.add(d);
            }
        } finally { c.close(); }
    }

    /** 영상·사진 확장자를 가진 파일 중 MediaStore 에 없는 것을 모은다. */
    private void collect(java.io.File dir, int depth,
                         java.util.Set<String> known, List<String> out) {
        // 스크린샷 폴더가 1883장이라 상한을 넉넉히 잡는다. 한 번 색인되면 다시 걸리지 않는다.
        if (dir == null || depth > 6 || out.size() > 4000) return;
        // Android/ 밑은 앱 전용 데이터라 볼 이유가 없고, .nomedia 는 사용자가 숨긴 것이다.
        if (depth > 0 && ("Android".equals(dir.getName())
                || new java.io.File(dir, ".nomedia").exists())) return;

        java.io.File[] fs = dir.listFiles();
        if (fs == null) return;
        for (java.io.File f : fs) {
            if (f.isDirectory()) {
                collect(f, depth + 1, known, out);
            } else if (!known.contains(f.getAbsolutePath())
                    && (MediaLibrary.isVideoName(f.getName())
                        || MediaLibrary.isPhotoName(f.getName()))) {
                out.add(f.getAbsolutePath());
            }
        }
    }

    private Button addButton(LinearLayout parent, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        parent.addView(b, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return b;
    }

    private void show(List<String> display, String emptyText) {
        boolean keepScroll = sameView();
        if (grid != null) {
            grid.setRows(rows);
        } else if (adapter == null) {
            adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1,
                    new ArrayList<String>());
            list.setAdapter(adapter);
        }
        if (grid == null) {
            adapter.setNotifyOnChange(false);
            adapter.clear();
            adapter.addAll(display);
            adapter.notifyDataSetChanged();
        }
        if (!keepScroll) list.setSelection(0);

        shownOnce   = true;
        shownKind   = kind;
        shownFolder = openFolder;

        empty.setVisibility(display.isEmpty() ? View.VISIBLE : View.GONE);
        empty.setText(emptyText);
    }

    /**
     * "URL/스트리밍 열기" 를 DLNA·SMB 까지 넓힌다 (HANDOFF 1-② 참고).
     * URL 을 직접 넣는 기존 방식과, IP/포트만 넣으면 되는 DLNA·SMB 탐색을 고르게 한다.
     */
    private void chooseNetworkSource() {
        final String[] items = {
                getString(R.string.net_url), getString(R.string.net_dlna), getString(R.string.net_smb)
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.open_url)
                .setItems(items, (d, which) -> {
                    if (which == 0) askUrl();
                    else if (which == 1) askDlnaHost();
                    else askSmbHost();
                })
                .show();
    }

    private static final String PREFS = "p3d";
    private static final String KEY_YT_WANT_SUBTITLE = "yt_want_subtitle";
    private static final String KEY_YT_CAPTION_LANG  = "yt_caption_lang";
    private static final String KEY_YT_QUALITY       = "yt_quality";

    private void askUrl() {
        final EditText in = new EditText(this);
        in.setHint(R.string.url_hint);
        // URI 입력용 힌트를 줘야 한다. 안 주면 기기의 현재 입력 언어(한글 등)를
        // 그대로 띄워서, 주소를 치는데 한글 자모가 찍히는 일이 실제로 있었다.
        in.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        // TYPE_TEXT_VARIATION_URI 는 자동완성/대문자화만 바꾸지, 키보드가 띄우는
        // 언어(한글 등)는 안 바뀐다 — Gboard 가 최근에 쓴 언어를 그대로 기억해서
        // 계속 한글로 뜬다는 사용자 보고가 있었다. 이 입력칸만 영어를 쓰라고
        // 명시적으로 힌트를 준다(Gboard 가 이 힌트를 따른다).
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            in.setImeHintLocales(android.os.LocaleList.forLanguageTags("en"));
        }

        final CheckBox subtitleCheck = new CheckBox(this);
        subtitleCheck.setText(R.string.yt_load_subtitle);
        subtitleCheck.setChecked(
                getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_YT_WANT_SUBTITLE, true));

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.addView(in);
        form.addView(subtitleCheck);

        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_url_title)
                .setView(form)
                .setPositiveButton(R.string.action_play, (d, w) -> {
                    String u = in.getText().toString().trim();
                    if (u.isEmpty()) return;
                    boolean wantSubtitle = subtitleCheck.isChecked();
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putBoolean(KEY_YT_WANT_SUBTITLE, wantSubtitle).apply();
                    if (YouTube.isYoutubeUrl(u)) openYoutube(u, wantSubtitle);
                    else open(Uri.parse(u), u);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /**
     * 유튜브 링크(실시간 방송 포함)는 바로 열 수 없다 — yt-dlp 로 화질별 스트림 주소를
     * 뽑아낸 뒤 하나를 고르게 하고 나서야 ExoPlayer 가 연다. 조회가 몇 초 걸릴 수
     * 있어 배경 스레드에서 돌린다. 화질을 고르면 평소 재생 경로(open())를 그대로
     * 탄다 — 2D→3D 변환은 소스가 무엇이든 이미 똑같이 적용되므로 여기서 따로
     * 손댈 것이 없다.
     */
    private void openYoutube(final String youtubeUrl, final boolean wantSubtitle) {
        Toast.makeText(this, R.string.yt_resolving, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final YouTube.Probe p = YouTube.probe(MainActivity.this, youtubeUrl);
                    runOnUiThread(new Runnable() {
                        @Override public void run() { showYoutubeQualityPicker(p, wantSubtitle); }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(MainActivity.this,
                                    getString(R.string.yt_failed, e.getMessage()),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "yt-resolve").start();
    }

    /**
     * 전에 고른 화질이 있으면(한 번 고르면 다음부터 기본값이 된다) 맨 위로 올리고
     * "(기본값)" 을 붙인다 — 캡션 선택과 같은 방식. 화질 자체는 영상마다 라벨이
     * 달라서("1080p · 한국어" 처럼 언어가 붙기도 한다) 앞의 숫자(세로 해상도)만
     * 뽑아 비교한다 — "자동" 은 숫자가 없으니 그 자체로 하나의 값이다.
     */
    private void showYoutubeQualityPicker(final YouTube.Probe p, final boolean wantSubtitle) {
        String defaultKey = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_YT_QUALITY, null);
        final List<YouTube.Quality> qualities = new ArrayList<>(p.qualities);
        if (defaultKey != null) {
            for (int i = 0; i < qualities.size(); i++) {
                if (defaultKey.equals(qualityKey(qualities.get(i)))) {
                    Collections.swap(qualities, 0, i);
                    break;
                }
            }
        }

        final String[] items = new String[qualities.size()];
        for (int i = 0; i < items.length; i++) {
            YouTube.Quality q = qualities.get(i);
            items[i] = qualityKey(q).equals(defaultKey)
                    ? getString(R.string.yt_marked_default, q.label) : q.label;
        }

        new AlertDialog.Builder(this)
                .setTitle(R.string.yt_pick_quality)
                .setItems(items, (d, which) -> {
                    YouTube.Quality q = qualities.get(which);
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(KEY_YT_QUALITY, qualityKey(q)).apply();
                    if (wantSubtitle && !p.captions.isEmpty()) {
                        showYoutubeCaptionPicker(p, q);
                    } else {
                        open(q.playUri(), p.title, null);
                    }
                })
                .show();
    }

    private static final java.util.regex.Pattern HEIGHT_PREFIX =
            java.util.regex.Pattern.compile("^(\\d+)p");

    private static String qualityKey(YouTube.Quality q) {
        java.util.regex.Matcher m = HEIGHT_PREFIX.matcher(q.label);
        return m.find() ? m.group(1) : "auto";
    }

    /**
     * 화질을 고른 뒤 — 자막을 쓰기로 했고 고를 자막이 있을 때만 온다.
     * 전에 고른 언어가 있으면(한 번 고르면 다음부터 기본값이 된다) 맨 위로 올리고
     * "(기본값)" 을 붙여 보여준다 — 그래도 매번 확인·변경은 할 수 있게 목록은 그대로 둔다.
     */
    private void showYoutubeCaptionPicker(final YouTube.Probe p, final YouTube.Quality q) {
        String defaultLang = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_YT_CAPTION_LANG, null);
        final List<YouTube.Caption> captions = new ArrayList<>(p.captions);
        if (defaultLang != null) {
            for (int i = 0; i < captions.size(); i++) {
                if (defaultLang.equals(captions.get(i).code)) {
                    Collections.swap(captions, 0, i);
                    break;
                }
            }
        }

        final String[] items = new String[captions.size() + 1];
        items[0] = getString(R.string.sub_none);
        for (int i = 0; i < captions.size(); i++) {
            YouTube.Caption c = captions.get(i);
            items[i + 1] = c.code.equals(defaultLang)
                    ? getString(R.string.yt_marked_default, c.label) : c.label;
        }

        new AlertDialog.Builder(this)
                .setTitle(R.string.yt_pick_caption)
                .setItems(items, (d, which) -> {
                    if (which == 0) { open(q.playUri(), p.title, null); return; }
                    final YouTube.Caption c = captions.get(which - 1);
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString(KEY_YT_CAPTION_LANG, c.code).apply();
                    Toast.makeText(this, R.string.yt_resolving, Toast.LENGTH_SHORT).show();
                    new Thread(new Runnable() {
                        @Override public void run() {
                            final java.io.File f = YouTube.downloadCaption(MainActivity.this, c);
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    if (f == null) {
                                        Toast.makeText(MainActivity.this, R.string.yt_caption_failed,
                                                Toast.LENGTH_LONG).show();
                                    }
                                    open(q.playUri(), p.title, f != null ? f.getAbsolutePath() : null);
                                }
                            });
                        }
                    }, "yt-caption").start();
                })
                .show();
    }

    // ------------------------------------------------------------ DLNA
    //
    // SSDP(M-SEARCH) 로 같은 네트워크의 미디어 서버를 먼저 찾아 보여준다 — IP 를
    // 몰라도 이름만 보고 고르면 된다. 광고하지 않는 서버나 다른 서브넷에 있는
    // 서버를 위해 "직접 입력" 도 남겨 둔다. description.xml 을 읽어 ContentDirectory
    // 의 controlURL 을 찾고, Browse 로 목록을 받아 재생 URL(평범한 http 주소)을
    // 그대로 연다 — 재생 엔진은 손댈 것이 없다.

    private void askDlnaHost() {
        Toast.makeText(this, R.string.dlna_searching, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                final List<Ssdp.Device> devices = Ssdp.discover(MainActivity.this, 3000);
                for (Ssdp.Device d : devices) {
                    try { d.friendlyName = Dlna.fetchFriendlyName(d.location); }
                    catch (Exception ignored) { }
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() { showDlnaHostPicker(devices); }
                });
            }
        }, "ssdp-discover").start();
    }

    private void showDlnaHostPicker(final List<Ssdp.Device> devices) {
        final String[] items = new String[devices.size() + 1];
        for (int i = 0; i < devices.size(); i++) {
            Ssdp.Device d = devices.get(i);
            items[i] = d.friendlyName != null ? d.friendlyName : d.location;
        }
        items[devices.size()] = getString(R.string.net_manual_entry);

        new AlertDialog.Builder(this)
                .setTitle(devices.isEmpty() ? getString(R.string.dlna_none_found)
                        : getString(R.string.net_dlna))
                .setItems(items, (d, which) -> {
                    if (which == devices.size()) {
                        askDlnaHostManual();
                    } else {
                        Ssdp.Device dev = devices.get(which);
                        startDlnaBrowseFromLocation(dev.location, items[which]);
                    }
                })
                .show();
    }

    private void askDlnaHostManual() {
        final EditText in = new EditText(this);
        in.setHint(R.string.dlna_host_hint);
        new AlertDialog.Builder(this)
                .setTitle(R.string.net_dlna)
                .setMessage(R.string.dlna_common_ports)
                .setView(in)
                .setPositiveButton(R.string.action_next, (d, w) -> {
                    String hp = in.getText().toString().trim();
                    if (hp.isEmpty()) return;
                    String host = hp;
                    int port = 8200;                    // MiniDLNA 기본값
                    int c = hp.lastIndexOf(':');
                    if (c > 0) {
                        host = hp.substring(0, c);
                        try { port = Integer.parseInt(hp.substring(c + 1)); }
                        catch (NumberFormatException ignored) { }
                    }
                    startDlnaBrowse(host, port);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void startDlnaBrowseFromLocation(final String descriptionUrl, final String title) {
        Toast.makeText(this, R.string.dlna_connecting, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final String controlUrl = Dlna.findControlUrl(descriptionUrl);
                    dlnaBrowseTo(controlUrl, "0", title);
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() { dlnaFailed(e); }
                    });
                }
            }
        }, "dlna-connect").start();
    }

    /** "직접 입력" 경로. description.xml 이 "/description.xml" 에 있다고 가정한다. */
    private void startDlnaBrowse(final String host, final int port) {
        Toast.makeText(this, R.string.dlna_connecting, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final String controlUrl = Dlna.findControlUrl(host, port);
                    dlnaBrowseTo(controlUrl, "0", getString(R.string.net_dlna));
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() { dlnaFailed(e); }
                    });
                }
            }
        }, "dlna-connect").start();
    }

    /** id 아래 목록을 받아 대화상자로 보여준다. 폴더를 고르면 재귀적으로 더 들어간다. */
    private void dlnaBrowseTo(final String controlUrl, final String objectId, final String title) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<Dlna.Item> items = Dlna.browse(controlUrl, objectId);
                    runOnUiThread(new Runnable() {
                        @Override public void run() { showDlnaItems(controlUrl, title, items); }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() { dlnaFailed(e); }
                    });
                }
            }
        }, "dlna-browse").start();
    }

    private void dlnaFailed(Exception e) {
        Toast.makeText(this, getString(R.string.dlna_failed, String.valueOf(e.getMessage())),
                Toast.LENGTH_LONG).show();
    }

    private void showDlnaItems(final String controlUrl, String title, final List<Dlna.Item> items) {
        if (items.isEmpty()) {
            Toast.makeText(this, R.string.dlna_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] names = new String[items.size()];
        for (int i = 0; i < items.size(); i++) {
            Dlna.Item it = items.get(i);
            names[i] = it.container ? "📁 " + it.title : it.title;
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(names, (d, which) -> {
                    Dlna.Item it = items.get(which);
                    if (it.container) dlnaBrowseTo(controlUrl, it.id, it.title);
                    else open(Uri.parse(it.url), it.title);
                })
                .show();
    }

    // ------------------------------------------------------------ SMB
    //
    // mDNS(_smb._tcp.) 로 서버를 먼저 찾는다. Synology·QNAP·macOS 공유는 기본으로
    // 이걸 광고한다 (평범한 Windows 공유 PC 는 안 할 수 있어 "직접 입력" 도 둔다).
    // 서버를 고르면 계정만 물어보고, 공유 이름은 로그인한 계정이 접근 가능한
    // 목록을 SRVSVC 로 직접 받아 고르게 한다 — 사용자가 공유 이름을 몰라도 된다.
    // 재생 자체(DataSource)는 SmbDataSource(엔진 쪽)가 맡고 여기서는 목록만 본다.

    private void askSmbHost() {
        Toast.makeText(this, R.string.smb_searching, Toast.LENGTH_SHORT).show();
        SmbDiscovery.discover(this, 3000, new SmbDiscovery.Callback() {
            @Override public void onFinished(List<SmbDiscovery.Host> hosts) {
                showSmbHostPicker(hosts);
            }
        });
    }

    private void showSmbHostPicker(final List<SmbDiscovery.Host> hosts) {
        final String[] items = new String[hosts.size() + 1];
        for (int i = 0; i < hosts.size(); i++) {
            SmbDiscovery.Host h = hosts.get(i);
            items[i] = h.name + "  (" + h.address + ")";
        }
        items[hosts.size()] = getString(R.string.net_manual_entry);

        new AlertDialog.Builder(this)
                .setTitle(hosts.isEmpty() ? getString(R.string.smb_none_found)
                        : getString(R.string.net_smb))
                .setItems(items, (d, which) -> {
                    if (which == hosts.size()) {
                        askSmbHostManual();
                    } else {
                        SmbDiscovery.Host h = hosts.get(which);
                        askSmbCredentials(h.address, h.port > 0 ? h.port : 445);
                    }
                })
                .show();
    }

    private void askSmbHostManual() {
        final EditText in = new EditText(this);
        in.setHint(R.string.smb_host_hint);
        new AlertDialog.Builder(this)
                .setTitle(R.string.net_smb)
                .setView(in)
                .setPositiveButton(R.string.action_next, (d, w) -> {
                    String hp = in.getText().toString().trim();
                    if (hp.isEmpty()) return;
                    String host = hp;
                    int port = 445;
                    int c = hp.lastIndexOf(':');
                    if (c > 0) {
                        host = hp.substring(0, c);
                        try { port = Integer.parseInt(hp.substring(c + 1)); }
                        catch (NumberFormatException ignored) { }
                    }
                    askSmbCredentials(host, port);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void askSmbCredentials(final String host, final int port) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        form.setPadding(pad, dp(8), pad, dp(8));

        final EditText user = addField(form, R.string.smb_user_hint, false);
        final EditText pass = addField(form, R.string.smb_pass_hint, true);

        // 이 호스트로 전에 로그인한 적이 있으면 미리 채워 둔다 — 매번 다시
        // 입력하지 않아도 되게 (사용자 요청).
        SmbCredentials.Entry saved = SmbCredentials.find(this, host);
        if (saved != null) {
            user.setText(saved.user);
            pass.setText(saved.pass);
        }

        new AlertDialog.Builder(this)
                .setTitle(host)
                .setView(form)
                .setPositiveButton(R.string.action_connect, (d, w) -> {
                    String u = user.getText().toString().trim();
                    String pw = pass.getText().toString();
                    if (!u.isEmpty()) SmbCredentials.save(this, host, u, pw, null);
                    startSmbShareList(host, port, u, pw);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void startSmbShareList(final String host, final int port,
                                    final String user, final String pass) {
        Toast.makeText(this, R.string.smb_connecting, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<String> shares = SmbBrowser.listShares(host, port, user, pass);
                    runOnUiThread(new Runnable() {
                        @Override public void run() { showSmbShareList(host, port, user, pass, shares); }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(MainActivity.this,
                                    getString(R.string.smb_failed, String.valueOf(e.getMessage())),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "smb-shares").start();
    }

    private void showSmbShareList(final String host, final int port,
                                   final String user, final String pass, final List<String> shares) {
        if (shares.isEmpty()) {
            Toast.makeText(this, R.string.smb_no_shares, Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.smb_pick_share)
                .setItems(shares.toArray(new String[0]), (d, which) -> {
                    String share = shares.get(which);
                    // 계정은 이미 askSmbCredentials() 에서 저장했다 — 여기선 공유만 고른다.
                    startSmbBrowse(host, port, share, user, pass, "");
                })
                .show();
    }

    private EditText addField(LinearLayout parent, int hintRes, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hintRes);
        if (password) {
            e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        parent.addView(e);
        return e;
    }

    private void startSmbBrowse(final String host, final int port, final String share,
                                 final String user, final String pass, final String path) {
        Toast.makeText(this, R.string.smb_connecting, Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<SmbBrowser.Entry> entries =
                            SmbBrowser.list(host, port, share, user, pass, path);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            showSmbItems(host, port, share, user, pass, path, entries);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(MainActivity.this,
                                    getString(R.string.smb_failed, String.valueOf(e.getMessage())),
                                    Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "smb-browse").start();
    }

    private void showSmbItems(final String host, final int port, final String share,
                               final String user, final String pass, final String path,
                               final List<SmbBrowser.Entry> entries) {
        if (entries.isEmpty()) {
            Toast.makeText(this, R.string.smb_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] names = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            SmbBrowser.Entry e = entries.get(i);
            names[i] = e.directory ? "📁 " + e.name : e.name;
        }
        new AlertDialog.Builder(this)
                .setTitle(path.isEmpty() ? share : path)
                .setItems(names, (d, which) -> {
                    SmbBrowser.Entry e = entries.get(which);
                    String childPath = path.isEmpty() ? e.name : path + "\\" + e.name;
                    if (e.directory) {
                        startSmbBrowse(host, port, share, user, pass, childPath);
                    } else {
                        Uri uri = SmbUri.build(host, port, share, childPath, user, pass);
                        open(uri, e.name);
                    }
                })
                .show();
    }

    // ------------------------------------------------------------- USB

    /**
     * USB 드라이브를 연다. 전에 골라 둔 것이 있으면 바로, 없거나 repick 이면 폴더 선택 창.
     * 꽂은 USB 는 일반 목록에 안 잡혀서(UsbLibrary 주석) 이 길로만 읽힌다.
     */
    private void openUsb(boolean repick) {
        Uri tree = repick ? null : UsbLibrary.savedTree(this);
        if (tree == null) {
            if (repick) {
                Toast.makeText(this, R.string.usb_pick_hint, Toast.LENGTH_LONG).show();
                pickUsb();
                return;
            }
            // 처음 한 번은 안드로이드의 허락 창(파일 선택 화면)을 거쳐야 한다. 그 창이 무엇인지
            // 모르면 USB 를 눌렀는데 엉뚱한 파일 앱이 열린 것처럼 보이므로 먼저 알린다.
            new AlertDialog.Builder(this)
                    .setTitle(R.string.usb_first_title)
                    .setMessage(R.string.usb_first_msg)
                    .setPositiveButton(R.string.usb_first_go, (d, w) -> pickUsb())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        enterUsb(tree);
    }

    private void pickUsb() {
        try {
            startActivityForResult(UsbLibrary.pickIntent(this), REQ_USB);
        } catch (Exception e) {
            Toast.makeText(this, R.string.usb_no_access, Toast.LENGTH_LONG).show();
        }
    }

    private void enterUsb(Uri tree) {
        usbTree = tree;
        usbPath.clear();
        usbPath.add(new String[]{UsbLibrary.rootDocId(tree), getString(R.string.usb_root)});
        usbMode = true;
        usbEnteredAt = android.os.SystemClock.elapsedRealtime();
        reload();
        // 지금 USB 를 보고 있다는 것과 빼는 법을 처음에 알린다 (경로 줄에도 늘 적혀 있다).
        if (UsbLibrary.removable(tree)) toastLong(R.string.usb_entered);
    }

    // ---- USB 해제 ----
    private TextView usbButton;
    // ---- 이어보기 ----
    private LinearLayout recentBox;
    private int recentSeq;

    /** 영상 목록의 한 줄 뒤에 본 위치(또는 ✓)를 붙인다. */
    private String withProgress(String line, String key, String name) {
        String p = Recents.progress(this, key, name);
        return p.isEmpty() ? line : line + "   " + p;
    }

    /**
     * 목록 위의 이어보기 줄. 마지막으로 본 것 하나를 보이되, 그것이 뽑아 둔 USB 의 것이면
     * 기기에서 마지막으로 보던 것도 함께 보인다.
     */
    private void showRecent(final boolean photo) {
        final int seq = ++recentSeq;
        final List<Recents.Entry> last = Recents.last(this, photo);
        if (last.isEmpty()) {
            recentBox.removeAllViews();
            recentBox.setVisibility(View.GONE);
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                final List<Recents.Entry> rows = new ArrayList<>();
                final List<Boolean> ready = new ArrayList<>();
                for (Recents.Entry e : last) {
                    boolean ok = !e.usb()
                            || UsbLibrary.attached(MainActivity.this, Uri.parse(e.usbTree));
                    if (!Recents.locate(MainActivity.this, e)) {
                        Recents.forget(MainActivity.this, e.key);   // 지워진 파일
                        continue;
                    }
                    rows.add(e);
                    ready.add(ok);
                    if (ok) break;
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (seq != recentSeq || isFinishing()) return;
                        recentBox.removeAllViews();
                        for (int i = 0; i < rows.size(); i++) addRecentRow(rows.get(i), ready.get(i));
                        recentBox.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
                    }
                });
            }
        }, "recent").start();
    }

    /** 다음에 목록을 그릴 때 이 파일(또는 그사이 마지막으로 본 파일) 자리로 간다. */
    private Recents.Entry focusRecent;

    /**
     * 이어보기로 열기 전에 목록을 그 파일이 든 폴더로 옮겨 둔다. 보고 돌아오면 그 폴더다.
     * 목록은 돌아왔을 때(onResume) 다시 그려진다.
     */
    private void goToFolderOf(Recents.Entry e) {
        focusRecent = e;
        kind = e.photo ? MediaLibrary.Kind.IMAGE : MediaLibrary.Kind.VIDEO;
        if (!e.usb()) {
            usbMode = false;
            openFolder = e.folder;
            return;
        }
        usbMode = true;
        openFolder = null;
        usbEnteredAt = android.os.SystemClock.elapsedRealtime();
        usbTree = Uri.parse(e.usbTree);
        // 고른 폴더(뿌리)부터 그 파일의 폴더까지. 이 제공자의 문서 ID 는 "볼륨:경로"다.
        String root = UsbLibrary.rootDocId(usbTree);
        usbPath.clear();
        usbPath.add(new String[]{root, getString(R.string.usb_root)});
        if (e.usbDoc == null || !e.usbDoc.startsWith(root)) return;
        String rest = e.usbDoc.substring(root.length());
        String at = root;
        for (String name : rest.split("/")) {
            if (name.isEmpty()) continue;
            at = at.endsWith(":") ? at + name : at + "/" + name;
            usbPath.add(new String[]{at, name});
        }
    }

    /** 이어보기에서 돌아온 폴더에서 보던 파일이 보이게 한다. keys 는 목록의 줄 순서. */
    private void focusOn(List<String> keys) {
        Recents.Entry e = focusRecent;
        if (e == null) return;
        focusRecent = null;
        // 사진은 넘겨 보다 다른 장에서 돌아올 수 있다: 마지막으로 본 장을 먼저 찾는다.
        for (Recents.Entry l : Recents.last(this, e.photo)) {
            int at = l.usb() == e.usb() ? keys.indexOf(l.key) : -1;
            if (at >= 0) { list.setSelection(at); return; }
        }
        int at = keys.indexOf(e.key);          // 다 봐서 기록이 없어진 영상
        if (at >= 0) list.setSelection(at);
    }

    private void addRecentRow(final Recents.Entry e, final boolean ready) {
        String where = e.photo ? e.note : Recents.progress(this, e.key, e.title);
        StringBuilder s = new StringBuilder(getString(R.string.recent_row, e.title));
        if (where != null && !where.isEmpty()) s.append("  ·  ").append(where.replace("▸ ", ""));
        if (e.usb()) s.append("  ·  ").append(getString(ready ? R.string.usb : R.string.recent_usb_away));

        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(15f);
        t.setTextColor(Color.parseColor(ready ? "#FFFFFF" : "#9E9E9E"));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        t.setPadding(dp(14), dp(12), dp(14), dp(12));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Color.parseColor("#1F4E5A"));
        bg.setCornerRadius(dp(6));
        t.setBackground(bg);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!ready) { toastLong(R.string.recent_plug_usb); return; }
                goToFolderOf(e);
                startActivity(Recents.playerIntent(MainActivity.this, e));
            }
        });
        t.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(e.title)
                        .setItems(new String[]{getString(R.string.recent_remove),
                                getString(R.string.recent_turn_off)}, (d, which) -> {
                            if (which == 0) {
                                Recents.forget(MainActivity.this, e.key);
                            } else {
                                Recents.setOn(MainActivity.this, false);
                                toastLong(R.string.recent_off_hint);
                            }
                            showRecent(e.photo);
                        })
                        .setNegativeButton(R.string.action_cancel, null)
                        .show();
                return true;
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(grid != null ? 10 : 4);
        if (grid != null) {
            // 길게 눌러 지우던 것을 옆의 버튼으로 꺼낸다. 줄 자체를 끄는 것은 재생 화면 설정에 있다.
            t.setTextSize(18f);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setBackground(LibraryGrid.surface(0xFF1F4E5A, dp(16)));
            t.setClipToOutline(true);
            LinearLayout line = headsetRow();
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, dp(60), 1f);
            tp.rightMargin = dp(10);
            line.addView(t, tp);
            TextView forget = LibraryGrid.pill(this, "✕", v -> {
                Recents.forget(this, e.key);
                showRecent(e.photo);
            });
            forget.setContentDescription(getString(R.string.lib_forget));
            line.addView(forget);
            recentBox.addView(line, lp);
            return;
        }
        recentBox.addView(t, lp);
    }

    /** 이보다 빨리 다시 누른 것은 두 번 누르기로 보고 해제하지 않는다. */
    private static final long USB_AGAIN_MS = 800;
    private long usbEnteredAt;
    /** 시스템 화면에서 해제하고 돌아오기를 기다리는 드라이브. */
    private Uri usbReleasing;

    /** USB 를 보는 동안에는 버튼 둘째 줄에 "한 번 더: 해제"를 작게 적는다. */
    /** 버튼 이름이 곧 하는 일(USB 안전제거)이다. 꽂힌 드라이브가 없으면 흐리게 둔다. */
    private void showUsbButton() {
        if (usbButton == null) return;
        boolean drive = usbMode || UsbLibrary.mountedVolume(this) != null;
        if (grid != null) {
            usbButton.setVisibility(drive ? View.VISIBLE : View.GONE);
            tabUsb.setVisibility(drive ? View.VISIBLE : View.GONE);
            return;
        }
        usbButton.setAlpha(drive ? 1f : 0.45f);
    }

    /**
     * USB 를 그만 보고, 해제할 수 있는 시스템 화면을 연다 (앱은 직접 해제할 수 없다 —
     * UsbLibrary.myFilesIntent). 돌아왔을 때 정말 해제됐는지 보고 알린다 — 확인 없이
     * "뽑아도 된다"고 하지 않는다.
     */
    private void releaseUsb() {
        final Uri tree = usbTree;
        usbLoadSeq++;            // 읽던 목록은 버린다
        usbMode = false;
        openFolder = null;
        reload();
        if (!UsbLibrary.removable(tree)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean there = UsbLibrary.isMounted(MainActivity.this, UsbLibrary.volumeOf(tree));
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing()) return;
                        if (there) openReleaseScreen(tree);
                        else toastLong(R.string.usb_not_attached);
                    }
                });
            }
        }, "usb-release").start();
    }

    private void openReleaseScreen(Uri tree) {
        usbReleasing = tree;
        Intent files = UsbLibrary.myFilesIntent(this, tree);
        if (files != null) {
            try {
                startActivity(files);
                toastLong(R.string.usb_release_in_files);
                return;
            } catch (Exception ignored) { }
        }
        Intent root = UsbLibrary.rootSettingsIntent(this, tree);
        for (Intent i : new Intent[]{root,
                new Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS)}) {
            if (i == null) continue;
            try {
                startActivity(i);
                break;
            } catch (Exception ignored) { }
        }
        toastLong(R.string.usb_release_in_settings);
    }

    /** 시스템 화면에서 돌아왔다: 해제됐는지 보고 알린다. */
    private void checkUsbReleased() {
        final Uri tree = usbReleasing;
        if (tree == null) return;
        usbReleasing = null;
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean there = UsbLibrary.isMounted(MainActivity.this, UsbLibrary.volumeOf(tree));
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!isFinishing()) {
                            toastLong(there ? R.string.usb_still_attached : R.string.usb_released);
                        }
                    }
                });
            }
        }, "usb-check").start();
    }

    private void toastLong(int text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        if (req != REQ_USB || result != RESULT_OK || data == null || data.getData() == null) return;
        UsbLibrary.saveTree(this, data.getData());
        enterUsb(data.getData());
    }

    /** 지금 USB 폴더의 내용. 드라이브가 느릴 수 있어 따로 읽는다. */
    private void loadUsb() {
        final Uri tree = usbTree;
        final String[] here = usbPath.get(usbPath.size() - 1);
        final int seq = ++usbLoadSeq;
        StringBuilder where = new StringBuilder();
        for (String[] p : usbPath) {
            if (where.length() > 0) where.append('/');
            where.append(p[1]);
        }
        // 경로 줄 끝에 빼는 법을 붙여 둔다: 버튼의 작은 둘째 줄만으로는 눈에 잘 안 띈다.
        if (grid == null && UsbLibrary.removable(tree)) {
            where.append("   ·   ").append(getString(R.string.usb_crumb_release));
        }
        final String crumbText = where.toString();
        final int crumbRes = grid != null ? R.string.lib_in_folder : R.string.crumb_in_folder;
        crumb.setText(getString(crumbRes, crumbText, 0));
        new Thread(new Runnable() {
            @Override public void run() {
                final List<UsbLibrary.Entry> entries = UsbLibrary.children(MainActivity.this, tree, here[0]);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (seq != usbLoadSeq || !usbMode) return;
                        usbEntries = entries;
                        titles.clear();
                        uris.clear();
                        List<String> display = new ArrayList<>();
                        int files = 0;
                        rows.clear();
                        for (UsbLibrary.Entry e : entries) {
                            if (e.dir) {
                                display.add("📁 " + e.name);
                                LibraryGrid.Row r = new LibraryGrid.Row();
                                r.title = e.name;
                                r.folder = true;
                                rows.add(r);
                            } else {
                                rows.add(fileRow(e.name, e.photo ? "" : Recents.progress(
                                        MainActivity.this, Recents.usbKey(e.docId), e.name), e.uri, e.photo));
                                files++;
                                SourceFormat f = e.photo ? null : SourceFormat.fromName(e.name);
                                String line = (e.photo ? "🖼 " : "🎬 ") + e.name
                                        + (f == null ? "" : "   [" + f.label(MainActivity.this) + "]");
                                display.add(e.photo ? line
                                        : withProgress(line, Recents.usbKey(e.docId), e.name));
                            }
                        }
                        crumb.setText(getString(crumbRes, crumbText, files));
                        openFolder = null;
                        show(display, getString(R.string.usb_empty));
                        // 다른 USB 폴더로 옮겼으면 맨 위부터. 플레이어에서 돌아온 같은
                        // 폴더면 보던 자리 그대로 (show 의 sameView 는 USB 폴더를 모른다).
                        if (!here[0].equals(usbShownDoc)) list.setSelection(0);
                        usbShownDoc = here[0];
                        if (focusRecent != null) {
                            List<String> keys = new ArrayList<>();
                            for (UsbLibrary.Entry e : entries) keys.add(Recents.usbKey(e.docId));
                            focusOn(keys);
                        }
                    }
                });
            }
        }).start();
    }

    private void onUsbItem(int pos) {
        if (pos < 0 || pos >= usbEntries.size()) return;
        UsbLibrary.Entry e = usbEntries.get(pos);
        if (e.dir) {
            usbPath.add(new String[]{e.docId, e.name});
            reload();
            return;
        }
        Intent i = new Intent(this, PlayerActivity.class);
        i.setData(e.uri);
        i.putExtra(PlayerActivity.EXTRA_TITLE, e.name);
        // 사진은 이전/다음을, 영상은 옆의 자막을 이 USB 폴더 안에서 찾는다.
        i.putExtra(PlayerActivity.EXTRA_USB_TREE, usbTree.toString());
        i.putExtra(PlayerActivity.EXTRA_USB_DOC, usbPath.get(usbPath.size() - 1)[0]);
        if (e.photo) i.putExtra(PlayerActivity.EXTRA_PHOTO, true);
        startActivity(i);
    }

    private void open(Uri uri, String title) { open(uri, title, null); }

    private void open(Uri uri, String title, String subtitlePath) {
        Intent i = new Intent(this, PlayerActivity.class);
        i.setData(uri);
        i.putExtra(PlayerActivity.EXTRA_TITLE, title);
        if (subtitlePath != null) i.putExtra(PlayerActivity.EXTRA_SUBTITLE_PATH, subtitlePath);
        if (kind == MediaLibrary.Kind.IMAGE) {
            i.putExtra(PlayerActivity.EXTRA_PHOTO, true);
            // 이전/다음은 지금 보고 있는 폴더 안에서만 돈다.
            i.putExtra(PlayerActivity.EXTRA_FOLDER, openFolder);
        }
        startActivity(i);
    }
}
