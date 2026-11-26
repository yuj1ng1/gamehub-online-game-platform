package com.juwan.platform.game;

import com.juwan.platform.game.drawguess.DrawGuessEngine;
import com.juwan.platform.game.gomoku.GomokuEngine;
import com.juwan.platform.game.minesweeper.MinesweeperEngine;
import com.juwan.platform.game.undercover.UndercoverEngine;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** 同时检查引擎源文件和编译输出，覆盖普通导入、全限定引用和生成的字节码依赖。 */
class GameArchitectureTest {

    private static final Path GAME_PACKAGE = Path.of("com", "juwan", "platform", "game");
    private static final Pattern FORBIDDEN = Pattern.compile(
            "org[./]springframework[./]web[./]socket[./]|com[./]juwan[./]platform[./]foundation[./]ws[./]"
                    + "|[./]mapper[./]"
    );

    @Test
    void 所有游戏源文件和字节码均不依赖WebSocket或Mapper() throws Exception {
        Path source = Path.of("src", "main", "java").resolve(GAME_PACKAGE);
        Path classes = Path.of(GomokuEngine.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .resolve(GAME_PACKAGE);
        for (Class<?> engine : List.of(
                GomokuEngine.class,
                DrawGuessEngine.class,
                UndercoverEngine.class,
                MinesweeperEngine.class
        )) {
            String gamePackage = engine.getPackageName().substring("com.juwan.platform.game.".length());
            assertThat(source.resolve(gamePackage)).isDirectory();
            assertThat(classes.resolve(gamePackage).resolve(engine.getSimpleName() + ".class")).isRegularFile();
        }
        verify(source, ".java");
        verify(classes, ".class");
    }

    private void verify(Path root, String suffix) throws IOException {
        try (var walk = Files.walk(root)) {
            var files = walk.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(suffix)).toList();
            assertThat(files).as("需要扫描的文件 %s", root).isNotEmpty();
            for (Path path : files) {
                String source = new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1);
                assertThat(FORBIDDEN.matcher(source).find()).as("%s 的依赖", path).isFalse();
            }
        }
    }
}
