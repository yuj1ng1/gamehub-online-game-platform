package com.juwan.platform.foundation.room;

import java.util.UUID;

/** 房间实例回收前同步发布，监听器不得在此回调中反向获取身份锁。 */
public record RoomDestroyedEvent(UUID roomInstanceId) {
}
