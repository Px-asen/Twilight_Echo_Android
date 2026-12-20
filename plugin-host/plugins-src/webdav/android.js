(function () {
  "use strict";

  const B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  const AUDIO_EXTS = new Set([
    "flac", "wav", "mp3", "m4a", "aac", "ogg", "opus",
    "ape", "wv", "dsf", "dff", "aiff", "aif", "alac", "mka", "wma"
  ]);
  const COVER_NAMES = new Set([
    "cover.jpg", "cover.jpeg", "cover.png", "cover.webp",
    "folder.jpg", "folder.jpeg", "folder.png",
    "front.jpg", "front.jpeg", "front.png"
  ]);
  const PROPFIND_BODY =
    '<?xml version="1.0" encoding="utf-8"?>' +
    '<d:propfind xmlns:d="DAV:"><d:prop>' +
    "<d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:displayname/>" +
    "</d:prop></d:propfind>";

  const MAX_TRACKS_CACHE = 2000;
  const MAX_DIRS_VISIT = 250;
  const MAX_DEPTH = 4;

  let cachedTracks = null;
  let cachedRootKey = null;

  function hostCall(method, args) {
    const raw = __PLUGIN_HOST__.call(method, JSON.stringify(args || {}));
    const parsed = JSON.parse(raw);
    if (!parsed || !parsed.ok) {
      throw new Error(parsed && parsed.error ? String(parsed.error) : "Host call failed: " + method);
    }
    return parsed.value;
  }

  function utf8ToBytes(str) {
    const out = [];
    for (let i = 0; i < str.length; i++) {
      let c = str.charCodeAt(i);
      if (c < 0x80) {
        out.push(c);
      } else if (c < 0x800) {
        out.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f));
      } else if (c >= 0xd800 && c <= 0xdbff && i + 1 < str.length) {
        const c2 = str.charCodeAt(i + 1);
        if (c2 >= 0xdc00 && c2 <= 0xdfff) {
          const cp = 0x10000 + ((c - 0xd800) << 10) + (c2 - 0xdc00);
          out.push(
            0xf0 | (cp >> 18),
            0x80 | ((cp >> 12) & 0x3f),
            0x80 | ((cp >> 6) & 0x3f),
            0x80 | (cp & 0x3f)
          );
          i++;
        } else {
          out.push(0xef, 0xbf, 0xbd);
        }
      } else {
        out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
      }
    }
    return out;
  }

  function bytesToUtf8(bytes) {
    let out = "";
    for (let i = 0; i < bytes.length; ) {
      const b0 = bytes[i++];
      if (b0 < 0x80) {
        out += String.fromCharCode(b0);
      } else if ((b0 & 0xe0) === 0xc0 && i < bytes.length) {
        const b1 = bytes[i++];
        out += String.fromCharCode(((b0 & 0x1f) << 6) | (b1 & 0x3f));
      } else if ((b0 & 0xf0) === 0xe0 && i + 1 < bytes.length) {
        const b1 = bytes[i++];
        const b2 = bytes[i++];
        out += String.fromCharCode(((b0 & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f));
      } else if ((b0 & 0xf8) === 0xf0 && i + 2 < bytes.length) {
        const b1 = bytes[i++];
        const b2 = bytes[i++];
        const b3 = bytes[i++];
        const cp = ((b0 & 0x07) << 18) | ((b1 & 0x3f) << 12) | ((b2 & 0x3f) << 6) | (b3 & 0x3f);
        const adj = cp - 0x10000;
        out += String.fromCharCode(0xd800 + (adj >> 10), 0xdc00 + (adj & 0x3ff));
      } else {
        out += "\ufffd";
      }
    }
    return out;
  }

  function bytesToBase64(bytes) {
    let out = "";
    for (let i = 0; i < bytes.length; i += 3) {
      const b0 = bytes[i];
      const b1 = i + 1 < bytes.length ? bytes[i + 1] : 0;
      const b2 = i + 2 < bytes.length ? bytes[i + 2] : 0;
      const n = (b0 << 16) | (b1 << 8) | b2;
      out += B64_CHARS[(n >> 18) & 63];
      out += B64_CHARS[(n >> 12) & 63];
      out += i + 1 < bytes.length ? B64_CHARS[(n >> 6) & 63] : "=";
      out += i + 2 < bytes.length ? B64_CHARS[n & 63] : "=";
    }
    return out;
  }

  function base64ToBytes(str) {
    const clean = String(str || "").replace(/[\r\n\s=]/g, "");
    const out = [];
    for (let i = 0; i < clean.length; i += 4) {
      const c0 = B64_CHARS.indexOf(clean[i]);
      const c1 = B64_CHARS.indexOf(clean[i + 1]);
      const c2 = i + 2 < clean.length ? B64_CHARS.indexOf(clean[i + 2]) : -1;
      const c3 = i + 3 < clean.length ? B64_CHARS.indexOf(clean[i + 3]) : -1;
      if (c0 < 0 || c1 < 0) break;
      out.push((c0 << 2) | (c1 >> 4));
      if (c2 >= 0) out.push(((c1 & 15) << 4) | (c2 >> 2));
      if (c3 >= 0) out.push(((c2 & 3) << 6) | c3);
    }
    return out;
  }

  function httpText(opts) {
    const res = hostCall("http.request", opts);
    let body = res.body || "";
    if (res.bodyId != null) {
      const chunks = [];
      let offset = 0;
      while (true) {
        const part = hostCall("http.body", { id: res.bodyId, offset });
        chunks.push(part.data || "");
        offset += (part.data || "").length;
        if (part.done) break;
      }
      body = chunks.join("");
    }
    if (res.encoding === "base64" && body) {
      body = bytesToUtf8(base64ToBytes(body));
    }
    return { status: res.status, statusText: res.statusText || "", url: res.url, headers: res.headers || [], body };
  }

  function normalizeBaseUrl(raw) {
    let s = String(raw || "").trim();
    if (!/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//.test(s)) s = "http://" + s;
    const m = /^(https?:\/\/[^/?#]+)(\/[^?#]*)?/i.exec(s);
    if (!m) throw new Error("WebDAV 服务器地址无效");
    const origin = m[1].replace(/\/+$/, "");
    let basePath = (m[2] || "").replace(/\/+$/, "");
    if (basePath === "/") basePath = "";
    return { baseUrl: origin + basePath, origin, basePath };
  }

  function normalizeRelPath(path) {
    let p = String(path || "/").trim().replace(/\\/g, "/");
    if (!p.startsWith("/")) p = "/" + p;
    const parts = [];
    for (const seg of p.split("/")) {
      if (!seg || seg === ".") continue;
      if (seg === "..") {
        if (parts.length > 0) parts.pop();
      } else {
        parts.push(seg);
      }
    }
    return "/" + parts.join("/");
  }

  function encodePathSegments(path) {
    const norm = normalizeRelPath(path);
    if (norm === "/") return "/";
    return norm
      .split("/")
      .map((seg) => (seg ? encodeURIComponent(seg) : ""))
      .join("/");
  }

  function decodeUriSafe(s) {
    try {
      return decodeURIComponent(s);
    } catch (_) {
      return s;
    }
  }

  function decodeXmlEntities(s) {
    return String(s || "")
      .replace(/&#x([0-9a-fA-F]+);/g, (_, hex) => String.fromCodePoint(parseInt(hex, 16)))
      .replace(/&#([0-9]+);/g, (_, dec) => String.fromCodePoint(parseInt(dec, 10)))
      .replace(/&lt;/g, "<")
      .replace(/&gt;/g, ">")
      .replace(/&quot;/g, '"')
      .replace(/&apos;/g, "'")
      .replace(/&amp;/g, "&");
  }

  function stripXmlNamespaces(xml) {
    return String(xml || "")
      .replace(/<\?[\s\S]*?\?>/g, "")
      .replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, (_, inner) =>
        inner.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      )
      .replace(/<(\/?)(?:[a-zA-Z0-9_-]+:)/g, "<$1");
  }

  function extractTagText(block, tag) {
    const re = new RegExp("<" + tag + "(?:\\s[^>]*)?>([\\s\\S]*?)<\\/" + tag + ">", "i");
    const m = re.exec(block);
    return m ? decodeXmlEntities(m[1].trim()) : "";
  }

  function parseMultistatus(xml, basePath, requestedRelPath) {
    const clean = stripXmlNamespaces(xml);
    const respRe = /<response(?:\s[^>]*)?>([\s\S]*?)<\/response>/gi;
    const reqNorm = normalizeRelPath(requestedRelPath);
    const entries = [];
    let match;
    while ((match = respRe.exec(clean)) !== null) {
      const block = match[1];
      let href = extractTagText(block, "href");
      if (!href) continue;
      if (/^https?:\/\//i.test(href)) {
        const pm = /^https?:\/\/[^/?#]+(\/[^?#]*)?/i.exec(href);
        href = pm && pm[1] ? pm[1] : "/";
      } else {
        href = href.split("?")[0].split("#")[0];
      }
      let decoded = normalizeRelPath(decodeUriSafe(href));
      if (basePath) {
        if (decoded === basePath) {
          decoded = "/";
        } else if (decoded.startsWith(basePath + "/")) {
          decoded = decoded.slice(basePath.length);
        }
      }
      if (decoded === reqNorm) continue;
      const resourceType = extractTagText(block, "resourcetype");
      const isCollection = /<collection(?:\s[^>]*)?\/?>/i.test(resourceType);
      const lenStr = extractTagText(block, "getcontentlength");
      const size = lenStr && /^\d+$/.test(lenStr) ? parseInt(lenStr, 10) : 0;
      const displayName = extractTagText(block, "displayname");
      const segments = decoded.split("/").filter(Boolean);
      const name = displayName || (segments.length ? segments[segments.length - 1] : "/");
      entries.push({ path: decoded, name, isCollection, size });
    }
    return entries;
  }

  function getAuth() {
    const auth = hostCall("settings.get", { key: "auth" });
    if (!auth || !auth.baseUrl || !auth.authHeader) {
      throw new Error("请先登录 WebDAV 服务器");
    }
    return auth;
  }

  function propfind(auth, relPath, depth) {
    const url = auth.origin + encodePathSegments((auth.basePath || "") + normalizeRelPath(relPath));
    const res = httpText({
      url,
      method: "PROPFIND",
      headers: [
        ["Authorization", auth.authHeader],
        ["Depth", String(depth)],
        ["Content-Type", "application/xml; charset=utf-8"]
      ],
      text: PROPFIND_BODY
    });
    if (res.status === 401 || res.status === 403) {
      throw new Error("WebDAV 认证失败，请检查用户名和密码");
    }
    if (res.status !== 207 && res.status !== 200) {
      throw new Error("WebDAV 请求失败 (HTTP " + res.status + ")");
    }
    return parseMultistatus(res.body, auth.basePath || "", relPath);
  }

  function parseTrackInfo(entry) {
    const fileName = entry.name || entry.path.split("/").pop() || "";
    const dot = fileName.lastIndexOf(".");
    if (dot <= 0) return null;
    const ext = fileName.slice(dot + 1).toLowerCase();
    if (!AUDIO_EXTS.has(ext)) return null;
    const stem = fileName.slice(0, dot).trim();
    let title = stem;
    let artist = "";
    const sep = stem.indexOf(" - ");
    if (sep > 0 && sep + 3 < stem.length) {
      artist = stem.slice(0, sep).trim();
      title = stem.slice(sep + 3).trim();
    }
    const parts = entry.path.split("/").filter(Boolean);
    const album = parts.length >= 2 ? parts[parts.length - 2] : "WebDAV";
    if (entry.path.length > 512) return null;
    return {
      id: entry.path,
      path: entry.path,
      title: title || fileName,
      artist,
      album,
      format: ext.toUpperCase(),
      size: entry.size > 0 ? entry.size : undefined
    };
  }

  function findFolderCoverUrl(auth, entries) {
    for (const e of entries) {
      if (e.isCollection) continue;
      const lower = (e.name || "").toLowerCase();
      if (COVER_NAMES.has(lower)) {
        return auth.origin + encodePathSegments((auth.basePath || "") + e.path);
      }
    }
    return undefined;
  }

  function collectTracksBfs(auth, startPath, maxDepth) {
    const queue = [{ path: normalizeRelPath(startPath), depth: 0 }];
    const visited = new Set();
    const tracks = [];
    while (queue.length > 0 && visited.size < MAX_DIRS_VISIT && tracks.length < MAX_TRACKS_CACHE) {
      const current = queue.shift();
      if (visited.has(current.path)) continue;
      visited.add(current.path);
      const children = propfind(auth, current.path, 1);
      children.sort((a, b) => a.path.localeCompare(b.path));
      for (const child of children) {
        if (child.isCollection) {
          if (current.depth < maxDepth && !visited.has(child.path)) {
            queue.push({ path: child.path, depth: current.depth + 1 });
          }
        } else {
          const track = parseTrackInfo(child);
          if (track) {
            tracks.push(track);
            if (tracks.length >= MAX_TRACKS_CACHE) break;
          }
        }
      }
    }
    tracks.sort((a, b) => a.path.localeCompare(b.path));
    return tracks;
  }

  function loginWithServer(address, username, password) {
    const parsed = normalizeBaseUrl(address);
    const user = String(username || "");
    const pass = String(password || "");
    const authHeader = "Basic " + bytesToBase64(utf8ToBytes(user + ":" + pass));
    const existing = hostCall("settings.get", { key: "auth" });
    const rootPath = existing && existing.rootPath ? normalizeRelPath(existing.rootPath) : "/";
    const auth = {
      baseUrl: parsed.baseUrl,
      origin: parsed.origin,
      basePath: parsed.basePath,
      username: user,
      authHeader,
      rootPath
    };
    const url = auth.origin + encodePathSegments((auth.basePath || "") + rootPath);
    const res = httpText({
      url,
      method: "PROPFIND",
      headers: [
        ["Authorization", authHeader],
        ["Depth", "0"],
        ["Content-Type", "application/xml; charset=utf-8"]
      ],
      text: PROPFIND_BODY
    });
    if (res.status === 401 || res.status === 403) {
      throw new Error("WebDAV 认证失败，请检查账号或密码");
    }
    if (res.status !== 207 && res.status !== 200) {
      throw new Error("无法连接 WebDAV 服务器 (HTTP " + res.status + ")");
    }
    hostCall("settings.set", { key: "auth", value: auth });
    hostCall("settings.set", { key: "mediaHeaders", value: [["Authorization", authHeader]] });
    cachedTracks = null;
    cachedRootKey = null;
    return {
      loggedIn: true,
      profile: { userId: user || "webdav", nickname: user || "WebDAV" }
    };
  }

  function checkLogin() {
    const auth = hostCall("settings.get", { key: "auth" });
    if (!auth || !auth.baseUrl || !auth.authHeader) {
      return { loggedIn: false };
    }
    return {
      loggedIn: true,
      profile: { userId: auth.username || "webdav", nickname: auth.username || "WebDAV" }
    };
  }

  function logout() {
    hostCall("settings.delete", { key: "auth" });
    hostCall("settings.delete", { key: "mediaHeaders" });
    cachedTracks = null;
    cachedRootKey = null;
    return { loggedIn: false };
  }

  function fetchUserLibrary(force) {
    if (force) cachedTracks = null;
    const auth = getAuth();
    const rootPath = normalizeRelPath(auth.rootPath || "/");
    const children = propfind(auth, rootPath, 1);
    const dirs = children.filter((e) => e.isCollection).sort((a, b) => a.name.localeCompare(b.name));
    const rootTracks = children.filter((e) => !e.isCollection && parseTrackInfo(e) != null);
    const playlists = [];
    if (rootTracks.length > 0) {
      const rootCover = findFolderCoverUrl(auth, children);
      playlists.push({
        id: "__root__",
        name: rootPath === "/" ? "根目录音乐" : rootPath.split("/").pop() || "根目录",
        trackCount: rootTracks.length,
        cover: rootCover
      });
    }
    for (const dir of dirs) {
      playlists.push({
        id: dir.path,
        name: dir.name,
        trackCount: 0
      });
    }
    return { likedPlaylist: null, playlists };
  }

  function fetchPlaylistTracksPage(dirId, offset, limit, force) {
    const auth = getAuth();
    const rootPath = normalizeRelPath(auth.rootPath || "/");
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(200, Number(limit) || 100));
    let tracks;
    if (dirId === "__root__") {
      const children = propfind(auth, rootPath, 1);
      tracks = children
        .filter((e) => !e.isCollection)
        .map(parseTrackInfo)
        .filter(Boolean)
        .sort((a, b) => a.path.localeCompare(b.path));
    } else {
      const targetDir = normalizeRelPath(dirId || rootPath);
      const cacheKey = auth.baseUrl + "|" + targetDir;
      if (!force && cachedTracks && cachedRootKey === cacheKey) {
        tracks = cachedTracks;
      } else {
        tracks = collectTracksBfs(auth, targetDir, MAX_DEPTH);
        cachedTracks = tracks;
        cachedRootKey = cacheKey;
      }
    }
    const items = tracks.slice(off, off + lim);
    const nextOffset = off + items.length;
    return {
      items,
      total: tracks.length,
      hasMore: nextOffset < tracks.length,
      nextOffset
    };
  }

  function searchSongs(query, limit, offset) {
    const auth = getAuth();
    const q = String(query || "").trim().toLowerCase();
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(100, Number(limit) || 30));
    const rootPath = normalizeRelPath(auth.rootPath || "/");
    const rootKey = auth.baseUrl + "|search|" + rootPath;
    if (!cachedTracks || cachedRootKey !== rootKey) {
      cachedTracks = collectTracksBfs(auth, rootPath, MAX_DEPTH);
      cachedRootKey = rootKey;
    }
    const matched = q
      ? cachedTracks.filter(
          (t) =>
            t.title.toLowerCase().includes(q) ||
            (t.artist && t.artist.toLowerCase().includes(q)) ||
            (t.album && t.album.toLowerCase().includes(q)) ||
            t.path.toLowerCase().includes(q)
        )
      : cachedTracks;
    const items = matched.slice(off, off + lim);
    const nextOffset = off + items.length;
    return {
      items,
      total: matched.length,
      hasMore: nextOffset < matched.length,
      nextOffset
    };
  }

  function getPlaybackUrl(track) {
    const auth = getAuth();
    const relPath = normalizeRelPath((track && (track.path || track.id)) || "");
    if (!relPath || relPath === "/") return null;
    const url = auth.origin + encodePathSegments((auth.basePath || "") + relPath);
    return {
      url,
      headers: [["Authorization", auth.authHeader]]
    };
  }

  function getLyrics(track) {
    const auth = getAuth();
    const relPath = normalizeRelPath((track && (track.path || track.id)) || "");
    if (!relPath || relPath === "/") return null;
    const dot = relPath.lastIndexOf(".");
    if (dot <= relPath.lastIndexOf("/")) return null;
    const basename = (auth.basePath || "") + relPath.slice(0, dot);
    function readLrc(suffix) {
      const res = httpText({
        url: auth.origin + encodePathSegments(basename + suffix),
        method: "GET",
        headers: [["Authorization", auth.authHeader]]
      });
      return res.status === 200 && res.body.trim() ? res.body : null;
    }
    const lyrics = readLrc(".lrc");
    if (!lyrics) return null;
    let translatedLyrics = null;
    try {
      translatedLyrics = readLrc(".translated.lrc");
    } catch (_) {
      // A missing or unreadable optional sidecar must not discard the original.
    }
    return { lyrics, translatedLyrics };
  }

  function settingsPanel() {
    const auth = hostCall("settings.get", { key: "auth" }) || {};
    return {
      kind: "settings-form",
      submitCommand: "webdav.saveSettings",
      notice: "设置 WebDAV 音乐根目录（例如 /Music）。留空或 / 表示从连接地址的根目录浏览。",
      fields: [
        {
          key: "rootPath",
          label: "音乐根目录",
          type: "text",
          value: auth.rootPath || "/",
          placeholder: "/Music"
        }
      ]
    };
  }

  function saveSettings(values) {
    const auth = hostCall("settings.get", { key: "auth" });
    if (!auth || !auth.baseUrl) {
      throw new Error("请先登录 WebDAV 服务器");
    }
    const nextRoot = normalizeRelPath((values && values.rootPath) || "/");
    auth.rootPath = nextRoot;
    hostCall("settings.set", { key: "auth", value: auth });
    cachedTracks = null;
    cachedRootKey = null;
    return {
      message: "WebDAV 根目录已保存为 " + nextRoot,
      form: settingsPanel()
    };
  }

  const METHODS = {
    loginWithServer,
    checkLogin,
    logout,
    fetchUserLibrary,
    fetchPlaylistTracksPage,
    searchSongs,
    getPlaybackUrl,
    getLyrics
  };

  const COMMANDS = {
    "webdav.settingsPanel": settingsPanel,
    "webdav.saveSettings": saveSettings
  };

  const DESCRIPTOR = {
    id: "webdav",
    name: "WebDAV",
    apiVersion: 2,
    capabilities: ["search", "library"],
    methods: Object.keys(METHODS),
    ui: {
      authType: "settings",
      streamingHome: {
        requiresLogin: true,
        subtitle: "连接 WebDAV 服务器浏览文件夹与无损曲库"
      },
      loginInstructions: "请输入 WebDAV 服务器地址（如 https://nas.local:5006/dav）与账号密码。"
    },
    panels: [
      {
        id: "connection",
        title: "WebDAV 目录设置",
        description: "配置音乐扫描根目录路径",
        command: "webdav.settingsPanel"
      }
    ]
  };

  globalThis.__TWILIGHT_PLUGIN__ = {
    apiVersion: 2,
    invoke(inputJson) {
      const notices = [];
      try {
        const req = JSON.parse(inputJson);
        const args = Array.isArray(req.args) ? req.args : [];
        let value = null;
        if (req.operation === "activate") {
          value = DESCRIPTOR;
        } else if (req.operation === "deactivate") {
          cachedTracks = null;
          cachedRootKey = null;
          value = null;
        } else if (req.operation === "call") {
          const fn = METHODS[req.method];
          if (!fn) throw new Error("未知方法: " + req.method);
          value = fn.apply(null, args);
        } else if (req.operation === "command") {
          const fn = COMMANDS[req.command];
          if (!fn) throw new Error("未知命令: " + req.command);
          value = fn.apply(null, args);
        } else {
          throw new Error("未知操作: " + req.operation);
        }
        return JSON.stringify({ ok: true, value: value === undefined ? null : value, notices });
      } catch (err) {
        return JSON.stringify({
          ok: false,
          error: String((err && err.message) || err || "WebDAV 插件执行失败"),
          notices
        });
      }
    }
  };
})();
