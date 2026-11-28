package com.twilightecho.android.ui.components

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TwilightIconsTest {
    private val allIcons: Map<String, ImageVector> = mapOf(
        "Sleep" to TwilightIcons.Sleep,
        "Play" to TwilightIcons.Play,
        "Pause" to TwilightIcons.Pause,
        "SkipPrevious" to TwilightIcons.SkipPrevious,
        "SkipNext" to TwilightIcons.SkipNext,
        "HeartOutline" to TwilightIcons.HeartOutline,
        "HeartFilled" to TwilightIcons.HeartFilled,
        "Bookmark" to TwilightIcons.Bookmark,
        "BookmarkFilled" to TwilightIcons.BookmarkFilled,
        "Queue" to TwilightIcons.Queue,
        "Equalizer" to TwilightIcons.Equalizer,
        "Library" to TwilightIcons.Library,
        "LibraryFilled" to TwilightIcons.LibraryFilled,
        "RepeatSequence" to TwilightIcons.RepeatSequence,
        "RepeatAll" to TwilightIcons.RepeatAll,
        "RepeatOne" to TwilightIcons.RepeatOne,
        "Shuffle" to TwilightIcons.Shuffle,
        "Search" to TwilightIcons.Search,
        "SearchFilled" to TwilightIcons.SearchFilled,
        "MusicNote" to TwilightIcons.MusicNote,
        "AlbumDisc" to TwilightIcons.AlbumDisc,
        "ArtistMic" to TwilightIcons.ArtistMic,
        "RadarScan" to TwilightIcons.RadarScan,
        "SignalWave" to TwilightIcons.SignalWave,
        "Close" to TwilightIcons.Close,
        "Plus" to TwilightIcons.Plus,
        "Trash" to TwilightIcons.Trash,
        "Home" to TwilightIcons.Home,
        "HomeFilled" to TwilightIcons.HomeFilled,
        "Settings" to TwilightIcons.Settings,
        "SettingsFilled" to TwilightIcons.SettingsFilled,
        "ChevronDown" to TwilightIcons.ChevronDown,
        "Sparkles" to TwilightIcons.Sparkles,
        "SparklesFilled" to TwilightIcons.SparklesFilled,
        "ArrowBack" to TwilightIcons.ArrowBack,
        "ArrowRight" to TwilightIcons.ArrowRight,
        "More" to TwilightIcons.More,
        "Computer" to TwilightIcons.Computer,
        "Phone" to TwilightIcons.Phone,
        "Speaker" to TwilightIcons.Speaker,
        "SpeakerFilled" to TwilightIcons.SpeakerFilled,
        "Link" to TwilightIcons.Link,
        "Unlink" to TwilightIcons.Unlink,
        "Handoff" to TwilightIcons.Handoff,
        "Info" to TwilightIcons.Info,
        "InfoFilled" to TwilightIcons.InfoFilled,
        "PlayNext" to TwilightIcons.PlayNext,
        "PlaylistAdd" to TwilightIcons.PlaylistAdd,
        "Reset" to TwilightIcons.Reset,
        "Folder" to TwilightIcons.Folder,
        "FolderFilled" to TwilightIcons.FolderFilled,
        "Genre" to TwilightIcons.Genre,
        "DragHandle" to TwilightIcons.DragHandle,
        "Edit" to TwilightIcons.Edit,
        "Download" to TwilightIcons.Download,
        "DownloadDone" to TwilightIcons.DownloadDone,
        "Cast" to TwilightIcons.Cast,
        "Output" to TwilightIcons.Output,
        "Sort" to TwilightIcons.Sort,
        "FilterList" to TwilightIcons.FilterList,
        "Check" to TwilightIcons.Check,
        "Star" to TwilightIcons.Star,
        "StarFilled" to TwilightIcons.StarFilled,
        "StarHalf" to TwilightIcons.StarHalf,
        "Bluetooth" to TwilightIcons.Bluetooth,
        "Usb" to TwilightIcons.Usb,
        "Schedule" to TwilightIcons.Schedule,
        "Lyrics" to TwilightIcons.Lyrics,
        "Warning" to TwilightIcons.Warning
    )

    @Test
    fun allIconsUseUnifiedMaterialSymbolsRoundedGeometry() {
        for ((name, vector) in allIcons) {
            assertEquals("$name defaultWidth", 24.dp, vector.defaultWidth)
            assertEquals("$name defaultHeight", 24.dp, vector.defaultHeight)
            assertEquals("$name viewportWidth", 960f, vector.viewportWidth)
            assertEquals("$name viewportHeight", 960f, vector.viewportHeight)
            assertTrue("$name root has children", vector.root.size > 0)
        }
    }

    @Test
    fun outlineAndFilledPairsAreDistinct() {
        val pairs = listOf(
            TwilightIcons.HeartOutline to TwilightIcons.HeartFilled,
            TwilightIcons.Bookmark to TwilightIcons.BookmarkFilled,
            TwilightIcons.Home to TwilightIcons.HomeFilled,
            TwilightIcons.Library to TwilightIcons.LibraryFilled,
            TwilightIcons.Search to TwilightIcons.SearchFilled,
            TwilightIcons.Speaker to TwilightIcons.SpeakerFilled,
            TwilightIcons.Settings to TwilightIcons.SettingsFilled,
            TwilightIcons.Info to TwilightIcons.InfoFilled,
            TwilightIcons.Sparkles to TwilightIcons.SparklesFilled,
            TwilightIcons.Folder to TwilightIcons.FolderFilled,
            TwilightIcons.Star to TwilightIcons.StarFilled
        )
        for ((outline, filled) in pairs) {
            assertNotEquals(outline, filled)
        }
    }
}
