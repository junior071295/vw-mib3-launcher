package com.tw.service.xt.aidl;

import android.os.Bundle;

interface IRadioCallBack {
    void radioNext();
    void radioPre();
    void radioSearchNext();
    void radioSearchPre();
    void radioSetChannel(String channel);
    void radioBand(int band);
    void radioBandChange();
    void extendedInterface(in Bundle bundle);
}
