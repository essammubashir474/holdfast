package com.essam.holdfast;

import com.essam.holdfast.GuardState;
import com.essam.holdfast.IGuardListener;
import com.essam.holdfast.JournalLine;

/** What the screen may ask of the guard. Only this app can reach it. */
interface IGuard {
    GuardState state();
    void keep(String key, int grip);
    void drop(String key);
    /** What happened since then, newest first. An empty key means every app. */
    List<JournalLine> events(String key, long since, int limit);
    void listen(IGuardListener listener);
    void unlisten(IGuardListener listener);
    /** Looks again now, and forgets that an app was being left alone. */
    void lookNow();
    /** See GuardState.reach, GuardState.noDoze and GuardState.anchor. */
    void setReach(boolean on);
    void setNoDoze(boolean on);
    void setAnchor(boolean on);
    /** Writes a text file about what this phone does to its apps, and tells where it is. Takes seconds. */
    String report();
}
