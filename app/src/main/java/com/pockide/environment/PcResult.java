package com.pockide.environment;

import java.io.File;

final class PcResult {
    public final boolean success;
    public final String message;
    public final File apk;          // signed APK, null on failure
    public final long millis;
    public final String notes;      // visible notices (substitutions, skipped items ...), may be empty

    private PcResult(boolean success, String message, File apk, long millis, String notes) {
        this.success = success; this.message = message; this.apk = apk; this.millis = millis;
        this.notes = notes == null ? "" : notes;
    }
    public static PcResult ok(File apk, long millis) { return new PcResult(true, "Success", apk, millis, ""); }
    public static PcResult fail(String message, long millis) { return new PcResult(false, message, null, millis, ""); }
    public PcResult withNotes(String n) { return new PcResult(success, message, apk, millis, n); }
}
