(function () {
  "use strict";

  const B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  const HEX_CHARS = "0123456789abcdef";

  function hostCall(method, args) {
    const raw = __PLUGIN_HOST__.call(method, JSON.stringify(args || {}));
    const parsed = JSON.parse(raw);
    if (!parsed || !parsed.ok) {
      throw new Error(parsed && parsed.error ? String(parsed.error) : "Host call failed: " + method);
    }
    return parsed.value;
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

  function bytesToHex(bytes) {
    let out = "";
    for (let i = 0; i < bytes.length; i++) {
      const b = bytes[i] & 0xff;
      out += HEX_CHARS[(b >> 4) & 15] + HEX_CHARS[b & 15];
    }
    return out;
  }

  function randomHex(byteCount) {
    return bytesToHex(base64ToBytes(hostCall("crypto.random", { size: byteCount })));
  }

  function normalizeBaseUrl(raw) {
    let s = String(raw || "").trim();
    if (!/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//.test(s)) s = "http://" + s;
    const m = /^(https?:\/\/[^/?#]+)(\/[^?#]*)?/i.exec(s);
    if (!m) throw new Error("Jellyfin 服务器地址无效");
    const origin = m[1].replace(/\/+$/, "");
    let basePath = (m[2] || "").replace(/\/+$/, "");
    if (basePath === "/") basePath = "";
    return origin + basePath;
  }

  function embyAuthHeader(deviceId, token) {
    let h =
      'MediaBrowser Client="Twilight Echo", Device="Android", DeviceId="' +
      deviceId +
      '", Version="1.0.0"';
    if (token) h += ', Token="' + token + '"';
    return h;
  }

  function httpRequestJson(opts) {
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
    if (res.status === 401 || res.status === 403) {
      throw new Error("Jellyfin 认证失败或会话已失效，请重新登录");
    }
    if (res.status < 200 || res.status >= 300) {
      throw new Error("Jellyfin 请求失败 (HTTP " + res.status + ")");
    }
    return body ? JSON.parse(body) : null;
  }

  function getAuth() {
    const auth = hostCall("settings.get", { key: "auth" });
    if (!auth || !auth.baseUrl || !auth.accessToken || !auth.userId) {
      throw new Error("请先登录 Jellyfin 服务器");
    }
    return auth;
  }

  function jellyfinGet(auth, pathAndQuery) {
    return httpRequestJson({
      url: auth.baseUrl + pathAndQuery,
      method: "GET",
      headers: [
        ["Accept", "application/json"],
        ["X-Emby-Token", auth.accessToken],
        ["X-Emby-Authorization", embyAuthHeader(auth.deviceId || "android", auth.accessToken)]
      ]
    });
  }

  function imageUrl(auth, itemId, tag) {
    if (!itemId) return undefined;
    const base = auth.baseUrl + "/Items/" + encodeURIComponent(String(itemId)) + "/Images/Primary?maxWidth=600";
    return tag ? base + "&tag=" + encodeURIComponent(String(tag)) : base;
  }

  function mapAudioItem(auth, item) {
    if (!item || !item.Id) return null;
    const id = String(item.Id);
    if (!id || id.length > 512) return null;
    const artists = Array.isArray(item.Artists) && item.Artists.length
      ? item.Artists.filter(Boolean).map(String)
      : item.AlbumArtist
        ? [String(item.AlbumArtist)]
        : [];
    const mediaSource = Array.isArray(item.MediaSources) && item.MediaSources[0] ? item.MediaSources[0] : null;
    const container = (mediaSource && mediaSource.Container) || item.Container || "";
    const bitrate = (mediaSource && mediaSource.Bitrate) || item.Bitrate || 0;
    const size = (mediaSource && mediaSource.Size) || item.Size || 0;
    const coverTargetId =
      item.ImageTags && item.ImageTags.Primary
        ? item.Id
        : item.AlbumId && item.AlbumPrimaryImageTag
          ? item.AlbumId
          : item.AlbumId || null;
    const coverTag =
      (item.ImageTags && item.ImageTags.Primary) || item.AlbumPrimaryImageTag || undefined;

    return {
      id,
      title: item.Name || "未知歌曲",
      artist: artists.join(" / "),
      artists,
      album: item.Album || "",
      albumId: item.AlbumId ? String(item.AlbumId) : undefined,
      duration: item.RunTimeTicks ? Number(item.RunTimeTicks) / 10000000 : 0,
      size: Number(size) > 0 ? Number(size) : undefined,
      format: container ? String(container).toUpperCase() : undefined,
      bitrate: Number(bitrate) > 0 ? Math.round(Number(bitrate) / 1000) : undefined,
      cover: coverTargetId ? imageUrl(auth, coverTargetId, coverTag) : undefined
    };
  }

  function loginWithServer(address, username, password) {
    const baseUrl = normalizeBaseUrl(address);
    const user = String(username || "");
    const pass = String(password || "");
    const existing = hostCall("settings.get", { key: "auth" });
    const deviceId = (existing && existing.deviceId) || randomHex(16);
    const res = httpRequestJson({
      url: baseUrl + "/Users/AuthenticateByName",
      method: "POST",
      headers: [
        ["Content-Type", "application/json"],
        ["Accept", "application/json"],
        ["X-Emby-Authorization", embyAuthHeader(deviceId, null)]
      ],
      text: JSON.stringify({ Username: user, Pw: pass })
    });
    if (!res || !res.AccessToken || !res.User || !res.User.Id) {
      throw new Error("Jellyfin 登录响应无效");
    }
    const auth = {
      baseUrl,
      accessToken: String(res.AccessToken),
      userId: String(res.User.Id),
      username: String(res.User.Name || user),
      deviceId
    };
    hostCall("settings.set", { key: "auth", value: auth });
    hostCall("settings.set", { key: "mediaHeaders", value: [["X-Emby-Token", auth.accessToken]] });
    return {
      loggedIn: true,
      profile: { userId: auth.userId, nickname: auth.username }
    };
  }

  function checkLogin() {
    const auth = hostCall("settings.get", { key: "auth" });
    if (!auth || !auth.baseUrl || !auth.accessToken || !auth.userId) {
      return { loggedIn: false };
    }
    return {
      loggedIn: true,
      profile: { userId: auth.userId, nickname: auth.username || "Jellyfin" }
    };
  }

  function logout() {
    hostCall("settings.delete", { key: "auth" });
    hostCall("settings.delete", { key: "mediaHeaders" });
    return { loggedIn: false };
  }

  function getLatestTracks() {
    const auth = getAuth();
    const res = jellyfinGet(
      auth,
      "/Users/" +
        encodeURIComponent(auth.userId) +
        "/Items/Latest?IncludeItemTypes=Audio&Limit=30&Fields=MediaSources"
    );
    const items = Array.isArray(res) ? res : (res && res.Items) || [];
    return { tracks: items.map((it) => mapAudioItem(auth, it)).filter(Boolean) };
  }

  function getFrequentTracks() {
    const auth = getAuth();
    const res = jellyfinGet(
      auth,
      "/Users/" +
        encodeURIComponent(auth.userId) +
        "/Items?IncludeItemTypes=Audio&Recursive=true&SortBy=PlayCount&SortOrder=Descending&Limit=30&Fields=MediaSources"
    );
    const items = (res && res.Items) || [];
    return { tracks: items.map((it) => mapAudioItem(auth, it)).filter(Boolean) };
  }

  function fetchUserLibrary() {
    const auth = getAuth();
    const uid = encodeURIComponent(auth.userId);
    const favRes = jellyfinGet(
      auth,
      "/Users/" + uid + "/Items?Filters=IsFavorite&IncludeItemTypes=Audio&Recursive=true&Limit=1"
    );
    const favCount = Number(favRes && favRes.TotalRecordCount) || 0;
    const favFirst = favRes && Array.isArray(favRes.Items) ? favRes.Items[0] : null;
    const likedPlaylist = {
      id: "__favorites__",
      name: "收藏歌曲",
      trackCount: favCount,
      cover: favFirst ? imageUrl(auth, favFirst.AlbumId || favFirst.Id) : undefined
    };

    const playlists = [];
    const seenIds = new Set();

    const plRes = jellyfinGet(
      auth,
      "/Users/" + uid + "/Items?IncludeItemTypes=Playlist&Recursive=true&Fields=ChildCount"
    );
    for (const pl of (plRes && plRes.Items) || []) {
      if (!pl || !pl.Id) continue;
      const id = String(pl.Id);
      if (seenIds.has(id)) continue;
      seenIds.add(id);
      playlists.push({
        id,
        name: pl.Name || "未命名歌单",
        trackCount: Number(pl.ChildCount) || 0,
        cover: pl.ImageTags && pl.ImageTags.Primary ? imageUrl(auth, id, pl.ImageTags.Primary) : undefined
      });
    }

    const viewsRes = jellyfinGet(auth, "/Users/" + uid + "/Views");
    for (const v of (viewsRes && viewsRes.Items) || []) {
      if (!v || !v.Id || v.CollectionType !== "music") continue;
      const id = String(v.Id);
      if (seenIds.has(id)) continue;
      seenIds.add(id);
      playlists.push({
        id,
        name: v.Name || "音乐媒体库",
        trackCount: Number(v.ChildCount) || 0,
        cover: v.ImageTags && v.ImageTags.Primary ? imageUrl(auth, id, v.ImageTags.Primary) : undefined
      });
    }

    return { likedPlaylist, playlists };
  }

  function fetchPlaylistTracksPage(id, offset, limit) {
    const auth = getAuth();
    const uid = encodeURIComponent(auth.userId);
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(200, Number(limit) || 100));
    const targetId = String(id || "");
    const filterOrParent =
      targetId === "__favorites__"
        ? "Filters=IsFavorite"
        : "ParentId=" + encodeURIComponent(targetId);
    const res = jellyfinGet(
      auth,
      "/Users/" +
        uid +
        "/Items?" +
        filterOrParent +
        "&IncludeItemTypes=Audio&Recursive=true&StartIndex=" +
        off +
        "&Limit=" +
        lim +
        "&Fields=MediaSources"
    );
    const items = ((res && res.Items) || []).map((it) => mapAudioItem(auth, it)).filter(Boolean);
    const total = Number(res && res.TotalRecordCount);
    const totalCount = Number.isFinite(total) ? total : off + items.length;
    const nextOffset = off + items.length;
    return {
      items,
      total: totalCount,
      hasMore: nextOffset < totalCount && items.length > 0,
      nextOffset
    };
  }

  function searchSongs(query, limit, offset) {
    const auth = getAuth();
    const uid = encodeURIComponent(auth.userId);
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(100, Number(limit) || 30));
    const res = jellyfinGet(
      auth,
      "/Users/" +
        uid +
        "/Items?SearchTerm=" +
        encodeURIComponent(String(query || "")) +
        "&IncludeItemTypes=Audio&Recursive=true&StartIndex=" +
        off +
        "&Limit=" +
        lim +
        "&Fields=MediaSources"
    );
    const items = ((res && res.Items) || []).map((it) => mapAudioItem(auth, it)).filter(Boolean);
    const total = Number(res && res.TotalRecordCount);
    const totalCount = Number.isFinite(total) ? total : off + items.length;
    const nextOffset = off + items.length;
    return {
      items,
      total: totalCount,
      hasMore: nextOffset < totalCount && items.length > 0,
      nextOffset
    };
  }

  function searchArtists(query, limit, offset) {
    const auth = getAuth();
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(100, Number(limit) || 30));
    const res = jellyfinGet(
      auth,
      "/Artists?SearchTerm=" +
        encodeURIComponent(String(query || "")) +
        "&UserId=" +
        encodeURIComponent(auth.userId) +
        "&StartIndex=" +
        off +
        "&Limit=" +
        lim
    );
    const items = ((res && res.Items) || []).map((a) => ({
      id: String(a.Id),
      name: a.Name || "未知歌手",
      albumSize: Number(a.AlbumCount) || 0,
      cover: a.ImageTags && a.ImageTags.Primary ? imageUrl(auth, a.Id, a.ImageTags.Primary) : undefined
    }));
    const total = Number(res && res.TotalRecordCount);
    const totalCount = Number.isFinite(total) ? total : off + items.length;
    const nextOffset = off + items.length;
    return {
      items,
      total: totalCount,
      hasMore: nextOffset < totalCount && items.length > 0,
      nextOffset
    };
  }

  function searchAlbums(query, limit, offset) {
    const auth = getAuth();
    const uid = encodeURIComponent(auth.userId);
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(100, Number(limit) || 30));
    const res = jellyfinGet(
      auth,
      "/Users/" +
        uid +
        "/Items?SearchTerm=" +
        encodeURIComponent(String(query || "")) +
        "&IncludeItemTypes=MusicAlbum&Recursive=true&StartIndex=" +
        off +
        "&Limit=" +
        lim
    );
    const items = ((res && res.Items) || []).map((al) => ({
      id: String(al.Id),
      name: al.Name || "未知专辑",
      artist: al.AlbumArtist || "",
      trackCount: Number(al.ChildCount) || 0,
      cover: al.ImageTags && al.ImageTags.Primary ? imageUrl(auth, al.Id, al.ImageTags.Primary) : undefined
    }));
    const total = Number(res && res.TotalRecordCount);
    const totalCount = Number.isFinite(total) ? total : off + items.length;
    const nextOffset = off + items.length;
    return {
      items,
      total: totalCount,
      hasMore: nextOffset < totalCount && items.length > 0,
      nextOffset
    };
  }

  function fetchAlbumTracks(albumId) {
    const auth = getAuth();
    const uid = encodeURIComponent(auth.userId);
    const res = jellyfinGet(
      auth,
      "/Users/" +
        uid +
        "/Items?ParentId=" +
        encodeURIComponent(String(albumId)) +
        "&IncludeItemTypes=Audio&Recursive=true&SortBy=ParentIndexNumber,IndexNumber,SortName&Fields=MediaSources"
    );
    const items = ((res && res.Items) || []).map((it) => mapAudioItem(auth, it)).filter(Boolean);
    return { tracks: items };
  }

  function fetchArtistTopSongs(artistId) {
    const auth = getAuth();
    const uid = encodeURIComponent(auth.userId);
    const res = jellyfinGet(
      auth,
      "/Users/" +
        uid +
        "/Items?ArtistIds=" +
        encodeURIComponent(String(artistId)) +
        "&IncludeItemTypes=Audio&Recursive=true&SortBy=PlayCount&SortOrder=Descending&Limit=50&Fields=MediaSources"
    );
    const items = ((res && res.Items) || []).map((it) => mapAudioItem(auth, it)).filter(Boolean);
    return { tracks: items };
  }

  function getPlaybackUrl(track) {
    const auth = getAuth();
    const id = track && track.id != null ? String(track.id) : "";
    if (!id) return null;
    const url =
      auth.baseUrl +
      "/Audio/" +
      encodeURIComponent(id) +
      "/stream?static=true&api_key=" +
      encodeURIComponent(auth.accessToken);
    return {
      url,
      headers: [["X-Emby-Token", auth.accessToken]]
    };
  }

  function formatLrcTime(ms) {
    const clamped = Math.max(0, Math.floor(ms));
    const min = Math.floor(clamped / 60000);
    const sec = Math.floor((clamped % 60000) / 1000);
    const rem = clamped % 1000;
    return (
      "[" +
      String(min).padStart(2, "0") +
      ":" +
      String(sec).padStart(2, "0") +
      "." +
      String(rem).padStart(3, "0") +
      "]"
    );
  }

  function getLyrics(track) {
    const auth = getAuth();
    const id = track && track.id != null ? String(track.id) : "";
    if (!id) return null;
    try {
      const res = jellyfinGet(auth, "/Audio/" + encodeURIComponent(id) + "/Lyrics");
      const lines = (res && res.Lyrics) || [];
      const timed = [];
      for (const line of lines) {
        if (line && typeof line.Start === "number" && line.Text != null) {
          timed.push(formatLrcTime(line.Start / 10000) + String(line.Text));
        }
      }
      if (timed.length > 0) return { lyrics: timed.join("\n") };
    } catch (_) {}
    return null;
  }

  const METHODS = {
    loginWithServer,
    checkLogin,
    logout,
    getLatestTracks,
    getFrequentTracks,
    fetchUserLibrary,
    fetchPlaylistTracksPage,
    searchSongs,
    searchArtists,
    searchAlbums,
    fetchAlbumTracks,
    fetchArtistTopSongs,
    getPlaybackUrl,
    getLyrics
  };

  const DESCRIPTOR = {
    id: "jellyfin",
    name: "Jellyfin",
    apiVersion: 2,
    capabilities: ["search", "library"],
    methods: Object.keys(METHODS),
    ui: {
      authType: "settings",
      streamingHome: {
        requiresLogin: true,
        subtitle: "Jellyfin 个人媒体服务器"
      },
      streamingSections: [
        { id: "latest", title: "最近添加", method: "getLatestTracks", args: [], requiresLogin: true },
        { id: "frequent", title: "常听曲目", method: "getFrequentTracks", args: [], requiresLogin: true }
      ],
      loginInstructions: "请输入 Jellyfin 服务器地址与账号密码。"
    },
    panels: []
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
          value = null;
        } else if (req.operation === "call") {
          const fn = METHODS[req.method];
          if (!fn) throw new Error("未知方法: " + req.method);
          value = fn.apply(null, args);
        } else if (req.operation === "command") {
          throw new Error("未知命令: " + req.command);
        } else {
          throw new Error("未知操作: " + req.operation);
        }
        return JSON.stringify({ ok: true, value: value === undefined ? null : value, notices });
      } catch (err) {
        return JSON.stringify({
          ok: false,
          error: String((err && err.message) || err || "Jellyfin 插件执行失败"),
          notices
        });
      }
    }
  };
})();
