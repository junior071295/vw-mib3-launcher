package com.tw.service.xt.aidl;

import android.os.Bundle;

interface IMusicCallBack {
    void musicNext();
    void musicPre();
    void musicPlay();
    void musicPause();
    void musicMode(int mode);
    void extendedInterface(in Bundle bundle);
}
