package com.juwan.platform.foundation.room;

/** 由房间底座通知引擎的离局原因。 */
public enum ForfeitReason {
    ACTIVE_LEAVE,
    GRACE_TIMEOUT,
    ACCOUNT_BANNED,
    USER_MUTED
}
