package com.btautotether.app.shizuku;

interface IShizukuTetherService {
    void destroy() = 16777114;
    String execShellCommand(String command) = 1;
    int setWifiEnabled(boolean enabled) = 2;
    int setTetheringEnabled(int tetheringType, boolean enabled) = 3;
    int getUid() = 4;
}
