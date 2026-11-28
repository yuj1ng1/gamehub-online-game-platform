package com.juwan.platform.foundation.room;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.juwan.platform.common.api.ErrorCode;
import com.juwan.platform.common.exception.BizException;
import com.juwan.platform.common.filter.RateLimiterRegistry;
import com.juwan.platform.common.filter.SensitiveWordDfaFilter;
import com.juwan.platform.foundation.room.RoomService.InviteRoom;
import com.juwan.platform.foundation.room.mapper.MatchSequenceMapper;
import com.juwan.platform.foundation.session.SessionEntry;
import com.juwan.platform.foundation.ws.WsOutboundRouter;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RoomInviteInstanceTest {

    @Test
    void 同一房间码回收重分配后旧实例仍不能免密入座() {
        Clock clock = Clock.systemUTC();
        ObjectMapper json = new ObjectMapper();
        RoomCodePool codes = mock(RoomCodePool.class);
        when(codes.acquire()).thenReturn("123456");
        RoomPool pool = new RoomPool(codes, 50);
        RoomRules.Settings settings = new RoomRules.Settings(
                "测试房间",
                true,
                2,
                java.util.Map.of(),
                null
        );
        GameCatalog.Game game = new GameCatalog.Game(
                GameCode.GOMOKU,
                "五子棋",
                2,
                2,
                GameCatalog.Status.OPEN,
                json.createObjectNode(),
                "",
                ""
        );
        RoomContext old = pool.create(code -> new RoomContext(
                code,
                game,
                settings,
                "112233",
                clock.millis()
        ));
        InviteRoom ticket = new InviteRoom(
                old.roomCode,
                old.roomInstanceId,
                old.gameCode,
                old.gameName
        );

        WsOutboundRouter outbound = mock(WsOutboundRouter.class);
        SensitiveWordDfaFilter filter = new SensitiveWordDfaFilter(List.of());
        AtomicReference<RoomDestroyedEvent> destroyed = new AtomicReference<>();
        RoomService service = new RoomService(
                clock,
                pool,
                new RoomRules(
                        filter,
                        json,
                        false
                ),
                mock(RoomSchedulerRegistry.class),
                new RoomNotifications(clock, outbound),
                mock(GameCatalog.class),
                new MatchNumberAllocator(mock(MatchSequenceMapper.class), clock),
                new RateLimiterRegistry(clock),
                filter,
                (ApplicationEventPublisher) event -> destroyed.set((RoomDestroyedEvent) event),
                List.of()
        );
        service.dismiss(
                old.roomCode,
                old.roomInstanceId,
                "房间实例测试",
                room -> assertThat(room.roomInstanceId()).isEqualTo(old.roomInstanceId)
        );
        RoomContext current = pool.create(code -> new RoomContext(
                code,
                game,
                settings,
                "332211",
                clock.millis()
        ));
        assertThat(destroyed.get().roomInstanceId()).isEqualTo(old.roomInstanceId);
        assertThat(current.roomCode).isEqualTo(old.roomCode);
        assertThat(current.roomInstanceId).isNotEqualTo(old.roomInstanceId);
        assertThatExceptionOfType(BizException.class)
                .isThrownBy(() -> service.dismiss(
                        old.roomCode,
                        old.roomInstanceId,
                        "复用房间码测试",
                        room -> { throw new AssertionError("新房间不能被旧操作解散"); }
                ))
                .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ROOM_NOT_FOUND));

        SessionEntry target = mock(SessionEntry.class);
        Runnable consume = mock(Runnable.class);
        assertThatExceptionOfType(BizException.class)
                .isThrownBy(() -> service.acceptInvite(
                        target,
                        ticket,
                        77L,
                        () -> { throw new AssertionError("旧实例不能进入验票流程"); },
                        consume
                ))
                .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVITE_INVALID_OR_EXPIRED));
        verifyNoInteractions(target, consume);
        assertThat(current.seats).isEmpty();
    }
}
