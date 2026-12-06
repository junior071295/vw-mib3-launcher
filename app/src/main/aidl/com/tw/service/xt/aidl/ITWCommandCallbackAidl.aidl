package com.tw.service.xt.aidl;

import android.os.Bundle;

interface ITWCommandCallbackAidl {
    void onSystemVolume(int volume);
    void onVolumeStatus(int status);
    void onBtPhoneStatus(int status);
    void onBtCallStatus(int status, String number, String name);
    void onBtConnectedStatus(int status);
    void onReverseStatus(int status);
    void onSleepStatus(int status);
    void onExtendedInterface(in Bundle bundle);
}
