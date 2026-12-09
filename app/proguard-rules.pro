# app_process から su 経由で直接起動されるエントリポイントクラスを必ず保持
-keep class com.btautotether.app.root.RootTetherHelper {
    public static void main(java.lang.String[]);
    *;
}
-keep class com.btautotether.app.root.RootTetherHelper$* {
    *;
}

# Shizuku UserService および AIDL インターフェースを保持
-keep class com.btautotether.app.shizuku.ShizukuTetherService {
    public <init>(...);
    *;
}
-keep class com.btautotether.app.shizuku.IShizukuTetherService { *; }
-keep class com.btautotether.app.shizuku.IShizukuTetherService$* { *; }

# リフレクションで参照されるシステムAPI呼び出しの警告抑制
-dontwarn android.net.TetheringManager
-dontwarn android.net.TetheringManager$*
-dontwarn android.net.ITetheringConnector
-dontwarn android.net.ITetheringConnector$*
-dontwarn android.net.TetheringRequestParcel
-dontwarn android.net.IIntResultListener
-dontwarn android.net.IIntResultListener$*
-dontwarn android.os.ServiceManager
-dontwarn dalvik.system.VMRuntime
