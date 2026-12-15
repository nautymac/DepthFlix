package com.nauty.p3d.panel;

import com.nauty.p3d.SourceFormat;

/**
 * 플레이어가 할 수 있는 일을 패널에 내주는 리모컨.
 *
 * 그림이 이 앱의 창이 아니라 다른 창에 나오는 패널(PICO 헤드셋)은 조작도 그림 곁에 있어야
 * 한다 — 플레이어 창은 그 뒤에 가려져 보이지 않는다. 그런 패널이 받아서 자기 화면에 버튼을
 * 그린다. 값과 동작은 전부 플레이어의 것이고, 여기에는 새 기능이 없다.
 */
public interface PlayerRemote {

    /** 한 칸씩 움직이는 값들. 플레이어 설정 패널의 슬라이더와 같은 것이다. */
    enum Dial { ASPECT, ASPECT_FINE, DEPTH, CONVERGENCE, SUB_SIZE, SUB_POSITION, SUB_DEPTH }

    boolean isPhoto();
    boolean isPlaying();
    long duration();
    /** 사진의 "3 / 20". 영상이면 null. */
    String photoPosition();

    void backToList();
    void togglePlay();
    /** 영상은 이만큼 이동, 사진은 이전/다음 장 (5분 이상이면 열 장). */
    void skip(long deltaMs);
    /** 사진을 밀어서 넘긴다: 몇 번째인지 알리지 않는다. */
    void swipePhoto(int delta);
    void seekTo(long ms);

    SourceFormat sourceFormat();
    /** 소스 형식 옆에 붙일 말: 자동 판별인지 직접 고른 것인지. */
    String sourceOrigin();
    void setSourceFormat(SourceFormat f);
    void redetectSource();

    boolean isThreeD();
    void setThreeD(boolean on);
    boolean isSwapped();
    void toggleSwap();

    /** 이 값을 보여 줄 짧은 글. */
    String dialValue(Dial d);
    /** steps 는 -1 또는 +1. */
    void turn(Dial d, int steps);
    void autoConverge();

    String subtitleName();
    void pickSubtitle();
    void pickAudioTrack();

    boolean isRecentShown();
    void toggleRecent();
    void deleteFile();
}
