package com.nauty.p3d;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 헤드셋용 목록 (R.bool.headset_ui). 시선과 꼬집기로 고르므로 누르는 자리가 크고, 길게
 * 누르기에 숨은 기능이 없다 — 폴더 고정은 별 버튼이다.
 *
 * 두 가지로 볼 수 있다: 글자만 있는 간단한 줄, 또는 미리보기가 있는 큰 카드.
 */
final class LibraryGrid extends GridView {

    /** 한 줄 또는 카드 한 장. */
    static final class Row {
        String title;
        String detail = "";
        boolean folder;
        boolean photo;
        /** 별 버튼. null 이면 없다. */
        Boolean pinned;
        /** 미리보기를 뜰 파일. 폴더는 null 이고 {@link #coverOf} 를 쓴다. */
        Uri image;
        /** 폴더의 경로: 그 안의 첫 파일로 표지를 만든다. */
        String coverOf;
        /** 두 눈 그림이 한 장에 든 파일은 한쪽 눈만 잘라 보여준다. */
        SourceFormat format;
    }

    interface Listener {
        void onOpen(int position);
        void onPin(int position);
    }

    private static final int CARD_COLUMNS = 3;
    private static final int THUMB_W = 480, THUMB_H = 270;

    static final int SURFACE = 0xFF2F3134, SURFACE_HOVER = 0xFF45484D, SURFACE_PRESSED = 0xFF5A5E64;

    private final List<Row> rows = new ArrayList<>();
    private final Listener listener;
    private boolean cards;

    private final ExecutorService loader = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(48 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap b) { return b.getByteCount(); }
    };

    LibraryGrid(Context c, Listener l) {
        super(c);
        listener = l;
        setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        setClipToPadding(false);
        setAdapter(adapter);
    }

    void setCards(boolean on) {
        cards = on;
        setNumColumns(on ? CARD_COLUMNS : 1);
        int gap = dp(on ? 16 : 8);
        setHorizontalSpacing(gap);
        setVerticalSpacing(gap);
        setAdapter(adapter);          // 줄과 카드는 뷰 모양이 달라 새로 만든다
    }

    void setRows(List<Row> list) {
        rows.clear();
        rows.addAll(list);
        adapter.notifyDataSetChanged();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        loader.shutdownNow();
    }

    private int dp(int v) { return dp(getContext(), v); }

    static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    /** 보고 있는 것·누른 것이 밝아지는 바탕. 헤드셋에서는 어디를 가리키는지 보여야 누를 수 있다. */
    static Drawable surface(int normal, float radius) {
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed}, round(SURFACE_PRESSED, radius));
        d.addState(new int[]{android.R.attr.state_hovered}, round(SURFACE_HOVER, radius));
        d.addState(new int[]{android.R.attr.state_focused}, round(SURFACE_HOVER, radius));
        d.addState(new int[]{}, round(normal, radius));
        return d;
    }

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    /** 헤드셋 화면의 버튼. 고른 것은 흰 바탕에 검은 글씨. */
    static TextView pill(Context c, CharSequence text, OnClickListener click) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(17f);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setMinHeight(dp(c, 56));
        t.setMinWidth(dp(c, 72));
        t.setPadding(dp(c, 22), 0, dp(c, 22), 0);
        t.setOnClickListener(click);
        t.setFocusable(true);
        t.setClipToOutline(true);
        select(t, false);
        return t;
    }

    static void select(TextView pill, boolean on) {
        float r = dp(pill.getContext(), 28);
        pill.setBackground(on ? round(0xFFF2F2F2, r) : surface(SURFACE, r));
        pill.setTextColor(on ? 0xFF1B1B1B : Color.WHITE);
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(final int position, View old, ViewGroup parent) {
            Holder h = old == null ? (cards ? card() : line()) : (Holder) old.getTag();
            Row row = rows.get(position);
            h.title.setText(row.title);
            h.detail.setText(row.detail);
            h.detail.setVisibility(row.detail.isEmpty() ? GONE : VISIBLE);
            h.root.setOnClickListener(v -> listener.onOpen(position));
            h.pin.setVisibility(row.pinned == null ? GONE : VISIBLE);
            if (row.pinned != null) {
                h.pin.setText(row.pinned ? "★" : "☆");
                h.pin.setContentDescription(getContext().getString(
                        row.pinned ? R.string.lib_unpin : R.string.lib_pin));
                h.pin.setOnClickListener(v -> listener.onPin(position));
            }
            if (h.image != null) showThumb(h, row);
            return h.root;
        }
    };

    private static final class Holder {
        View root;
        TextView title, detail, pin, badge;
        ImageView image;
    }

    private TextView text(float size, int color) {
        TextView t = new TextView(getContext());
        t.setTextSize(size);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        return t;
    }

    private TextView pinButton() {
        TextView t = new TextView(getContext());
        t.setTextSize(24f);
        t.setTextColor(0xFFFFD54F);
        t.setGravity(Gravity.CENTER);
        t.setBackground(surface(0x66000000, dp(28)));
        t.setClipToOutline(true);
        t.setFocusable(false);
        return t;
    }

    private Holder line() {
        Holder h = new Holder();
        LinearLayout box = new LinearLayout(getContext());
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setMinimumHeight(dp(72));
        box.setPadding(dp(20), dp(8), dp(12), dp(8));
        box.setBackground(surface(SURFACE, dp(16)));
        box.setClipToOutline(true);       // 시스템이 덧그리는 강조도 둥근 모서리 안에 머물게

        LinearLayout words = new LinearLayout(getContext());
        words.setOrientation(LinearLayout.VERTICAL);
        h.title = text(18f, Color.WHITE);
        h.detail = text(15f, 0xFFB5B8BD);
        words.addView(h.title);
        words.addView(h.detail);
        box.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        h.pin = pinButton();
        box.addView(h.pin, new LinearLayout.LayoutParams(dp(56), dp(56)));
        h.root = box;
        box.setTag(h);
        return h;
    }

    private Holder card() {
        Holder h = new Holder();
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(10), dp(10), dp(12));
        box.setBackground(surface(SURFACE, dp(20)));
        box.setClipToOutline(true);

        FrameLayout picture = new FrameLayout(getContext()) {
            @Override protected void onMeasure(int w, int hs) {      // 늘 16:9
                int width = MeasureSpec.getSize(w);
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(width * 9 / 16, MeasureSpec.EXACTLY));
            }
        };
        picture.setBackground(round(0xFF1B1C1E, dp(12)));
        picture.setClipToOutline(true);
        h.image = new ImageView(getContext());
        picture.addView(h.image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        h.badge = text(15f, Color.WHITE);
        h.badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        h.badge.setBackground(round(0xB3000000, dp(10)));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        bp.setMargins(dp(8), dp(8), dp(8), dp(8));
        picture.addView(h.badge, bp);
        h.pin = pinButton();
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP | Gravity.END);
        pp.setMargins(dp(6), dp(6), dp(6), dp(6));
        picture.addView(h.pin, pp);
        box.addView(picture, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        h.title = text(17f, Color.WHITE);
        h.title.setPadding(dp(6), dp(10), dp(6), 0);
        h.detail = text(14f, 0xFFB5B8BD);
        h.detail.setPadding(dp(6), dp(2), dp(6), 0);
        box.addView(h.title);
        box.addView(h.detail);
        h.root = box;
        box.setTag(h);
        return h;
    }

    // ------------------------------------------------------------- 미리보기

    private void showThumb(Holder h, final Row row) {
        String badge = row.format == null || row.format == SourceFormat.MONO_2D ? "" : "3D";
        h.badge.setText(badge);
        h.badge.setVisibility(badge.isEmpty() ? GONE : VISIBLE);

        final String key = row.image != null ? row.image.toString()
                : row.coverOf != null ? "cover:" + row.photo + ":" + row.coverOf : null;
        final ImageView image = h.image;
        image.setTag(key);
        Bitmap ready = key == null ? null : thumbs.get(key);
        if (ready != null) {
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImageTintList(null);
            image.setImageBitmap(ready);
            return;
        }
        // 다 읽을 때까지, 또는 끝내 못 읽으면 무엇인지 알려 주는 그림을 둔다.
        image.setScaleType(ImageView.ScaleType.CENTER);
        image.setImageTintList(ColorStateList.valueOf(0xFF7C8087));
        image.setImageResource(row.folder ? R.drawable.lib_folder
                : row.photo ? R.drawable.lib_photo : R.drawable.lib_video);
        if (key == null || Build.VERSION.SDK_INT < 29 || loader.isShutdown()) return;
        loader.execute(() -> {
            final Bitmap b = load(row);
            if (b == null) return;
            thumbs.put(key, b);
            main.post(() -> {
                if (!key.equals(image.getTag())) return;      // 그 사이 다른 줄에 쓰였다
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setImageTintList(null);
                image.setImageBitmap(b);
            });
        });
    }

    private Bitmap load(Row row) {
        Uri uri = row.image;
        SourceFormat format = row.format;
        if (uri == null) {
            MediaLibrary.Item first = MediaLibrary.firstIn(getContext(),
                    row.photo ? MediaLibrary.Kind.IMAGE : MediaLibrary.Kind.VIDEO, row.coverOf);
            if (first == null) return null;
            uri = first.uri;
            format = SourceFormat.fromName(first.name);
        }
        try {
            ContentResolver cr = getContext().getContentResolver();
            Bitmap b = cr.loadThumbnail(uri, new Size(THUMB_W, THUMB_H), null);
            return oneEye(b, format);
        } catch (Exception e) {
            return null;
        }
    }

    /** 좌우·상하 3D 파일의 미리보기는 두 그림이 나란하다. 왼쪽 눈 것만 남기고 눌린 것을 편다. */
    private static Bitmap oneEye(Bitmap b, SourceFormat f) {
        if (f == null) f = SourceFormat.fromAspect(b.getWidth(), b.getHeight());
        if (f == null || f == SourceFormat.MONO_2D) return b;
        int w = f.isSbs() ? b.getWidth() / 2 : b.getWidth();
        int h = f.isTb() ? b.getHeight() / 2 : b.getHeight();
        if (w < 2 || h < 2) return b;
        Bitmap eye = Bitmap.createBitmap(b, 0, 0, w, h);
        if (f == SourceFormat.SBS_HALF) return Bitmap.createScaledBitmap(eye, w * 2, h, true);
        if (f == SourceFormat.TB_HALF) return Bitmap.createScaledBitmap(eye, w, h * 2, true);
        return eye;
    }
}
