package com.nauty.p3d;

import android.app.Application;

import com.nautymac.picostereo.PicoStereo;

/** PICO 판: 프로세스가 시작될 때 헤드셋의 입체 화면 창을 PICO OS 에 등록한다. */
public class PicoApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        PicoStereo.install(this);
    }
}
