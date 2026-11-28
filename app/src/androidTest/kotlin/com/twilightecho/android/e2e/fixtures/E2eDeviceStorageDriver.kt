package com.twilightecho.android.e2e.fixtures

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Stages external storage fixtures under `/sdcard/Music/TwilightE2E/` (and public Pictures/Download
 * subfolders for SAF `OpenDocument` flows), inserts/cleans `MediaStore.Audio.Media` entries across
 * API 26–35+, automates Android `DocumentsUI` SAF folder/file picking (English & Chinese UIs),
 * hashes staged files on disk, and safely manages runtime permissions.
 */
object E2eDeviceStorageDriver {

    const val EXTERNAL_ROOT = "/sdcard/Music/TwilightE2E"
    private const val PICTURES_E2E_ROOT = "/sdcard/Pictures/TwilightE2E"
    private const val DOWNLOAD_E2E_ROOT = "/sdcard/Download/TwilightE2E"
    private val trackedMediaStoreUris = CopyOnWriteArrayList<Uri>()
    private val docsPkgPattern = Pattern.compile("com\\.(google\\.)?android\\.documentsui")

    private val scannableExtensions = setOf(
        "flac", "wav", "mp3", "ogg", "opus", "m4a", "aac",
        "m3u", "m3u8", "pls", "lrc", "png", "jpg", "jpeg"
    )

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext: Context get() = instrumentation.targetContext
    private val device: UiDevice get() = UiDevice.getInstance(instrumentation)

    fun stageExternalFiles(
        subdir: String = "",
        files: Map<String, ByteArray>,
        scanIntoMediaStore: Boolean = true
    ): String {
        val destDir = if (subdir.isBlank()) EXTERNAL_ROOT else "$EXTERNAL_ROOT/${subdir.trim('/')}"
        return stageFilesToAbsoluteRoot(destDir, files, scanIntoMediaStore)
    }

    fun stageSafPickableFiles(
        publicDir: String,
        subdir: String = "TwilightE2E",
        files: Map<String, ByteArray>,
        scanIntoMediaStore: Boolean = true
    ): String {
        val cleanPublic = publicDir.trim('/')
        val cleanSub = subdir.trim('/')
        val destDir = if (cleanSub.isEmpty()) "/sdcard/$cleanPublic" else "/sdcard/$cleanPublic/$cleanSub"
        return stageFilesToAbsoluteRoot(destDir, files, scanIntoMediaStore)
    }

    private fun stageFilesToAbsoluteRoot(
        destDir: String,
        files: Map<String, ByteArray>,
        scanIntoMediaStore: Boolean
    ): String {
        val localStaging = File(targetContext.getExternalFilesDir(null) ?: targetContext.cacheDir, "e2e_staging").apply {
            deleteRecursively()
            mkdirs()
        }
        device.executeShellCommand("mkdir -p \"$destDir\"")

        val stagedPaths = mutableListOf<String>()
        val mimeTypes = mutableListOf<String>()
        try {
            for ((relativePath, bytes) in files) {
                val cleanRel = relativePath.trimStart('/')
                val localFile = File(localStaging, cleanRel.replace('/', '_'))
                localFile.writeBytes(bytes)
                val destPath = "$destDir/$cleanRel"
                val parent = destPath.substringBeforeLast('/')
                device.executeShellCommand("mkdir -p \"$parent\"")
                device.executeShellCommand("cp \"${localFile.absolutePath}\" \"$destPath\"")
                val ext = cleanRel.substringAfterLast('.', "").lowercase()
                if (ext in scannableExtensions) {
                    stagedPaths.add(destPath)
                    mimeTypes.add(E2eFixtureContentProvider.mimeTypeFor(cleanRel))
                }
            }
            if (scanIntoMediaStore && stagedPaths.isNotEmpty()) {
                val latch = CountDownLatch(stagedPaths.size)
                MediaScannerConnection.scanFile(
                    targetContext,
                    stagedPaths.toTypedArray(),
                    mimeTypes.toTypedArray()
                ) { _, uri ->
                    if (uri != null) trackedMediaStoreUris.add(uri)
                    latch.countDown()
                }
                latch.await(15, TimeUnit.SECONDS)
            }
        } finally {
            localStaging.deleteRecursively()
        }
        return destDir
    }

    fun deleteExternalFile(relativePath: String) {
        val clean = relativePath.trimStart('/')
        device.executeShellCommand("rm -f \"$EXTERNAL_ROOT/$clean\"")
    }

    fun fileSha256(relativeExternalPath: String): String {
        val clean = relativeExternalPath.trimStart('/')
        val fullPath = "$EXTERNAL_ROOT/$clean"
        val javaFile = File(fullPath)
        if (javaFile.exists() && javaFile.canRead()) {
            val digest = MessageDigest.getInstance("SHA-256").digest(javaFile.readBytes())
            return digest.joinToString("") { "%02x".format(it) }
        }
        val out = device.executeShellCommand("sha256sum \"$fullPath\"").trim()
        val hex = out.substringBefore(' ').trim()
        check(hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            "Failed to compute sha256sum for '$fullPath': '$out'"
        }
        return hex.lowercase()
    }

    fun cleanupExternalRoot() {
        device.executeShellCommand("rm -rf \"$EXTERNAL_ROOT\"")
        device.executeShellCommand("rm -rf \"$PICTURES_E2E_ROOT\"")
        device.executeShellCommand("rm -rf \"$DOWNLOAD_E2E_ROOT\"")
        val resolver = targetContext.contentResolver
        for (uri in trackedMediaStoreUris) {
            runCatching { resolver.delete(uri, null, null) }
        }
        trackedMediaStoreUris.clear()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.delete(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf("Music/TwilightE2E%")
                )
            } else {
                @Suppress("DEPRECATION")
                resolver.delete(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Audio.Media.DATA} LIKE ?",
                    arrayOf("%$EXTERNAL_ROOT%")
                )
            }
        }
    }

    fun insertMediaStoreTrack(
        displayName: String,
        bytes: ByteArray,
        relativePath: String = "Music/TwilightE2E/",
        mimeType: String = E2eFixtureContentProvider.mimeTypeFor(displayName)
    ): Uri {
        val resolver = targetContext.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val normalizedRel = relativePath.trim('/').let { if (it.isEmpty()) "Music/TwilightE2E/" else "$it/" }
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                put(MediaStore.Audio.Media.RELATIVE_PATH, normalizedRel)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)) {
                "Failed to insert MediaStore row for $displayName"
            }
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            trackedMediaStoreUris.add(uri)
            return uri
        }

        // API 26–28 fallback: stage onto external storage via shell and index via MediaScannerConnection
        val cleanRel = relativePath.trim('/').ifEmpty { "Music/TwilightE2E" }
        val destDir = "/sdcard/$cleanRel"
        val destPath = "$destDir/$displayName"
        val staging = File(
            targetContext.getExternalFilesDir(null) ?: targetContext.cacheDir,
            "ms_tmp_${System.nanoTime()}_$displayName"
        )
        try {
            staging.parentFile?.mkdirs()
            staging.writeBytes(bytes)
            device.executeShellCommand("mkdir -p \"$destDir\"")
            device.executeShellCommand("cp \"${staging.absolutePath}\" \"$destPath\"")
        } finally {
            staging.delete()
        }

        var scannedUri: Uri? = null
        val latch = CountDownLatch(1)
        MediaScannerConnection.scanFile(
            targetContext,
            arrayOf(destPath),
            arrayOf(mimeType)
        ) { _, uri ->
            scannedUri = uri
            latch.countDown()
        }
        latch.await(15, TimeUnit.SECONDS)

        val uri = scannedUri ?: run {
            @Suppress("DEPRECATION")
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                put(MediaStore.Audio.Media.DATA, destPath)
                put(MediaStore.Audio.Media.SIZE, bytes.size.toLong())
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
            }
            resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        } ?: error("Failed to insert MediaStore row (API ${Build.VERSION.SDK_INT}) for $displayName")

        trackedMediaStoreUris.add(uri)
        return uri
    }

    fun pickSafFolder(rule: ComposeTestRule, folderName: String = "TwilightE2E") {
        val addBtn = rule.onAllNodesWithTag("addMusicFolder", useUnmergedTree = true).onFirst()
        runCatching { addBtn.performScrollTo() }
        addBtn.performClick()

        check(device.wait(Until.hasObject(By.pkg(docsPkgPattern)), 15_000L)) {
            "DocumentsUI did not appear when picking folder '$folderName'"
        }

        var folderObj = findInDocumentsUiScrolling(folderName, waitMs = 5_000L)
        if (folderObj == null) {
            device.wait(Until.findObject(By.text(Pattern.compile("(?i)music|音乐"))), 4_000L)?.click()
            folderObj = findInDocumentsUiScrolling(folderName, waitMs = 8_000L)
        }
        if (folderObj == null) {
            openDocumentsUiRoot("(?i)music|音乐|internal|内部存储|内部共享存储|sdk_gphone|android sdk")
            findInDocumentsUiScrolling("Music", waitMs = 3_000L)?.click()
            folderObj = findInDocumentsUiScrolling(folderName, waitMs = 8_000L)
        }
        checkNotNull(folderObj) { "DocumentsUI could not find folder '$folderName'" }
        folderObj.click()

        val useBtn = device.wait(
            Until.findObject(By.text(Pattern.compile("(?i)use this folder|使用此文件夹"))),
            10_000
        )
        checkNotNull(useBtn) { "DocumentsUI 'Use this folder' button did not appear" }
        useBtn.click()

        val allowBtn = device.wait(
            Until.findObject(By.text(Pattern.compile("(?i)allow|允许"))),
            10_000
        )
        allowBtn?.click()
    }

    fun pickSafDocument(
        fileName: String,
        subdir: String? = null,
        timeoutMs: Long = 15_000L
    ) {
        check(device.wait(Until.hasObject(By.pkg(docsPkgPattern)), timeoutMs)) {
            "DocumentsUI did not appear when picking '$fileName'"
        }
        var target = findInDocumentsUiScrolling(fileName, waitMs = 2_500L)
        if (target == null) {
            openDocumentsUiRoot("(?i)downloads|images|pictures|music|下载|图片|音乐|internal|内部存储|内部共享存储|sdk_gphone")
            target = findInDocumentsUiScrolling(fileName, waitMs = 2_500L)
            if (target == null && !subdir.isNullOrBlank()) {
                for (segment in subdir.trim('/').split('/').filter { it.isNotEmpty() }) {
                    val dirObj = findInDocumentsUiScrolling(segment, waitMs = 4_000L) ?: continue
                    dirObj.click()
                }
                target = findInDocumentsUiScrolling(fileName, waitMs = 6_000L)
            }
            if (target == null) {
                openDocumentsUiRoot("(?i)internal|内部存储|内部共享存储|sdk_gphone|android sdk")
                if (!subdir.isNullOrBlank()) {
                    for (segment in subdir.trim('/').split('/').filter { it.isNotEmpty() }) {
                        val dirObj = checkNotNull(findInDocumentsUiScrolling(segment, waitMs = 5_000L)) {
                            "DocumentsUI could not find subdir '$segment' for '$fileName'"
                        }
                        dirObj.click()
                    }
                }
                target = findInDocumentsUiScrolling(fileName, waitMs = 8_000L)
            }
        }
        checkNotNull(target) { "DocumentsUI could not find document '$fileName'" }
        target.click()

        if (!device.wait(Until.gone(By.pkg(docsPkgPattern)), 3_000L)) {
            device.findObject(By.text(Pattern.compile("(?i)^(select|open|选择|打开)$")))?.click()
            device.wait(Until.gone(By.pkg(docsPkgPattern)), 5_000L)
        }
    }

    fun pickSafDocument(pathSegments: List<String>, timeoutMs: Long = 15_000L) {
        require(pathSegments.isNotEmpty()) { "pathSegments must not be empty" }
        val fileName = pathSegments.last()
        val subdir = if (pathSegments.size > 1) pathSegments.dropLast(1).joinToString("/") else null
        pickSafDocument(fileName = fileName, subdir = subdir, timeoutMs = timeoutMs)
    }

    private fun openDocumentsUiRoot(rootPattern: String) {
        val drawerBtn = device.wait(
            Until.findObject(By.desc(Pattern.compile("(?i)show roots|显示根目录|open navigation drawer|打开抽屉式导航栏|导航抽屉"))),
            3_000L
        )
        drawerBtn?.click()
        device.wait(Until.findObject(By.text(Pattern.compile(rootPattern))), 4_000L)?.click()
    }

    private fun findInDocumentsUiScrolling(text: String, waitMs: Long): UiObject2? {
        val direct = device.wait(Until.findObject(By.text(text)), waitMs)
        if (direct != null) return direct
        val scrollable = device.findObject(By.scrollable(true)) ?: return null
        repeat(5) {
            scrollable.scroll(Direction.DOWN, 0.8f)
            val found = device.wait(Until.findObject(By.text(text)), 800L)
            if (found != null) return found
        }
        return null
    }

    fun audioReadPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun isPermissionDeclared(permission: String): Boolean = runCatching {
        val info = targetContext.packageManager.getPackageInfo(
            targetContext.packageName,
            PackageManager.GET_PERMISSIONS
        )
        info.requestedPermissions?.contains(permission) == true
    }.getOrDefault(false)

    fun hasPermission(permission: String): Boolean =
        targetContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun grantPermission(permission: String) {
        val effective = if (permission == Manifest.permission.READ_MEDIA_AUDIO && Build.VERSION.SDK_INT < 33) {
            Manifest.permission.READ_EXTERNAL_STORAGE
        } else {
            permission
        }
        if (!isPermissionDeclared(effective) || hasPermission(effective)) return
        runCatching {
            instrumentation.uiAutomation.grantRuntimePermission(targetContext.packageName, effective)
        }.onFailure {
            device.executeShellCommand("pm grant ${targetContext.packageName} $effective")
        }
    }

    /**
     * Ensures [permission] is not granted without crashing the active instrumentation UID.
     * Returns `true` if the permission is undeclared or currently denied, or `false` if already
     * granted (since revoking a granted runtime permission in-process kills the instrumented UID).
     */
    fun revokePermission(permission: String): Boolean {
        val effective = if (permission == Manifest.permission.READ_MEDIA_AUDIO && Build.VERSION.SDK_INT < 33) {
            Manifest.permission.READ_EXTERNAL_STORAGE
        } else {
            permission
        }
        if (!isPermissionDeclared(effective)) return true
        return !hasPermission(effective)
    }

    fun executeShell(command: String): String = device.executeShellCommand(command)
}
