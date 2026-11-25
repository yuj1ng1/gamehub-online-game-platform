package com.juwan.platform.foundation.room;

/** 初始化成功后提交引擎状态和首阶段任务，首帧由底座按接收者构建。 */
public record GameInitResult(
        Object gameState,
        EngineDispatchResult dispatch,
        Object rematchToken
) {

    public GameInitResult(Object gameState, EngineDispatchResult dispatch) {
        this(gameState, dispatch, null);
    }
}
