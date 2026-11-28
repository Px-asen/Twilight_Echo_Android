package com.twilightecho.android.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.unit.dp

/**
 * Unified Google Material Symbols Rounded (Apache-2.0) vector icon set, imported as native
 * Compose `ImageVector`s on the 960x960 Material Symbols Rounded coordinate system.
 * Original playback SVGs live in `ui/icons/material-symbols-rounded`.
 */
object TwilightIcons {
    val Sleep: ImageVector by lazy {
        roundedSymbol(
            "TwilightSleep",
            "M480-120q-150 0-255-105T120-480q0-150 105-255t255-105q14 0 27.5 1t26.5 3q-41 29-65.5 75.5T444-660q0 90 63 153t153 63q55 0 101-24.5t75-65.5q2 13 3 26.5t1 27.5q0 150-105 255T480-120Zm0-80q88 0 158-48.5T740-375q-20 5-40 8t-40 3q-123 0-209.5-86.5T364-660q0-20 3-40t8-40q-78 32-126.5 102T200-480q0 116 82 198t198 82Zm-10-270Z"
        )
    }

    val Play: ImageVector by lazy {
        roundedSymbol(
            "TwilightPlay",
            "M320-273v-414q0-17 12-28.5t28-11.5q5 0 10.5 1.5T381-721l326 207q9 6 13.5 15t4.5 19q0 10-4.5 19T707-446L381-239q-5 3-10.5 4.5T360-233q-16 0-28-11.5T320-273Z"
        )
    }

    val Pause: ImageVector by lazy {
        roundedSymbol(
            "TwilightPause",
            "M640-200q-33 0-56.5-23.5T560-280v-400q0-33 23.5-56.5T640-760q33 0 56.5 23.5T720-680v400q0 33-23.5 56.5T640-200Zm-320 0q-33 0-56.5-23.5T240-280v-400q0-33 23.5-56.5T320-760q33 0 56.5 23.5T400-680v400q0 33-23.5 56.5T320-200Z"
        )
    }

    val SkipPrevious: ImageVector by lazy {
        roundedSymbol(
            "TwilightSkipPrevious",
            "M220-280v-400q0-17 11.5-28.5T260-720q17 0 28.5 11.5T300-680v400q0 17-11.5 28.5T260-240q-17 0-28.5-11.5T220-280Zm458-1L430-447q-9-6-13.5-14.5T412-480q0-10 4.5-18.5T430-513l248-166q5-4 11-5t11-1q16 0 28 11t12 29v330q0 18-12 29t-28 11q-5 0-11-1t-11-5Z"
        )
    }

    val SkipNext: ImageVector by lazy {
        roundedSymbol(
            "TwilightSkipNext",
            "M660-280v-400q0-17 11.5-28.5T700-720q17 0 28.5 11.5T740-680v400q0 17-11.5 28.5T700-240q-17 0-28.5-11.5T660-280Zm-440-35v-330q0-18 12-29t28-11q5 0 11 1t11 5l248 166q9 6 13.5 14.5T548-480q0 10-4.5 18.5T530-447L282-281q-5 4-11 5t-11 1q-16 0-28-11t-12-29Z"
        )
    }

    val HeartOutline: ImageVector by lazy {
        roundedSymbol(
            "TwilightHeartOutline",
            "M480-147q-14 0-28.5-5T426-168l-69-63q-106-97-191.5-192.5T80-634q0-94 63-157t157-63q53 0 100 22.5t80 61.5q33-39 80-61.5T660-854q94 0 157 63t63 157q0 115-85 211T602-230l-68 62q-11 11-25.5 16t-28.5 5Zm-38-543q-29-41-62-62.5T300-774q-60 0-100 40t-40 100q0 45 27 96.5t68.5 103.5q41.5 52 93.5 102t103 96l28 26 28-26q51-46 103-96t93.5-102q41.5-52 68.5-103.5T800-634q0-60-40-100t-100-40q-47 0-80 21.5T518-690q-6 10-16.5 15t-21.5 5q-11 0-21.5-5T442-690Zm38 140Z"
        )
    }

    val HeartFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightHeartFilled",
            "M480-147q-14 0-28.5-5T426-168l-69-63q-106-97-191.5-192.5T80-634q0-94 63-157t157-63q53 0 100 22.5t80 61.5q33-39 80-61.5T660-854q94 0 157 63t63 157q0 115-85 211T602-230l-68 62q-11 11-25.5 16t-28.5 5Z"
        )
    }

    val Bookmark: ImageVector by lazy {
        roundedSymbol(
            "TwilightBookmark",
            "M200-120v-640q0-33 23.5-56.5T280-840h400q33 0 56.5 23.5T760-760v640l-280-120-280 120Zm80-122 200-86 200 86v-518H280v518Zm0-518h400-400Z"
        )
    }

    val BookmarkFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightBookmarkFilled",
            "M200-120v-640q0-33 23.5-56.5T280-840h400q33 0 56.5 23.5T760-760v640l-280-120-280 120Z"
        )
    }

    val Queue: ImageVector by lazy {
        roundedSymbol(
            "TwilightQueue",
            "M640-160q-50 0-85-35t-35-85q0-50 35-85t85-35q11 0 21 1.5t19 6.5v-288q0-17 11.5-28.5T720-720h120q17 0 28.5 11.5T880-680q0 17-11.5 28.5T840-640h-80v360q0 50-35 85t-85 35ZM160-320q-17 0-28.5-11.5T120-360q0-17 11.5-28.5T160-400h240q17 0 28.5 11.5T440-360q0 17-11.5 28.5T400-320H160Zm0-160q-17 0-28.5-11.5T120-520q0-17 11.5-28.5T160-560h400q17 0 28.5 11.5T600-520q0 17-11.5 28.5T560-480H160Zm0-160q-17 0-28.5-11.5T120-680q0-17 11.5-28.5T160-720h400q17 0 28.5 11.5T600-680q0 17-11.5 28.5T560-640H160Z"
        )
    }

    val Equalizer: ImageVector by lazy {
        roundedSymbol(
            "TwilightEqualizer",
            "M440-120v-240h80v80h320v80H520v80h-80Zm-320-80v-80h240v80H120Zm160-160v-80H120v-80h160v-80h80v240h-80Zm160-80v-80h400v80H440Zm160-160v-240h80v80h160v80H680v80h-80Zm-480-80v-80h400v80H120Z"
        )
    }

    val Library: ImageVector by lazy {
        roundedSymbol(
            "TwilightLibrary",
            "M480-360q50 0 85-35t35-85v-160h120v-80H560v174q-17-12-37-19t-43-7q-50 0-85 35t-35 85q0 50 35 85t85 35Zm-160 120q-33 0-56.5-23.5T240-320v-480q0-33 23.5-56.5T320-880h480q33 0 56.5 23.5T880-800v480q0 33-23.5 56.5T800-240H320Zm0-80h480v-480H320v480ZM160-80q-33 0-56.5-23.5T80-160v-560h80v560h560v80H160Zm160-720v480-480Z"
        )
    }

    val LibraryFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightLibraryFilled",
            "M480-360q50 0 85-35t35-85v-160h120v-80H560v174q-17-12-37-19t-43-7q-50 0-85 35t-35 85q0 50 35 85t85 35Zm-160 120q-33 0-56.5-23.5T240-320v-480q0-33 23.5-56.5T320-880h480q33 0 56.5 23.5T880-800v480q0 33-23.5 56.5T800-240H320ZM160-80q-33 0-56.5-23.5T80-160v-560h80v560h560v80H160Z"
        )
    }

    val RepeatSequence: ImageVector by lazy {
        roundedSymbol(
            "TwilightRepeatSequence",
            "M160-320q-17 0-28.5-11.5T120-360q0-17 11.5-28.5T160-400h240q17 0 28.5 11.5T440-360q0 17-11.5 28.5T400-320H160Zm0-160q-17 0-28.5-11.5T120-520q0-17 11.5-28.5T160-560h400q17 0 28.5 11.5T600-520q0 17-11.5 28.5T560-480H160Zm0-160q-17 0-28.5-11.5T120-680q0-17 11.5-28.5T160-720h400q17 0 28.5 11.5T600-680q0 17-11.5 28.5T560-640H160Zm511 499q-5 3-10 3t-10-2q-5-2-8-6.5t-3-10.5v-246q0-6 3-10.5t8-6.5q5-2 10-2t10 3l184 122q5 3 7 7.5t2 9.5q0 5-2 9.5t-7 7.5L671-141Z"
        )
    }

    val RepeatAll: ImageVector by lazy {
        roundedSymbol(
            "TwilightRepeatAll",
            "m274-200 34 34q12 12 11.5 28T308-110q-12 12-28.5 12.5T251-109L148-212q-6-6-8.5-13t-2.5-15q0-8 2.5-15t8.5-13l103-103q12-12 28.5-11.5T308-370q11 12 11.5 28T308-314l-34 34h406v-120q0-17 11.5-28.5T720-440q17 0 28.5 11.5T760-400v120q0 33-23.5 56.5T680-200H274Zm412-480H280v120q0 17-11.5 28.5T240-520q-17 0-28.5-11.5T200-560v-120q0-33 23.5-56.5T280-760h406l-34-34q-12-12-11.5-28t11.5-28q12-12 28.5-12.5T709-851l103 103q6 6 8.5 13t2.5 15q0 8-2.5 15t-8.5 13L709-589q-12 12-28.5 11.5T652-590q-11-12-11.5-28t11.5-28l34-34Z"
        )
    }

    val RepeatOne: ImageVector by lazy {
        roundedSymbol(
            "TwilightRepeatOne",
            "M460-540h-30q-13 0-21.5-8.5T400-570q0-13 8.5-21.5T430-600h50q17 0 28.5 11.5T520-560v170q0 13-8.5 21.5T490-360q-13 0-21.5-8.5T460-390v-150ZM274-200l34 34q12 12 11.5 28T308-110q-12 12-28.5 12.5T251-109L148-212q-6-6-8.5-13t-2.5-15q0-8 2.5-15t8.5-13l103-103q12-12 28.5-11.5T308-370q11 12 11.5 28T308-314l-34 34h406v-120q0-17 11.5-28.5T720-440q17 0 28.5 11.5T760-400v120q0 33-23.5 56.5T680-200H274Zm412-480H280v120q0 17-11.5 28.5T240-520q-17 0-28.5-11.5T200-560v-120q0-33 23.5-56.5T280-760h406l-34-34q-12-12-11.5-28t11.5-28q12-12 28.5-12.5T709-851l103 103q6 6 8.5 13t2.5 15q0 8-2.5 15t-8.5 13L709-589q-12 12-28.5 11.5T652-590q-11-12-11.5-28t11.5-28l34-34Z"
        )
    }

    val Shuffle: ImageVector by lazy {
        roundedSymbol(
            "TwilightShuffle",
            "M600-160q-17 0-28.5-11.5T560-200q0-17 11.5-28.5T600-240h64l-99-99q-12-12-11.5-28.5T566-396q12-12 28.5-12t28.5 12l97 98v-62q0-17 11.5-28.5T760-400q17 0 28.5 11.5T800-360v160q0 17-11.5 28.5T760-160H600Zm-428-12q-11-11-11-28t11-28l492-492h-64q-17 0-28.5-11.5T560-760q0-17 11.5-28.5T600-800h160q17 0 28.5 11.5T800-760v160q0 17-11.5 28.5T760-560q-17 0-28.5-11.5T720-600v-64L228-172q-11 11-28 11t-28-11Zm-1-560q-11-11-11-28t11-28q11-11 27.5-11t28.5 11l168 167q11 11 11.5 27.5T395-565q-11 11-28 11t-28-11L171-732Z"
        )
    }

    val Search: ImageVector by lazy {
        roundedSymbol(
            "TwilightSearch",
            "M380-320q-109 0-184.5-75.5T120-580q0-109 75.5-184.5T380-840q109 0 184.5 75.5T640-580q0 44-14 83t-38 69l224 224q11 11 11 28t-11 28q-11 11-28 11t-28-11L532-372q-30 24-69 38t-83 14Zm0-80q75 0 127.5-52.5T560-580q0-75-52.5-127.5T380-760q-75 0-127.5 52.5T200-580q0 75 52.5 127.5T380-400Z"
        )
    }

    val SearchFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightSearchFilled",
            "M380-300q-116 0-198-82t-82-198q0-116 82-198t198-82q116 0 198 82t82 198q0 46-13.5 87.5T609-416l207 207q14 14 14 35t-14 35q-14 14-35 14t-35-14L539-346q-35 22-75.5 34T380-300Zm0-100q75 0 127.5-52.5T560-580q0-75-52.5-127.5T380-760q-75 0-127.5 52.5T200-580q0 75 52.5 127.5T380-400Z"
        )
    }

    val MusicNote: ImageVector by lazy {
        roundedSymbol(
            "TwilightMusicNote",
            "M400-120q-66 0-113-47t-47-113q0-66 47-113t113-47q23 0 42.5 5.5T480-418v-422h240v160H560v400q0 66-47 113t-113 47Z"
        )
    }

    val AlbumDisc: ImageVector by lazy {
        roundedSymbol(
            "TwilightAlbumDisc",
            "M480-400q33 0 56.5-23.5T560-480q0-33-23.5-56.5T480-560q-33 0-56.5 23.5T400-480q0 33 23.5 56.5T480-400Zm0 320q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Zm0-320Z"
        )
    }

    val ArtistMic: ImageVector by lazy {
        roundedSymbol(
            "TwilightArtistMic",
            "M480-400q-50 0-85-35t-35-85v-240q0-50 35-85t85-35q50 0 85 35t35 85v240q0 50-35 85t-85 35Zm-40 280v-123q-104-14-172-93t-68-184h80q0 83 58.5 141.5T480-320q83 0 141.5-58.5T680-520h80q0 105-68 184t-172 93v123h-80Zm40-360q17 0 28.5-11.5T520-520v-240q0-17-11.5-28.5T480-800q-17 0-28.5 11.5T440-760v240q0 17 11.5 28.5T480-480Z"
        )
    }

    val RadarScan: ImageVector by lazy {
        roundedSymbol(
            "TwilightRadarScan",
            "M480-80q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-54-17.5-103.5T731-672L535-476q2 10 3.5 20.5T540-434q0 25-17.5 42.5T480-374q-25 0-42.5-17.5T420-434q0-25 17.5-42.5T480-494q11 0 21 3t19 9l153-153q-42-46-95.5-71.5T466-732v82h-80v-112q-99 20-162.5 98T160-480q0 134 93 227t227 93Zm0-160q-66 0-113-47t-47-113q0-66 47-113t113-47v80q-33 0-56.5 23.5T400-480q0 33 23.5 56.5T480-400q33 0 56.5-23.5T560-480h80q0 66-47 113t-113 47Z"
        )
    }

    val SignalWave: ImageVector by lazy {
        roundedSymbol(
            "TwilightSignalWave",
            "M280-240v-480h80v480h-80Zm160 120v-720h80v720h-80Zm-320-240v-240h80v240h-80Zm480 120v-480h80v480h-80Zm160-120v-240h80v240h-80Z"
        )
    }

    val Close: ImageVector by lazy {
        roundedSymbol(
            "TwilightClose",
            "M480-424 284-228q-11 11-28 11t-28-11q-11-11-11-28t11-28l196-196-196-196q-11-11-11-28t11-28q11-11 28-11t28 11l196 196 196-196q11-11 28-11t28 11q11 11 11 28t-11 28L536-480l196 196q11 11 11 28t-11 28q-11 11-28 11t-28-11L480-424Z"
        )
    }

    val Plus: ImageVector by lazy {
        roundedSymbol(
            "TwilightPlus",
            "M440-440H240q-17 0-28.5-11.5T200-480q0-17 11.5-28.5T240-520h200v-200q0-17 11.5-28.5T480-760q17 0 28.5 11.5T520-720v200h200q17 0 28.5 11.5T760-480q0 17-11.5 28.5T720-440H520v200q0 17-11.5 28.5T480-200q-17 0-28.5-11.5T440-240v-200Z"
        )
    }

    val Trash: ImageVector by lazy {
        roundedSymbol(
            "TwilightTrash",
            "M280-120q-33 0-56.5-23.5T200-200v-520h-40v-80h200v-40h240v40h200v80h-40v520q0 33-23.5 56.5T680-120H280Zm400-600H280v520h400v-520ZM360-280h80v-360h-80v360Zm160 0h80v-360h-80v360ZM280-720v520-520Z"
        )
    }

    val Home: ImageVector by lazy {
        roundedSymbol(
            "TwilightHome",
            "M240-200h120v-240h240v240h120v-360L480-740 240-560v360Zm-80 80v-480l320-240 320 240v480H520v-240h-80v240H160Zm320-350Z"
        )
    }

    val HomeFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightHomeFilled",
            "M160-120v-480l320-240 320 240v480H560v-280H400v280H160Z"
        )
    }

    val Settings: ImageVector by lazy {
        roundedSymbol(
            "TwilightSettings",
            "m370-80-16-128q-13-5-24.5-12T307-235l-119 50L78-375l103-78q-1-7-1-13.5v-27q0-6.5 1-13.5L78-585l110-190 119 50q11-8 23-15t24-12l16-128h220l16 128q13 5 24.5 12t22.5 15l119-50 110 190-103 78q1 7 1 13.5v27q0 6.5-2 13.5l103 78-110 190-118-50q-11 8-23 15t-24 12L590-80H370Zm70-80h79l14-106q31-8 57.5-23.5T639-327l99 41 39-68-86-65q5-14 7-29.5t2-31.5q0-16-2-31.5t-7-29.5l86-65-39-68-99 42q-22-23-48.5-38.5T533-694l-13-106h-79l-14 106q-31 8-57.5 23.5T321-633l-99-41-39 68 86 64q-5 15-7 30t-2 32q0 16 2 31t7 30l-86 65 39 68 99-42q22 23 48.5 38.5T427-266l13 106Zm42-180q58 0 99-41t41-99q0-58-41-99t-99-41q-59 0-99.5 41T342-480q0 58 40.5 99t99.5 41Zm-2-140Z"
        )
    }

    val SettingsFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightSettingsFilled",
            "m370-80-16-128q-13-5-24.5-12T307-235l-119 50L78-375l103-78q-1-7-1-13.5v-27q0-6.5 1-13.5L78-585l110-190 119 50q11-8 23-15t24-12l16-128h220l16 128q13 5 24.5 12t22.5 15l119-50 110 190-103 78q1 7 1 13.5v27q0 6.5-2 13.5l103 78-110 190-118-50q-11 8-23 15t-24 12L590-80H370Zm112-260q58 0 99-41t41-99q0-58-41-99t-99-41q-59 0-99.5 41T342-480q0 58 40.5 99t99.5 41Z"
        )
    }

    val ChevronDown: ImageVector by lazy {
        roundedSymbol(
            "TwilightChevronDown",
            "M480-361q-8 0-15-2.5t-13-8.5L268-556q-11-11-11-28t11-28q11-11 28-11t28 11l156 156 156-156q11-11 28-11t28 11q11 11 11 28t-11 28L508-372q-6 6-13 8.5t-15 2.5Z"
        )
    }

    val Sparkles: ImageVector by lazy {
        roundedSymbol(
            "TwilightSparkles",
            "m440-262 56-124 124-56-124-56-56-124-56 124-124 56 124 56 56 124Zm0 102-88-194-194-88 194-88 88-194 88 194 194 88-194 88-88 194Zm320-480-40-90-90-40 90-40 40-90 40 90 90 40-90 40-40 90Z"
        )
    }

    val SparklesFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightSparklesFilled",
            "M440-160 352-354 158-442l194-88 88-194 88 194 194 88-194 88-88 194Zm320-480-40-90-90-40 90-40 40-90 40 90 90 40-90 40-40 90Z"
        )
    }

    val ArrowBack: ImageVector by lazy {
        roundedSymbol(
            "ArrowBack",
            "m313-440 224 224q11 11 11 28t-11 28q-11 11-28 11t-28-11L188-452q-12-12-12-28t12-28l293-292q11-11 28-11t28 11q11 11 11 28t-11 28L313-520h487q17 0 28.5 11.5T840-480q0 17-11.5 28.5T800-440H313Z"
        )
    }

    val ArrowRight: ImageVector by lazy {
        roundedSymbol(
            "ArrowRight",
            "M504-480 320-664q-11-11-11-28t11-28q11-11 28-11t28 11l212 212q12 12 12 28t-12 28L376-240q-11 11-28 11t-28-11q-11-11-11-28t11-28l184-184Z"
        )
    }

    val More: ImageVector by lazy {
        roundedSymbol(
            "More",
            "M240-400q-33 0-56.5-23.5T160-480q0-33 23.5-56.5T240-560q33 0 56.5 23.5T320-480q0 33-23.5 56.5T240-400Zm240 0q-33 0-56.5-23.5T400-480q0-33 23.5-56.5T480-560q33 0 56.5 23.5T560-480q0 33-23.5 56.5T480-400Zm240 0q-33 0-56.5-23.5T640-480q0-33 23.5-56.5T720-560q33 0 56.5 23.5T800-480q0 33-23.5 56.5T720-400Z"
        )
    }

    val Computer: ImageVector by lazy {
        roundedSymbol(
            "Computer",
            "M160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800h640q33 0 56.5 23.5T880-720v480q0 33-23.5 56.5T800-160H160Zm0-80h640v-480H160v480Zm0 0v-480 480ZM80-80q-17 0-28.5-11.5T40-120q0-17 11.5-28.5T80-160h800q17 0 28.5 11.5T920-120q0 17-11.5 28.5T880-80H80Z"
        )
    }

    val Phone: ImageVector by lazy {
        roundedSymbol(
            "Phone",
            "M280-40q-33 0-56.5-23.5T200-120v-720q0-33 23.5-56.5T280-920h400q33 0 56.5 23.5T760-840v720q0 33-23.5 56.5T680-40H280Zm0-120v40h400v-40H280Zm0-80h400v-480H280v480Zm0-560h400v-40H280v40Zm0 0v-40 40Zm0 640v40-40Z"
        )
    }

    val Speaker: ImageVector by lazy {
        roundedSymbol(
            "Speaker",
            "M560-131v-82q90-26 145-100t55-168q0-94-55-168T560-749v-82q124 28 202 125.5T840-481q0 127-78 224.5T560-131ZM120-360v-240h160l200-200v640L280-360H120Zm440 40v-322q47 22 73.5 66t26.5 96q0 51-26.5 94.5T560-320ZM400-606l-86 86H200v80h114l86 86v-252ZM300-480Z"
        )
    }

    val SpeakerFilled: ImageVector by lazy {
        roundedSymbol(
            "SpeakerFilled",
            "M560-131v-82q90-26 145-100t55-168q0-94-55-168T560-749v-82q124 28 202 125.5T840-481q0 127-78 224.5T560-131ZM120-360v-240h160l200-200v640L280-360H120Zm440 40v-322q47 22 73.5 66t26.5 96q0 51-26.5 94.5T560-320Z"
        )
    }

    /** Two half links joined by a bar: outputs bound into one sync group. */
    val Link: ImageVector by lazy {
        roundedSymbol(
            "TwilightLink",
            "M440-280H280q-83 0-141.5-58.5T80-480q0-83 58.5-141.5T280-680h160v80H280q-50 0-85 35t-35 85q0 50 35 85t85 35h160v80ZM320-440v-80h320v80H320Zm200 160v-80h160q50 0 85-35t35-85q0-50-35-85t-85-35H520v-80h160q83 0 141.5 58.5T880-480q0 83-58.5 141.5T680-280H520Z"
        )
    }

    /** The same links pulled apart: an output that is not connected, or a group being dissolved. */
    val Unlink: ImageVector by lazy {
        roundedSymbol(
            "TwilightUnlink",
            "M770-296 712-354q40-13 64-47.5T800-480q0-50-35-85t-85-35H520v-80h160q83 0 141.5 58.5T880-480q0 63-34.5 115T770-296ZM640-440H516l-80-80h204v80ZM792-56 568-280H520v-48l-80-80v128H280q-83 0-141.5-58.5T80-480q0-69 40.5-123T224-674L56-842l56-56 736 736-56 56ZM280-360h148L252-536q-15 10-23.5 25t-8.5 31q0 50 35 85t85 35Z"
        )
    }

    /** Music leaving one place for another (接力). */
    val Handoff: ImageVector by lazy {
        roundedSymbol(
            "TwilightHandoff",
            "m720-280-56-56 103-104H440v-80h327L664-624l56-56 200 200-200 200Zm-440 80q-33 0-56.5-23.5T200-280v-400q0-33 23.5-56.5T280-760h240v80H280v400h240v80H280Z"
        )
    }

    val Info: ImageVector by lazy {
        roundedSymbol(
            "TwilightInfo",
            "M440-280h80v-240h-80v240Zm40-320q17 0 28.5-11.5T520-640q0-17-11.5-28.5T480-680q-17 0-28.5 11.5T440-640q0 17 11.5 28.5T480-600Zm0 520q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Zm0-320Z"
        )
    }

    val InfoFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightInfoFilled",
            "M440-280h80v-240h-80v240Zm40-320q17 0 28.5-11.5T520-640q0-17-11.5-28.5T480-680q-17 0-28.5 11.5T440-640q0 17 11.5 28.5T480-600Zm0 520q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Z"
        )
    }

    val PlayNext: ImageVector by lazy {
        roundedSymbol(
            "TwilightPlayNext",
            "M160-320v-80h320v80H160Zm0-160v-80h480v80H160Zm0-160v-80h480v80H160Zm480 480v-240l200 120-200 120Z"
        )
    }

    val PlaylistAdd: ImageVector by lazy {
        roundedSymbol(
            "TwilightPlaylistAdd",
            "M160-320v-80h320v80H160Zm0-160v-80h480v80H160Zm0-160v-80h480v80H160Zm520 480v-160H520v-80h160v-160h80v160h160v80H760v160h-80Z"
        )
    }

    val Reset: ImageVector by lazy {
        roundedSymbol(
            "TwilightReset",
            "M480-160q-134 0-227-93t-93-227q0-134 93-227t227-93q69 0 132 28.5T720-690v-110h80v280H520v-80h168q-32-56-87.5-88T480-720q-100 0-170 70t-70 170q0 100 70 170t170 70q77 0 139-44t87-116h84q-28 106-114 173t-196 67Z"
        )
    }

    // --- New unified Material Symbols Rounded icons for F13 / M3 / M5 ---

    val Folder: ImageVector by lazy {
        roundedSymbol(
            "TwilightFolder",
            "M160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800h240l80 80h320q33 0 56.5 23.5T880-640v400q0 33-23.5 56.5T800-160H160Zm0-80h640v-400H447l-80-80H160v480Zm0 0v-480 480Z"
        )
    }

    val FolderFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightFolderFilled",
            "M160-160q-33 0-56.5-23.5T80-240v-480q0-33 23.5-56.5T160-800h240l80 80h320q33 0 56.5 23.5T880-640v400q0 33-23.5 56.5T800-160H160Z"
        )
    }

    val Genre: ImageVector by lazy {
        roundedSymbol(
            "TwilightGenre",
            "m260-520 220-360 220 360H260ZM700-80q-75 0-127.5-52.5T520-260q0-75 52.5-127.5T700-440q75 0 127.5 52.5T880-260q0 75-52.5 127.5T700-80Zm-580-20v-320h320v320H120Zm580-60q42 0 71-29t29-71q0-42-29-71t-71-29q-42 0-71 29t-29 71q0 42 29 71t71 29Zm-500-20h160v-160H200v160Zm202-420h156l-78-126-78 126Z"
        )
    }

    val DragHandle: ImageVector by lazy {
        roundedSymbol(
            "TwilightDragHandle",
            "M160-360v-80h640v80H160Zm0-160v-80h640v80H160Z"
        )
    }

    val Edit: ImageVector by lazy {
        roundedSymbol(
            "TwilightEdit",
            "M200-200h57l391-391-57-57-391 391v57Zm-80 80v-170l528-527q12-11 26.5-17t30.5-6q16 0 31 6t26 18l55 56q12 11 17.5 26t5.5 30q0 16-5.5 30.5T817-647L290-120H120Zm640-584-56-56 56 56Zm-141 85-28-29 57 57-29-28Z"
        )
    }

    val Download: ImageVector by lazy {
        roundedSymbol(
            "TwilightDownload",
            "M480-320 280-520l56-58 104 104v-326h80v326l104-104 56 58-200 200ZM240-160q-33 0-56.5-23.5T160-240v-120h80v120h480v-120h80v120q0 33-23.5 56.5T720-160H240Z"
        )
    }

    val DownloadDone: ImageVector by lazy {
        roundedSymbol(
            "TwilightDownloadDone",
            "M382-320 155-547l57-57 170 170 366-366 57 57-423 423ZM200-160v-80h560v80H200Z"
        )
    }

    val Cast: ImageVector by lazy {
        roundedSymbol(
            "TwilightCast",
            "M80-160v-120q50 0 85 35t35 85H80Zm200 0q0-83-58.5-141.5T80-360v-80q117 0 198.5 81.5T360-160h-80Zm160 0q0-150-105-255T80-520v-80q91 0 171 34.5T391-471q60 60 94.5 140T520-160h-80Zm200 0v-80h160v-480H160v120H80v-120q0-33 23.5-56.5T160-800h640q33 0 56.5 23.5T880-720v480q0 33-23.5 56.5T800-160H640Z"
        )
    }

    val Output: ImageVector by lazy {
        roundedSymbol(
            "TwilightOutput",
            "M360-120q-33 0-56.5-23.5T280-200v-120h80v120h440v-560H360v120h-80v-120q0-33 23.5-56.5T360-840h440q33 0 56.5 23.5T880-760v560q0 33-23.5 56.5T800-120H360ZM80-440v-80h366l-98-98 56-56 194 194-194 194-56-56 98-98H80Z"
        )
    }

    val Sort: ImageVector by lazy {
        roundedSymbol(
            "TwilightSort",
            "M160-240q-17 0-28.5-11.5T120-280q0-17 11.5-28.5T160-320h160q17 0 28.5 11.5T360-280q0 17-11.5 28.5T320-240H160Zm0-200q-17 0-28.5-11.5T120-480q0-17 11.5-28.5T160-520h400q17 0 28.5 11.5T600-480q0 17-11.5 28.5T560-440H160Zm0-200q-17 0-28.5-11.5T120-680q0-17 11.5-28.5T160-720h640q17 0 28.5 11.5T840-680q0 17-11.5 28.5T800-640H160Z"
        )
    }

    val FilterList: ImageVector by lazy {
        roundedSymbol(
            "TwilightFilterList",
            "M440-240q-17 0-28.5-11.5T400-280q0-17 11.5-28.5T440-320h80q17 0 28.5 11.5T560-280q0 17-11.5 28.5T520-240h-80ZM280-440q-17 0-28.5-11.5T240-480q0-17 11.5-28.5T280-520h400q17 0 28.5 11.5T720-480q0 17-11.5 28.5T680-440H280ZM160-640q-17 0-28.5-11.5T120-680q0-17 11.5-28.5T160-720h640q17 0 28.5 11.5T840-680q0 17-11.5 28.5T800-640H160Z"
        )
    }

    val Check: ImageVector by lazy {
        roundedSymbol(
            "TwilightCheck",
            "m382-354 339-339q12-12 28-12t28 12q12 12 12 28.5T777-636L410-268q-12 12-28 12t-28-12L182-440q-12-12-11.5-28.5T183-497q12-12 28.5-12t28.5 12l142 143Z"
        )
    }

    val Star: ImageVector by lazy {
        roundedSymbol(
            "TwilightStar",
            "m354-287 126-76 126 77-33-144 111-96-146-13-58-136-58 135-146 13 111 97-33 143ZM233-120l65-281L80-590l288-25 112-265 112 265 288 25-218 189 65 281-247-149-247 149Zm247-350Z"
        )
    }

    val StarFilled: ImageVector by lazy {
        roundedSymbol(
            "TwilightStarFilled",
            "m233-120 65-281L80-590l288-25 112-265 112 265 288 25-218 189 65 281-247-149-247 149Z"
        )
    }

    val StarHalf: ImageVector by lazy {
        roundedSymbol(
            "TwilightStarHalf",
            "m606-286-33-144 111-96-146-13-58-136v312l126 77ZM233-120l65-281L80-590l288-25 112-265 112 265 288 25-218 189 65 281-247-149-247 149Z"
        )
    }

    val Bluetooth: ImageVector by lazy {
        roundedSymbol(
            "TwilightBluetooth",
            "M440-120v-264L256-200l-56-56 224-224-224-224 56-56 184 184v-264h40l228 228-172 172 172 172L480-120h-40Zm80-496 76-76-76-74v150Zm0 360 76-76-76-74v150Z"
        )
    }

    val Usb: ImageVector by lazy {
        roundedSymbol(
            "TwilightUsb",
            "M440-120v-124q-35-13-57.5-43T360-355q0-35 20.5-64.5T434-462l6-48h-120q-33 0-56.5-23.5T240-590v-78q-25-10-42.5-31.5T180-750q0-33 23.5-56.5T260-830q33 0 56.5 23.5T340-750q0 28-17.5 49.5T280-670v80h160v-140h-60l100-150 100 150h-60v140h160v-80h-40v-160h160v160h-40v80q0 33-23.5 56.5T680-510H520v48q35 12 57.5 42t22.5 65q0 38-22.5 68T520-244v124h-80Z"
        )
    }

    val Schedule: ImageVector by lazy {
        roundedSymbol(
            "TwilightSchedule",
            "m612-292 56-56-148-148v-184h-80v216l172 172ZM480-80q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q133 0 226.5-93.5T800-480q0-133-93.5-226.5T480-800q-133 0-226.5 93.5T160-480q0 133 93.5 226.5T480-160Zm0-320Z"
        )
    }

    val Lyrics: ImageVector by lazy {
        roundedSymbol(
            "TwilightLyrics",
            "M280-440h280v-80H280v80Zm0-120h280v-80H280v80Zm0-120h280v-80H280v80ZM80-80v-720q0-33 23.5-56.5T160-880h560q33 0 56.5 23.5T800-800v320q-17-6-35-9.5T728-493v-307H160v526l58-56h347q10 21 23 39.5t30 34.5H240L80-80Zm640-80q-50 0-85-35t-35-85q0-50 35-85t85-35q11 0 21 2t19 6v-208h160v80H800v200q0 50-35 85t-85 35Z"
        )
    }

    val Warning: ImageVector by lazy {
        roundedSymbol(
            "TwilightWarning",
            "m40-120 440-760 440 760H40Zm138-80h604L480-720 178-200Zm302-40q17 0 28.5-11.5T520-280q0-17-11.5-28.5T480-320q-17 0-28.5 11.5T440-280q0 17 11.5 28.5T480-240Zm-40-120h80v-200h-80v200Zm40-100Z"
        )
    }

    /** Material Symbols Rounded SVGs use a 0 -960 960 960 viewBox. */
    private fun roundedSymbol(name: String, data: String): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 960f,
        viewportHeight = 960f
    ).apply {
        group(translationY = 960f) {
            addPath(
                pathData = addPathNodes(data),
                fill = SolidColor(Color.Black),
                pathFillType = PathFillType.NonZero
            )
        }
    }.build()
}
