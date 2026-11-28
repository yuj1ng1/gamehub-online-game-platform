package com.juwan.platform.foundation.room;

import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 注册最多 50 个实例，建房申请与房间初始化作为一次分配。 */
@Component
public class RoomPool {

    private static final int MAX_CAPACITY = 50;
    private static final Pattern ROOM_CODE = Pattern.compile("[1-9][0-9]{5}");

    private final RoomCodePool codes;
    private final int capacity;
    private final ConcurrentHashMap<String, RoomContext> rooms = new ConcurrentHashMap<>();

    public RoomPool(
            RoomCodePool codes,
            @Value("${app.max-rooms:50}") int capacity
    ) {
        if (capacity < 1 || capacity > MAX_CAPACITY) {
            throw new IllegalArgumentException("app.max-rooms 须在 1~50 之间");
        }
        this.codes = codes;
        this.capacity = capacity;
    }

    synchronized RoomContext create(Function<String, RoomContext> initializer) {
        if (rooms.size() >= capacity) {
            throw new BizException(ErrorCode.ROOM_CAPACITY_FULL);
        }

        String code = codes.acquire();
        try {
            RoomContext room = initializer.apply(code);
            rooms.put(code, room);
            return room;
        } catch (RuntimeException exception) {
            codes.recycle(code);
            throw exception;
        }
    }

    RoomContext require(String roomCode) {
        if (roomCode == null || !ROOM_CODE.matcher(roomCode).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "房间码须为六位数字且首位非零");
        }
        RoomContext room = rooms.get(roomCode);
        if (room == null) {
            throw new BizException(ErrorCode.ROOM_NOT_FOUND);
        }
        return room;
    }

    RoomContext find(String roomCode) {
        return rooms.get(roomCode);
    }

    List<RoomContext> snapshot() {
        return List.copyOf(rooms.values());
    }

    void retire(RoomContext room, Runnable cancelTasks) {
        room.requireLock();
        if (rooms.remove(room.roomCode, room)) {
            cancelTasks.run();
            codes.recycle(room.roomCode);
        }
    }
}
