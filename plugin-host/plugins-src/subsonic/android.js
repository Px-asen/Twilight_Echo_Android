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

  function bytesToHex(bytes) {
    let out = "";
    for (let i = 0; i < bytes.length; i++) {
      const b = bytes[i] & 0xff;
      out += HEX_CHARS[(b >> 4) & 15] + HEX_CHARS[b & 15];
    }
    return out;
  }

  function base64ToHex(b64) {
    return bytesToHex(base64ToBytes(b64));
  }

  function md5Hex(text) {
    const b64 = hostCall("crypto.hash", {
      algorithm: "md5",
      data: bytesToBase64(utf8ToBytes(text))
    });
    return base64ToHex(b64);
  }

  function httpJson(url) {
    const res = hostCall("http.request", { url, method: "GET", headers: [["Accept", "application/json"]] });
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
      throw new Error("Subsonic 认证失败，请检查账号或密码");
    }
    if (res.status < 200 || res.status >= 300) {
      throw new Error("Subsonic 请求失败 (HTTP " + res.status + ")");
    }
    return JSON.parse(body);
  }

  function normalizeBaseUrl(raw) {
    let s = String(raw || "").trim();
    if (!/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//.test(s)) s = "http://" + s;
    const m = /^(https?:\/\/[^/?#]+)(\/[^?#]*)?/i.exec(s);
    if (!m) throw new Error("Subsonic 服务器地址无效");
    const origin = m[1].replace(/\/+$/, "");
    let basePath = (m[2] || "").replace(/\/+$/, "");
    if (basePath === "/") basePath = "";
    return origin + basePath;
  }

  function buildAuthParams(auth) {
    const u = encodeURIComponent(auth.username);
    if (auth.useLegacyAuth) {
      const hexPass = bytesToHex(utf8ToBytes(auth.password));
      return "u=" + u + "&p=" + encodeURIComponent("enc:" + hexPass) + "&v=1.16.1&c=TwilightEcho&f=json";
    }
    const salt = bytesToHex(base64ToBytes(hostCall("crypto.random", { size: 6 })));
    const token = md5Hex(auth.password + salt);
    return "u=" + u + "&t=" + token + "&s=" + salt + "&v=1.16.1&c=TwilightEcho&f=json";
  }

  function subsonicCall(auth, endpoint, params) {
    const query = [];
    if (params) {
      for (const k of Object.keys(params)) {
        const v = params[k];
        if (v !== undefined && v !== null) {
          query.push(encodeURIComponent(k) + "=" + encodeURIComponent(String(v)));
        }
      }
    }
    query.push(buildAuthParams(auth));
    const url = auth.baseUrl + "/rest/" + endpoint + ".view?" + query.join("&");
    const json = httpJson(url);
    const resp = json && json["subsonic-response"];
    if (!resp) throw new Error("服务器未返回有效的 Subsonic 响应");
    if (resp.status !== "ok") {
      const msg = (resp.error && resp.error.message) || "Subsonic 接口返回错误";
      throw new Error(msg);
    }
    return resp;
  }

  function getAuth() {
    const auth = hostCall("settings.get", { key: "auth" });
    if (!auth || !auth.baseUrl || !auth.username) {
      throw new Error("请先登录 Subsonic / Navidrome 服务器");
    }
    return auth;
  }

  function coverUrl(auth, coverArtId, size) {
    if (!coverArtId) return undefined;
    return (
      auth.baseUrl +
      "/rest/getCoverArt.view?id=" +
      encodeURIComponent(String(coverArtId)) +
      "&size=" +
      (size || 600) +
      "&" +
      buildAuthParams(auth)
    );
  }

  function mapSong(auth, song) {
    if (!song || song.id == null) return null;
    const id = String(song.id);
    if (!id || id.length > 512) return null;
    return {
      id,
      title: song.title || "未知歌曲",
      artist: song.artist || "",
      album: song.album || "",
      albumId: song.albumId != null ? String(song.albumId) : undefined,
      duration: Number(song.duration) || 0,
      size: Number(song.size) > 0 ? Number(song.size) : undefined,
      format: song.suffix ? String(song.suffix).toUpperCase() : undefined,
      bitrate: Number(song.bitRate) > 0 ? Number(song.bitRate) : undefined,
      cover: coverUrl(auth, song.coverArt, 600)
    };
  }

  function loginWithServer(address, username, password) {
    const baseUrl = normalizeBaseUrl(address);
    const user = String(username || "");
    const pass = String(password || "");
    const existing = hostCall("settings.get", { key: "auth" });
    const useLegacyAuth = Boolean(existing && existing.useLegacyAuth);
    const auth = { baseUrl, username: user, password: pass, useLegacyAuth };
    subsonicCall(auth, "ping", {});
    hostCall("settings.set", { key: "auth", value: auth });
    return {
      loggedIn: true,
      profile: { userId: user, nickname: user }
    };
  }

  function checkLogin() {
    const auth = hostCall("settings.get", { key: "auth" });
    if (!auth || !auth.baseUrl || !auth.username) {
      return { loggedIn: false };
    }
    return {
      loggedIn: true,
      profile: { userId: auth.username, nickname: auth.username }
    };
  }

  function logout() {
    hostCall("settings.delete", { key: "auth" });
    return { loggedIn: false };
  }

  function tracksFromAlbumList(auth, listType) {
    const resp = subsonicCall(auth, "getAlbumList2", { type: listType, size: 6 });
    const albums = (resp.albumList2 && resp.albumList2.album) || [];
    const tracks = [];
    for (const album of albums) {
      if (!album || !album.id) continue;
      const detail = subsonicCall(auth, "getAlbum", { id: album.id });
      const songs = (detail.album && detail.album.song) || [];
      for (const s of songs) {
        const mapped = mapSong(auth, s);
        if (mapped) tracks.push(mapped);
        if (tracks.length >= 30) return { tracks };
      }
    }
    return { tracks };
  }

  function getRecentTracks() {
    return tracksFromAlbumList(getAuth(), "recent");
  }

  function getFrequentTracks() {
    return tracksFromAlbumList(getAuth(), "frequent");
  }

  function getRandomTracks() {
    const auth = getAuth();
    const resp = subsonicCall(auth, "getRandomSongs", { size: 30 });
    const songs = (resp.randomSongs && resp.randomSongs.song) || [];
    return { tracks: songs.map((s) => mapSong(auth, s)).filter(Boolean) };
  }

  function fetchUserLibrary() {
    const auth = getAuth();
    const starredResp = subsonicCall(auth, "getStarred2", {});
    const starredSongs = (starredResp.starred2 && starredResp.starred2.song) || [];
    const likedPlaylist = {
      id: "__starred__",
      name: "我喜欢的音乐",
      trackCount: starredSongs.length,
      cover: starredSongs.length > 0 ? coverUrl(auth, starredSongs[0].coverArt, 600) : undefined
    };

    const playlistsResp = subsonicCall(auth, "getPlaylists", {});
    const rawLists = (playlistsResp.playlists && playlistsResp.playlists.playlist) || [];
    const playlists = rawLists.map((pl) => ({
      id: String(pl.id),
      name: pl.name || "未命名歌单",
      trackCount: Number(pl.songCount) || 0,
      cover: coverUrl(auth, pl.coverArt, 600),
      creatorName: pl.owner || undefined
    }));

    return { likedPlaylist, playlists };
  }

  function fetchPlaylistTracksPage(id, offset, limit) {
    const auth = getAuth();
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(200, Number(limit) || 100));
    const targetId = String(id || "");
    let songs = [];
    if (targetId === "__starred__") {
      const resp = subsonicCall(auth, "getStarred2", {});
      songs = (resp.starred2 && resp.starred2.song) || [];
    } else if (targetId.startsWith("album:")) {
      const resp = subsonicCall(auth, "getAlbum", { id: targetId.slice(6) });
      songs = (resp.album && resp.album.song) || [];
    } else {
      const resp = subsonicCall(auth, "getPlaylist", { id: targetId });
      songs = (resp.playlist && resp.playlist.entry) || [];
    }
    const all = songs.map((s) => mapSong(auth, s)).filter(Boolean);
    const items = all.slice(off, off + lim);
    const nextOffset = off + items.length;
    return {
      items,
      total: all.length,
      hasMore: nextOffset < all.length,
      nextOffset
    };
  }

  function searchSongs(query, limit, offset) {
    const auth = getAuth();
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(100, Number(limit) || 30));
    const resp = subsonicCall(auth, "search3", {
      query: String(query || ""),
      songCount: lim,
      songOffset: off,
      artistCount: 0,
      albumCount: 0
    });
    const songs = (resp.searchResult3 && resp.searchResult3.song) || [];
    const items = songs.map((s) => mapSong(auth, s)).filter(Boolean);
    return {
      items,
      total: off + items.length + (items.length >= lim ? 1 : 0),
      hasMore: items.length >= lim,
      nextOffset: off + items.length
    };
  }

  function searchArtists(query, limit, offset) {
    const auth = getAuth();
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(100, Number(limit) || 30));
    const resp = subsonicCall(auth, "search3", {
      query: String(query || ""),
      songCount: 0,
      artistCount: lim,
      artistOffset: off,
      albumCount: 0
    });
    const artists = (resp.searchResult3 && resp.searchResult3.artist) || [];
    const items = artists.map((a) => ({
      id: String(a.id),
      name: a.name || "未知歌手",
      albumSize: Number(a.albumCount) || 0,
      cover: coverUrl(auth, a.coverArt, 600)
    }));
    return {
      items,
      total: off + items.length + (items.length >= lim ? 1 : 0),
      hasMore: items.length >= lim,
      nextOffset: off + items.length
    };
  }

  function searchAlbums(query, limit, offset) {
    const auth = getAuth();
    const off = Math.max(0, Number(offset) || 0);
    const lim = Math.max(1, Math.min(100, Number(limit) || 30));
    const resp = subsonicCall(auth, "search3", {
      query: String(query || ""),
      songCount: 0,
      artistCount: 0,
      albumCount: lim,
      albumOffset: off
    });
    const albums = (resp.searchResult3 && resp.searchResult3.album) || [];
    const items = albums.map((al) => ({
      id: String(al.id),
      name: al.name || "未知专辑",
      artist: al.artist || "",
      trackCount: Number(al.songCount) || 0,
      cover: coverUrl(auth, al.coverArt, 600)
    }));
    return {
      items,
      total: off + items.length + (items.length >= lim ? 1 : 0),
      hasMore: items.length >= lim,
      nextOffset: off + items.length
    };
  }

  function fetchAlbumTracks(albumId) {
    const auth = getAuth();
    const resp = subsonicCall(auth, "getAlbum", { id: String(albumId) });
    const songs = (resp.album && resp.album.song) || [];
    return { tracks: songs.map((s) => mapSong(auth, s)).filter(Boolean) };
  }

  function fetchArtistTopSongs(artistId) {
    const auth = getAuth();
    const artistResp = subsonicCall(auth, "getArtist", { id: String(artistId) });
    const artistObj = artistResp.artist || {};
    if (artistObj.name) {
      try {
        const topResp = subsonicCall(auth, "getTopSongs", { artist: artistObj.name, count: 50 });
        const topSongs = (topResp.topSongs && topResp.topSongs.song) || [];
        if (topSongs.length > 0) {
          return { tracks: topSongs.map((s) => mapSong(auth, s)).filter(Boolean) };
        }
      } catch (_) {}
    }
    const albums = artistObj.album || [];
    const tracks = [];
    for (const al of albums.slice(0, 6)) {
      const alResp = subsonicCall(auth, "getAlbum", { id: String(al.id) });
      const songs = (alResp.album && alResp.album.song) || [];
      for (const s of songs) {
        const mapped = mapSong(auth, s);
        if (mapped) tracks.push(mapped);
        if (tracks.length >= 50) return { tracks };
      }
    }
    return { tracks };
  }

  function getPlaybackUrl(track) {
    const auth = getAuth();
    const id = track && track.id != null ? String(track.id) : "";
    if (!id) return null;
    const url =
      auth.baseUrl +
      "/rest/stream.view?id=" +
      encodeURIComponent(id) +
      "&format=raw&" +
      buildAuthParams(auth);
    return { url, headers: [] };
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

  function structuredLrc(item) {
    if (item.synced === false || !Array.isArray(item.line)) return "";
    const offset = Number.isFinite(item.offset) ? item.offset : 0;
    return item.line
      .filter(line => line && Number.isFinite(line.start) && typeof line.value === "string" && line.value.trim())
      .map(line => formatLrcTime(line.start - offset) + line.value.trim())
      .join("\n");
  }

  function getLyrics(track) {
    const auth = getAuth();
    const id = track && track.id != null ? String(track.id) : "";
    if (id) {
      try {
        let response;
        try {
          response = subsonicCall(auth, "getLyricsBySongId", { id, enhanced: true });
        } catch (_) {
          response = subsonicCall(auth, "getLyricsBySongId", { id });
        }
        const entries = response.lyricsList && response.lyricsList.structuredLyrics;
        if (Array.isArray(entries)) {
          const tracks = entries.filter(Boolean);
          const originals = tracks.filter(item => !item.kind || item.kind === "main");
          const lyrics = originals.map(structuredLrc).find(Boolean);
          if (lyrics) {
            const translatedLyrics = tracks.filter(item => item.kind === "translation")
              .map(structuredLrc).find(lrc => lrc && lrc !== lyrics);
            return { lyrics, translatedLyrics: translatedLyrics || null };
          }
        }
      } catch (_) {}
    }
    if (track && (track.artist || track.title)) {
      try {
        const resp = subsonicCall(auth, "getLyrics", {
          artist: track.artist || "",
          title: track.title || ""
        });
        const value = resp.lyrics && resp.lyrics.value;
        if (typeof value === "string" && value.trim()) {
          return { lyrics: value };
        }
      } catch (_) {}
    }
    return null;
  }

  function settingsPanel() {
    const auth = hostCall("settings.get", { key: "auth" }) || {};
    return {
      kind: "settings-form",
      submitCommand: "subsonic.saveSettings",
      notice: "默认使用更安全的加盐 MD5 Token 认证；仅在连接极早期 Subsonic 服务器时开启旧版兼容认证。",
      fields: [
        {
          key: "useLegacyAuth",
          label: "使用旧版兼容认证 (enc:hex)",
          type: "toggle",
          value: Boolean(auth.useLegacyAuth)
        }
      ]
    };
  }

  function saveSettings(values) {
    const auth = hostCall("settings.get", { key: "auth" }) || {};
    const legacyRaw = values && values.useLegacyAuth;
    auth.useLegacyAuth = legacyRaw === true || legacyRaw === "true";
    hostCall("settings.set", { key: "auth", value: auth });
    return {
      message: "Subsonic 认证设置已保存",
      form: settingsPanel()
    };
  }

  const METHODS = {
    loginWithServer,
    checkLogin,
    logout,
    getRecentTracks,
    getRandomTracks,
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

  const COMMANDS = {
    "subsonic.settingsPanel": settingsPanel,
    "subsonic.saveSettings": saveSettings
  };

  const DESCRIPTOR = {
    id: "subsonic",
    name: "Subsonic / Navidrome",
    apiVersion: 2,
    capabilities: ["search", "library"],
    methods: Object.keys(METHODS),
    ui: {
      authType: "settings",
      streamingHome: {
        requiresLogin: true,
        subtitle: "Subsonic / OpenSubsonic / Navidrome 个人音乐服务器"
      },
      streamingSections: [
        { id: "recent", title: "最近播放", method: "getRecentTracks", args: [], requiresLogin: true },
        { id: "random", title: "随机漫步", method: "getRandomTracks", args: [], requiresLogin: true },
        { id: "frequent", title: "最多播放", method: "getFrequentTracks", args: [], requiresLogin: true }
      ],
      loginInstructions: "请输入 Subsonic 或 Navidrome 服务器地址与账号密码。"
    },
    panels: [
      {
        id: "connection",
        title: "Subsonic 认证方式",
        description: "切换 Token 认证或旧版兼容认证",
        command: "subsonic.settingsPanel"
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
          error: String((err && err.message) || err || "Subsonic 插件执行失败"),
          notices
        });
      }
    }
  };
})();
