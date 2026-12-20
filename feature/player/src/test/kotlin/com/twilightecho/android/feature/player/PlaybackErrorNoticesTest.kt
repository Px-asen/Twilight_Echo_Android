package com.twilightecho.android.feature.player

import com.twilightecho.android.coreclient.CorePlaybackView
import com.twilightecho.android.coreclient.CoreSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackErrorNoticesTest {
    private val playing = CoreSnapshot(epoch = "one", sequence = 1, playback = CorePlaybackView(state = "playing"))
    private val mismatch = playing.copy(error = "afterglow_requires_mappable_current_track")
    private val conflict = playing.copy(error = "Session store revision conflict")
    private var diagnostics = 0
    private val notices = PlaybackErrorNotices { diagnostics++ }

    @Test fun progressAndQueueRefreshCannotRedisplayADismissedError() {
        assertEquals(conflict.error, notices.next("0:one", conflict))
        repeat(12) { i ->
            assertNull(notices.next("0:one", conflict.copy(sequence = i + 2L)))
        }
        assertNull(notices.next("0:one", playing))
        assertEquals(conflict.error, notices.next("0:one", conflict))
        assertEquals(conflict.error, notices.next("1:one", conflict))
        assertEquals("音频设备不可用", notices.next("1:one", playing.copy(error = "音频设备不可用")))
    }

    @Test fun mappingWarningsAreLoggedOnceAndOnlyInterruptWhenPlaybackStops() {
        repeat(12) { assertNull(notices.next("0:one", mismatch)) }
        assertEquals(1, diagnostics)
        val stopped = mismatch.copy(playback = CorePlaybackView(state = "stopped"))
        val warning = requireNotNull(notices.next("0:one", stopped))
        assertEquals("当前歌曲与播放队列不同步，请重新选择歌曲", playbackErrorMessage(warning))
        assertNull(notices.next("0:one", mismatch))
        assertNull(notices.next("0:one", stopped))
        assertNull(notices.next("0:one", playing))
        assertNull(notices.next("0:one", mismatch))
        assertEquals(2, diagnostics)
    }

    @Test fun saveConflictsHaveAReadableMessageButOtherFailuresKeepTheirDetails() {
        val text = playbackErrorMessage(requireNotNull(conflict.error))
        assertEquals("播放进度未能保存，重新打开应用后可能从上次保存的位置继续播放", text)
        assertEquals(text, playbackErrorMessage("Session store CAS conflict"))
        assertEquals("设备连接失败", playbackErrorMessage("设备连接失败"))
    }
}
