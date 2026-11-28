package com.twilightecho.android.playbackhost.smb

import android.media.MediaDataSource
import com.twilightecho.android.adapters.LocalPlaylistMatcher
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.plugins.ProviderMediaDataSource
import com.twilightecho.android.plugins.ProviderMediaHandle
import com.twilightecho.android.plugins.StreamingMediaCache
import com.twilightecho.android.plugins.parseProviderSource
import com.twilightecho.android.plugins.providerSource
import com.twilightecho.android.plugins.providerTrackId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Locale

data class SmbDirectoryItem(
    val name: String,
    val path: String
)

data class SmbDirectoryListing(
    val path: String,
    val directories: List<SmbDirectoryItem>,
    val tracks: List<CoreTrackView>
)

/**
 * Unified native SMB/CIFS music provider integrating [Smb2Client], [SmbCredentialsStore],
 * [SmbMediaReader], and [StreamingMediaCache] under the `provider://smb/...` URI scheme.
 */
class SmbMusicProvider internal constructor(
    private val credentialsStore: SmbCredentialsStore,
    private val clientConnector: (SmbServerConfig) -> Smb2Client = { cfg ->
        Smb2Client(cfg.host, cfg.port).apply {
            connectAndAuthenticate(cfg.domain, cfg.username, cfg.password)
        }
    }
) {
    constructor(stateDirectory: File) : this(
        credentialsStore = SmbCredentialsStore(stateDirectory)
    )

    private val mutableLoggedIn = MutableStateFlow(credentialsStore.load() != null)
    val loggedIn: StateFlow<Boolean> = mutableLoggedIn.asStateFlow()

    @Volatile
    private var cachedIndex: List<CoreTrackView>? = null

    fun isLoggedIn(): Boolean = credentialsStore.load() != null

    fun savedConfig(): SmbServerConfig? = credentialsStore.load()

    suspend fun loginWithServer(
        address: String,
        username: String,
        password: String
    ): JsonObject = withContext(Dispatchers.IO) {
        val parsed = parseSmbAddress(address)
        val (domain, user) = splitDomainAndUser(username)
        val cfg = SmbServerConfig(
            address = address.trim(),
            host = parsed.host,
            port = parsed.port,
            share = parsed.share,
            basePath = parsed.basePath,
            domain = domain,
            username = user,
            password = password
        )
        val client = clientConnector(cfg)
        try {
            if (!cfg.share.isNullOrBlank()) {
                client.connectTree(cfg.share)
                if (cfg.basePath.isNotBlank()) {
                    client.listDirectory(cfg.share, cfg.basePath)
                }
            } else {
                client.listShares()
            }
        } finally {
            runCatching { client.close() }
        }
        credentialsStore.save(cfg)
        cachedIndex = null
        mutableLoggedIn.value = true

        val nickname = buildString {
            append(cfg.host)
            if (!cfg.share.isNullOrBlank()) append('/').append(cfg.share)
        }
        buildJsonObject {
            put("loggedIn", JsonPrimitive(true))
            put("profile", buildJsonObject {
                put("userId", JsonPrimitive(user.ifBlank { "guest" }))
                put("nickname", JsonPrimitive(nickname))
            })
        }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        credentialsStore.clear()
        cachedIndex = null
        mutableLoggedIn.value = false
    }

    suspend fun listShares(): List<String> = withContext(Dispatchers.IO) {
        val cfg = requireConfig()
        val client = clientConnector(cfg)
        try {
            client.listShares()
        } finally {
            runCatching { client.close() }
        }
    }

    suspend fun listDirectory(relativePath: String = ""): SmbDirectoryListing = withContext(Dispatchers.IO) {
        val cfg = requireConfig()
        val cleanPath = relativePath.trim('/', '\\')
        val client = clientConnector(cfg)
        try {
            if (cfg.share.isNullOrBlank() && cleanPath.isEmpty()) {
                val shares = client.listShares()
                return@withContext SmbDirectoryListing(
                    path = "",
                    directories = shares.map { SmbDirectoryItem(it, it) },
                    tracks = emptyList()
                )
            }
            val (share, subPath) = resolveShareAndSubpath(cfg, cleanPath)
            val entries = client.listDirectory(share, subPath)
            val dirs = entries.filter { it.isDirectory }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
                .map { entry ->
                    val nextPath = if (cleanPath.isEmpty()) entry.name else "$cleanPath/${entry.name}"
                    SmbDirectoryItem(entry.name, nextPath)
                }
            val lrcSet = entries.filter { !it.isDirectory && it.name.substringAfterLast('.', "").equals("lrc", true) }
                .mapTo(HashSet()) { it.name.substringBeforeLast('.').lowercase(Locale.ROOT) }
            val tracks = entries.filter { !it.isDirectory && isSupportedAudio(it.name) }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
                .map { entry ->
                    val relInShare = if (subPath.isEmpty()) entry.name else "$subPath/${entry.name}"
                    val hasLrc = entry.name.substringBeforeLast('.').lowercase(Locale.ROOT) in lrcSet
                    buildSmbTrackView(
                        share = share,
                        relativePathInShare = relInShare,
                        fileName = entry.name,
                        albumFolder = subPath.substringAfterLast('/', share),
                        size = entry.size,
                        hasSiblingLrc = hasLrc
                    )
                }
            SmbDirectoryListing(cleanPath, dirs, tracks)
        } finally {
            runCatching { client.close() }
        }
    }

    suspend fun listFolderTracks(
        folderPath: String = "",
        recursive: Boolean = false,
        offset: Int = 0,
        limit: Int = 200
    ): List<CoreTrackView> = withContext(Dispatchers.IO) {
        if (!recursive) {
            val listing = listDirectory(folderPath)
            return@withContext listing.tracks.drop(offset.coerceAtLeast(0)).take(limit.coerceAtLeast(0))
        }
        val cfg = requireConfig()
        val client = clientConnector(cfg)
        try {
            val tracks = collectTracksBfs(client, cfg, startPath = folderPath.trim('/', '\\'), maxDepth = 5, maxTracks = 2000)
            tracks.drop(offset.coerceAtLeast(0)).take(limit.coerceAtLeast(0))
        } finally {
            runCatching { client.close() }
        }
    }

    suspend fun searchSongs(
        query: String,
        limit: Int = 100,
        offset: Int = 0,
        force: Boolean = false
    ): List<CoreTrackView> = withContext(Dispatchers.IO) {
        val cfg = requireConfig()
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return@withContext emptyList()
        val index = if (!force && cachedIndex != null) {
            cachedIndex!!
        } else {
            val client = clientConnector(cfg)
            try {
                collectTracksBfs(client, cfg, startPath = "", maxDepth = 5, maxTracks = 2000).also {
                    cachedIndex = it
                }
            } finally {
                runCatching { client.close() }
            }
        }
        index.filter { track ->
            track.title.lowercase(Locale.ROOT).contains(q) ||
                track.artist.lowercase(Locale.ROOT).contains(q) ||
                track.album.lowercase(Locale.ROOT).contains(q) ||
                track.relativePath.orEmpty().lowercase(Locale.ROOT).contains(q)
        }.drop(offset.coerceAtLeast(0)).take(limit.coerceAtLeast(0))
    }

    suspend fun getLyrics(source: String): String? = withContext(Dispatchers.IO) {
        val ref = parseProviderSource(source) ?: return@withContext null
        if (ref.providerId != PROVIDER_ID) return@withContext null
        val (share, relPath) = splitShareAndFilePath(ref.trackId) ?: return@withContext null
        val lrcRelPath = if ('.' in relPath) relPath.substringBeforeLast('.') + ".lrc" else "$relPath.lrc"
        val cfg = credentialsStore.load() ?: return@withContext null
        val client = clientConnector(cfg)
        try {
            val file = runCatching { client.openFile(share, lrcRelPath) }.getOrNull() ?: return@withContext null
            try {
                val maxBytes = minOf(file.size, 512L * 1024).toInt()
                if (maxBytes <= 0) return@withContext null
                val bytes = client.readAt(file, 0L, maxBytes)
                LocalPlaylistMatcher.decodeText(bytes).first.takeIf { it.isNotBlank() }
            } finally {
                runCatching { client.closeFile(file) }
            }
        } finally {
            runCatching { client.close() }
        }
    }

    @JvmOverloads
    fun openStream(
        source: String,
        streamingCache: StreamingMediaCache? = null,
        authorize: () -> Unit = {}
    ): MediaDataSource = ProviderMediaDataSource(openDownloadReader(source, streamingCache, authorize))

    @JvmOverloads
    fun openDownloadReader(
        source: String,
        streamingCache: StreamingMediaCache? = null,
        authorize: () -> Unit = {}
    ): ProviderMediaHandle {
        val ref = parseProviderSource(source)
            ?.takeIf { it.providerId == PROVIDER_ID }
            ?: throw IllegalArgumentException("无效的 SMB 音源引用")
        val (share, relPath) = splitShareAndFilePath(ref.trackId)
            ?: throw IllegalArgumentException("SMB 曲目路径缺少共享名称")
        val cfg = credentialsStore.load()
            ?: throw IOException("SMB 服务器未登录，请先配置连接")
        val trackKey = providerTrackId(PROVIDER_ID, ref.trackId)
        return SmbMediaReader(
            trackKey = trackKey,
            share = share,
            relativePath = relPath,
            clientFactory = { clientConnector(cfg) },
            streamingCache = streamingCache,
            authorize = authorize
        )
    }

    private fun collectTracksBfs(
        client: Smb2Client,
        cfg: SmbServerConfig,
        startPath: String,
        maxDepth: Int,
        maxTracks: Int
    ): List<CoreTrackView> {
        val collected = mutableListOf<CoreTrackView>()
        val queue = ArrayDeque<Pair<String, Int>>()
        if (cfg.share.isNullOrBlank() && startPath.isEmpty()) {
            val shares = runCatching { client.listShares() }.getOrDefault(emptyList())
            for (s in shares) queue += s to 0
        } else {
            queue += startPath to 0
        }

        while (queue.isNotEmpty() && collected.size < maxTracks) {
            val (relPath, depth) = queue.removeFirst()
            val (share, subPath) = resolveShareAndSubpath(cfg, relPath)
            val entries = runCatching { client.listDirectory(share, subPath) }.getOrNull() ?: continue
            val lrcSet = entries.filter { !it.isDirectory && it.name.substringAfterLast('.', "").equals("lrc", true) }
                .mapTo(HashSet()) { it.name.substringBeforeLast('.').lowercase(Locale.ROOT) }
            for (entry in entries.sortedBy { it.name.lowercase(Locale.ROOT) }) {
                if (entry.isDirectory) {
                    if (depth < maxDepth) {
                        val nextPath = if (relPath.isEmpty()) entry.name else "$relPath/${entry.name}"
                        queue += nextPath to (depth + 1)
                    }
                } else if (isSupportedAudio(entry.name)) {
                    val relInShare = if (subPath.isEmpty()) entry.name else "$subPath/${entry.name}"
                    val hasLrc = entry.name.substringBeforeLast('.').lowercase(Locale.ROOT) in lrcSet
                    collected += buildSmbTrackView(
                        share = share,
                        relativePathInShare = relInShare,
                        fileName = entry.name,
                        albumFolder = subPath.substringAfterLast('/', share),
                        size = entry.size,
                        hasSiblingLrc = hasLrc
                    )
                    if (collected.size >= maxTracks) break
                }
            }
        }
        return collected
    }

    private fun resolveShareAndSubpath(cfg: SmbServerConfig, relativePath: String): Pair<String, String> {
        val clean = relativePath.trim('/', '\\')
        return if (!cfg.share.isNullOrBlank()) {
            val combined = listOf(cfg.basePath.trim('/'), clean).filter { it.isNotEmpty() }.joinToString("/")
            cfg.share to combined
        } else {
            val share = clean.substringBefore('/')
            val sub = if ('/' in clean) clean.substringAfter('/') else ""
            require(share.isNotBlank()) { "请指定 SMB 共享目录" }
            share to sub
        }
    }

    private fun requireConfig(): SmbServerConfig =
        credentialsStore.load() ?: throw IOException("SMB 服务器未登录，请先连接服务器")

    companion object {
        const val PLUGIN_ID = "com.twilightecho.provider.smb"
        const val PROVIDER_ID = "smb"

        private val AUDIO_EXTENSIONS = setOf(
            "flac", "wav", "mp3", "m4a", "aac", "ogg", "opus", "ape", "wv", "dsf", "dff", "aiff"
        )

        internal data class ParsedSmbAddress(
            val host: String,
            val port: Int,
            val share: String?,
            val basePath: String
        )

        internal fun parseSmbAddress(address: String): ParsedSmbAddress {
            val trimmed = address.trim()
            require(trimmed.isNotEmpty()) { "SMB 服务器地址不能为空" }
            val withScheme = if ("://" in trimmed) trimmed else "smb://$trimmed"
            val uri = URI(withScheme)
            require(uri.scheme.equals("smb", ignoreCase = true)) { "SMB 地址必须使用 smb:// 协议" }
            val host = uri.host?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("SMB 服务器主机名无效")
            val port = if (uri.port > 0) uri.port else Smb2Client.DEFAULT_PORT
            val pathSegments = (uri.path ?: "").trim('/').split('/').filter { it.isNotEmpty() }
            val share = pathSegments.firstOrNull()
            val basePath = if (pathSegments.size > 1) pathSegments.drop(1).joinToString("/") else ""
            return ParsedSmbAddress(host, port, share, basePath)
        }

        internal fun splitDomainAndUser(rawUsername: String): Pair<String, String> {
            val trimmed = rawUsername.trim()
            if ('\\' in trimmed) {
                return trimmed.substringBefore('\\') to trimmed.substringAfter('\\')
            }
            if ('@' in trimmed) {
                return trimmed.substringAfter('@') to trimmed.substringBefore('@')
            }
            return "" to trimmed
        }

        internal fun splitShareAndFilePath(trackId: String): Pair<String, String>? {
            val clean = trackId.trim('/', '\\')
            val slash = clean.indexOf('/')
            if (slash <= 0 || slash >= clean.lastIndex) return null
            return clean.substring(0, slash) to clean.substring(slash + 1)
        }

        internal fun isSupportedAudio(fileName: String): Boolean =
            fileName.substringAfterLast('.', "").lowercase(Locale.ROOT) in AUDIO_EXTENSIONS

        internal fun buildSmbTrackView(
            share: String,
            relativePathInShare: String,
            fileName: String,
            albumFolder: String,
            size: Long,
            hasSiblingLrc: Boolean
        ): CoreTrackView {
            val trackId = "$share/$relativePathInShare"
            val ext = fileName.substringAfterLast('.', "").uppercase(Locale.ROOT)
            val baseName = fileName.substringBeforeLast('.')
            val dashSplit = baseName.split(" - ", limit = 2)
            val artist = if (dashSplit.size == 2) dashSplit[0].trim() else ""
            val title = if (dashSplit.size == 2) dashSplit[1].trim().ifEmpty { baseName } else baseName

            val trackJson = buildJsonObject {
                put("id", JsonPrimitive(trackId))
                put("title", JsonPrimitive(title))
                if (artist.isNotEmpty()) put("artist", JsonPrimitive(artist))
                if (albumFolder.isNotEmpty()) put("album", JsonPrimitive(albumFolder))
                if (ext.isNotEmpty()) put("format", JsonPrimitive(ext))
                if (size > 0L) put("size", JsonPrimitive(size))
                if (hasSiblingLrc) put("hasLrc", JsonPrimitive(true))
            }
            val source = providerSource(PROVIDER_ID, trackJson)
            return CoreTrackView(
                id = source.substringBefore('?'),
                source = source,
                title = title,
                artist = artist,
                artists = if (artist.isNotEmpty()) listOf(artist) else emptyList(),
                album = albumFolder,
                size = size.takeIf { it > 0L },
                format = ext.takeIf { it.isNotEmpty() },
                relativePath = trackId
            )
        }
    }
}
