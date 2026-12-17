# Called from libtunnl.so by name (JNI): keep the native bridge and its callbacks.
-keep class com.itsash.tunnl.Engine { *; }
-keep interface com.itsash.tunnl.Engine$Host { *; }
-keep class * implements com.itsash.tunnl.Engine$Host {
    public boolean protect(int);
    public int establish(java.lang.String);
    public java.lang.String[] localNetworks(boolean);
    public void onEvent(java.lang.String, java.lang.String, boolean, boolean);
    public void onLog(java.lang.String);
}
