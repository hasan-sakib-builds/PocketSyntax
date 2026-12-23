package com.pockide.environment;

interface PcLog {
    void d(String tag, String message);
    void w(String tag, String message);
    void e(String tag, String message);
    /** Short status line for the UI, e.g. "AAPT2 > Linking resources". */
    void progress(String message);
}
