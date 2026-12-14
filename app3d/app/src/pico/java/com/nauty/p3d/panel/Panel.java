package com.nauty.p3d.panel;

import android.content.Context;

/**
 * PICO 판: 출력은 헤드셋의 입체 화면 창이다 ({@link PicoBackend}).
 * Leia 기기용은 src/leiaGithub/.../panel/Panel.java, play 판은 src/play/ 쪽을 본다.
 */
public final class Panel {

    public static PanelBackend create(Context ctx) { return new PicoBackend(); }

    private Panel() {}
}
