package com.tw.service.xt.aidl;

import android.os.Bundle;

interface IVideoCallBack {
    void videoNext();
    void videoPre();
    void videoPlay();
    void videoPause();
    void extendedInterface(in Bundle bundle);
}
