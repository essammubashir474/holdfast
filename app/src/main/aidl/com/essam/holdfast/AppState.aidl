package com.essam.holdfast;

/** One kept app, as the screen shows it. */
parcelable AppState {
    /** Package name, with "@user" behind it for an app in another user space. */
    String key;
    int grip;
    boolean installed;
    boolean alive;
    /** The system will neither freeze nor drop it. */
    boolean held;
    /** A standing connection holds it as well. */
    boolean tied;
    /** Its process exists, but the phone keeps it from running. */
    boolean frozen;
    int processes;
    /** Number of quiet ways to wake it. */
    int routes;
    /** Nothing brings it back. It has to be opened by hand. */
    boolean stuck;
    /** Exempt from Android's battery saving, which the setup sees to. */
    boolean exempt;
    long lastGoneAt;
    String lastCause;
    long lastWokenAt;
    int goneToday;
    int wokenToday;
    /** Time until the next wake-up; -1 while none is planned. */
    long wakeInMs;
    /** Empty, or why it is being left alone. */
    String left;
    int messagesToday;
    int lateToday;
    long medianDelayMs;
}
