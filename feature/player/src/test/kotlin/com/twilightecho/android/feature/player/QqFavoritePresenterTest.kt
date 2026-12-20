package com.twilightecho.android.feature.player

import com.twilightecho.android.coreclient.CoreTrackView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QqFavoritePresenterTest {
    private fun song(mid: String): CoreTrackView {
        val id = "provider://qq/qq%3A$mid"
        return CoreTrackView(id, title = mid, source = id)
    }
    private val a = song("A")
    private val b = song("B")

    @Test fun alreadyLikedCanBeRemovedAndAddedWithoutDuplicateWrites() = runTest {
        val calls = mutableListOf<Boolean?>()
        val presenter = QqFavoritePresenter(backgroundScope, { track, value ->
            assertEquals(a, track)
            calls += value
            value ?: true
        }, { fail(it) })
        presenter.observe(a)
        runCurrent()
        assertEquals(QqFavoriteState(a.id, true), presenter.state.value)
        presenter.toggle(a)
        presenter.toggle(a)
        assertTrue(presenter.state.value.busy)
        runCurrent()
        assertEquals(QqFavoriteState(a.id, false), presenter.state.value)
        presenter.toggle(a)
        runCurrent()
        assertEquals(QqFavoriteState(a.id, true), presenter.state.value)
        assertEquals(listOf(null, false, true), calls)
    }

    @Test fun retriesFailedReadBeforeWritingAndKeepsLastConfirmedLikeOnFailure() = runTest {
        val errors = mutableListOf<String>()
        val calls = mutableListOf<Boolean?>()
        val presenter = QqFavoritePresenter(backgroundScope, { _, value ->
            calls += value
            when (calls.size) {
                1 -> error("读取超时")
                2 -> true
                3 -> error("保存失败")
                else -> value!!
            }
        }, { errors += it })
        presenter.observe(a)
        runCurrent()
        assertTrue(errors.isEmpty())
        presenter.toggle(a)
        runCurrent()
        assertEquals(listOf("保存失败"), errors)
        assertEquals(QqFavoriteState(a.id, true), presenter.state.value)
        presenter.toggle(a)
        runCurrent()
        assertEquals(listOf(null, null, false, false), calls)
        assertEquals(QqFavoriteState(a.id, false), presenter.state.value)
    }

    @Test fun lateResponsesAndWidgetWritesCannotChangeAnotherTrack() = runTest {
        val delayed = CompletableDeferred<Boolean>()
        val presenter = QqFavoritePresenter(backgroundScope, { track, _ ->
            if (track == a) withContext(NonCancellable) { delayed.await() } else false
        }, { fail(it) })
        presenter.observe(a)
        runCurrent()
        presenter.observe(b)
        runCurrent()
        delayed.complete(true)
        runCurrent()
        presenter.changed(a.id, true)
        assertEquals(QqFavoriteState(b.id, false), presenter.state.value)
        presenter.changed(b.id, true)
        assertEquals(QqFavoriteState(b.id, true), presenter.state.value)
        presenter.observe(b.copy(source = "provider://ncm/12"))
        assertEquals(QqFavoriteState(), presenter.state.value)
    }

    @Test fun finishingAWriteAfterSwitchingSongsDoesNotSetTheNewHeart() = runTest {
        val saved = CompletableDeferred<Boolean>()
        val presenter = QqFavoritePresenter(backgroundScope, { _, value ->
            if (value == null) false else saved.await()
        }, { fail(it) })
        presenter.observe(a)
        runCurrent()
        presenter.toggle(a)
        runCurrent()
        presenter.observe(b)
        runCurrent()
        saved.complete(true)
        runCurrent()
        assertEquals(QqFavoriteState(b.id, false), presenter.state.value)
    }
}
