package dev.tgclient.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Direction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PerformanceBenchmark {
    @get:Rule
    val benchmark = MacrobenchmarkRule()

    @Test fun startupNone() = startup(CompilationMode.None())
    @Test fun startupBaseline() = startup(CompilationMode.Partial(BaselineProfileMode.Require))
    @Test fun chatScrollNone() = scrollChats(CompilationMode.None())
    @Test fun chatScrollBaseline() = scrollChats(CompilationMode.Partial(BaselineProfileMode.Require))
    @Test fun feedScrollNone() = scrollFeed(CompilationMode.None())
    @Test fun feedScrollBaseline() = scrollFeed(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun startup(mode: CompilationMode) = benchmark.measureRepeated(
        packageName = APP_ID,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = 10,
        setupBlock = { pressHome() }
    ) {
        launchToChats()
    }

    private fun scrollChats(mode: CompilationMode) = benchmark.measureRepeated(
        packageName = APP_ID,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = mode,
        iterations = 5,
        setupBlock = {
            killProcess()
            launchToChats()
        }
    ) {
        fling(CHAT_LIST, Direction.DOWN)
        fling(CHAT_LIST, Direction.UP)
    }

    private fun scrollFeed(mode: CompilationMode) = benchmark.measureRepeated(
        packageName = APP_ID,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = mode,
        iterations = 5,
        setupBlock = {
            killProcess()
            launchToChats()
            openChat(FIRST_CHAT)
        }
    ) {
        repeat(3) { fling(MESSAGE_FEED, Direction.UP) }
        repeat(3) { fling(MESSAGE_FEED, Direction.DOWN) }
    }
}
