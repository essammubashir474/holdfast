package com.essam.holdfast;

import com.essam.holdfast.AppState;

parcelable GuardState {
    long runningSince;
    /** The system lets us see the process list. */
    boolean canLook;
    /** The system lets us pin processes. */
    boolean canPin;
    /** The system tells us at once when something changes. */
    boolean canWatch;
    String trouble;
    boolean listening;

    /** Google's connection for push messages: 0 not known, 1 down, 2 up. */
    int line;
    /** -1 when not known. */
    long lineUpForMs;
    /** In the last 24 hours; -1 when Play services keeps no record. */
    int lineDrops;
    int lineDelayed;

    /** Apps that are not kept are woken when the phone has silenced them. */
    boolean reach;
    /** Silenced apps that can only be woken by opening them. */
    List<String> silenced;
    /** The phone may not hold back less urgent messages while it lies still. */
    boolean noDoze;
    /** This phone can be told so. */
    boolean canNoDoze;
    /** This phone can tell whether it has frozen an app. */
    boolean canSeeFrost;
    /** The guard stands on an accessibility service, for a higher rank. */
    boolean anchor;

    List<AppState> apps;
}
