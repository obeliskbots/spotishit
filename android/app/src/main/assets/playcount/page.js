/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

/*
 * Play count page script.
 *
 * Runs at document start inside the Spotify Web Player page that Spotishit keeps in a hidden
 * WebView while "Count plays on Spotify" is on (see com.music.spotui.playcount.PlayCountPage).
 * The page plays the same track as Spotishit's own player, so the listen is recorded by Spotify
 * as an ordinary Web Player play. This script:
 *
 *  - keeps every media element of the page muted, so only Spotishit is heard and the page never
 *    asks Android for audio focus (Chromium requests focus only for media that can be heard);
 *  - names the page's playback device "__DEVICE_NAME__" and reports its device id;
 *  - forwards the Spotify Connect player commands that reach the page from other devices, so
 *    Spotishit's player can follow them;
 *  - reports the page player's state, and runs pause, resume and seek on the page player.
 *
 * Host -> page: window.__spPlayCount.run({cmd, ...})
 * Page -> host: one JSON string per message through window.SpotishitPlayCount.postMessage:
 *   {t:"ready"} | {t:"device", id, name} | {t:"state", ...} | {t:"command", text} | {t:"log", m}
 */
(function () {
  if (window.__spPlayCount) return;

  var DEVICE_NAME = "__DEVICE_NAME__";
  // Elements are muted and also kept at a volume too low to hear, in case a mute is undone. The
  // page reports itself visible (below), so Chromium keeps muted media playing.
  var INAUDIBLE = 0.001;

  function post(message) {
    try {
      var channel = window.SpotishitPlayCount;
      if (channel && typeof channel.postMessage === "function") channel.postMessage(JSON.stringify(message));
    } catch (e) { /* the host is gone */ }
  }

  function log(text) { post({ t: "log", m: String(text).slice(0, 300) }); }

  // The page is never on screen. It is told that it is visible so that its timers are not slowed
  // down the way a background tab's are, which would delay its replies to Spotify Connect.
  try {
    Object.defineProperty(Document.prototype, "hidden", { configurable: true, get: function () { return false; } });
    Object.defineProperty(Document.prototype, "visibilityState", { configurable: true, get: function () { return "visible"; } });
    document.addEventListener("visibilitychange", function (e) { e.stopImmediatePropagation(); }, true);
  } catch (e) { /* the real values stay */ }

  // ---- inaudible media -------------------------------------------------------------------

  try {
    var proto = HTMLMediaElement.prototype;
    var volume = Object.getOwnPropertyDescriptor(proto, "volume");
    var muted = Object.getOwnPropertyDescriptor(proto, "muted");
    var play = proto.play;
    var quiet = function (el) {
      try {
        if (!muted.get.call(el)) muted.set.call(el, true);
        if (volume.get.call(el) > INAUDIBLE) volume.set.call(el, INAUDIBLE);
      } catch (e) { /* not a usable element */ }
    };
    // The page reads back the volume and mute state it asked for; the element itself stays muted.
    Object.defineProperty(proto, "volume", {
      configurable: true,
      get: function () { return typeof this.__spAsked === "number" ? this.__spAsked : volume.get.call(this); },
      set: function (v) { this.__spAsked = Number(v); volume.set.call(this, Math.min(Number(v) || 0, INAUDIBLE)); }
    });
    Object.defineProperty(proto, "muted", {
      configurable: true,
      get: function () { return !!this.__spMuted; },
      set: function (v) { this.__spMuted = !!v; quiet(this); }
    });
    proto.play = function () { quiet(this); return play.apply(this, arguments); };
    document.addEventListener("playing", function (e) { if (e.target instanceof HTMLMediaElement) quiet(e.target); }, true);
    document.addEventListener("volumechange", function (e) { if (e.target instanceof HTMLMediaElement) quiet(e.target); }, true);
  } catch (e) { log("media guard not installed: " + e); }

  // ---- device name and id ---------------------------------------------------------------

  var deviceId = "";
  var reportDevice = function (id, name) {
    if (!id || id === deviceId) return;
    deviceId = id;
    post({ t: "device", id: id, name: name || DEVICE_NAME });
  };

  // The page registers its playback device with a JSON body that carries the device id and the
  // name other Spotify apps show. Only the name is changed. The id is reported once Spotify has
  // accepted the registration, because commands for a device it does not know yet are refused.
  var registering = "";
  var rename = function (url, body) {
    if (typeof body !== "string" || body.charAt(0) !== "{") return body;
    var path = String(url).split("?")[0];
    if (!/\/track-playback\/v1\/devices$/.test(path)) return body;
    try {
      var json = JSON.parse(body);
      var device = json && json.device;
      if (!device) return body;
      if (device.device_id) registering = device.device_id;
      if (typeof device.name === "string" && device.name !== DEVICE_NAME) {
        device.name = DEVICE_NAME;
        return JSON.stringify(json);
      }
    } catch (e) { /* the body is left unchanged */ }
    return body;
  };

  try {
    var ownFetch = window.fetch;
    window.fetch = function (input, init) {
      try {
        var url = typeof input === "string" ? input : (input && input.url) || "";
        var method = (init && init.method) || (input && input.method) || "GET";
        var registration = false;
        if (init && String(method).toUpperCase() === "POST" && init.body) {
          registering = "";
          var changed = rename(url, init.body);
          registration = registering !== "";
          if (changed !== init.body) init = Object.assign({}, init, { body: changed });
        }
      } catch (e) { /* sent as the page asked */ }
      var result = ownFetch.call(this, input, init);
      if (registration) {
        var id = registering;
        result.then(function (response) {
          if (response && response.ok) reportDevice(id, DEVICE_NAME);
        }).catch(function () {});
      }
      return result;
    };
  } catch (e) { log("fetch wrapper not installed: " + e); }

  // ---- Spotify Connect commands ---------------------------------------------------------

  // Player commands reach the page over its dealer WebSocket: Spotify Connect commands and the
  // track-playback states Spotify sends after each change of the page's playback. They are
  // forwarded unchanged; the page still answers and runs them itself.
  try {
    var OwnSocket = window.WebSocket;
    var Watched = function (url, protocols) {
      var socket = protocols === undefined ? new OwnSocket(url) : new OwnSocket(url, protocols);
      if (/dealer/.test(String(url))) {
        socket.addEventListener("message", function (event) {
          var text = event.data;
          if (typeof text === "string" && (text.indexOf("hm://connect-state/v1/player/command") >= 0 ||
              text.indexOf("hm://track-playback/v1/command") >= 0)) {
            post({ t: "command", text: text });
          }
        });
      }
      return socket;
    };
    Watched.prototype = OwnSocket.prototype;
    ["CONNECTING", "OPEN", "CLOSING", "CLOSED"].forEach(function (k) { Watched[k] = OwnSocket[k]; });
    window.WebSocket = Watched;
  } catch (e) { log("socket observer not installed: " + e); }

  // ---- page player ----------------------------------------------------------------------

  var services = null;

  // The Web Player keeps its services in a registry handed down its React tree.
  var findRegistry = function () {
    var root = document.getElementById("main") || document.body;
    if (!root) return null;
    var nodes = [root].concat(Array.prototype.slice.call(root.querySelectorAll("*"), 0, 400));
    for (var i = 0; i < nodes.length; i++) {
      var key = Object.keys(nodes[i]).find(function (k) { return k.indexOf("__reactContainer$") === 0; });
      if (!key) continue;
      var stack = [nodes[i][key]];
      var steps = 0;
      while (stack.length && steps++ < 20000) {
        var fiber = stack.pop();
        var value = fiber && fiber.memoizedProps && fiber.memoizedProps.value;
        if (value && typeof value === "object" && typeof value.getRegistry === "function") return value.getRegistry();
        if (fiber && fiber.sibling) stack.push(fiber.sibling);
        if (fiber && fiber.child) stack.push(fiber.child);
      }
    }
    return null;
  };

  var resolve = function () {
    var registry = findRegistry();
    if (!registry || !registry._map) return null;
    var keys = {};
    registry._map.forEach(function (_, key) { if (key && key.description) keys[key.description] = key; });
    var get = function (name) { try { return keys[name] ? registry.resolve(keys[name]) : null; } catch (e) { return null; } };
    var player = get("PlayerAPI");
    if (!player || typeof player.getState !== "function") return null;
    return { player: player, devices: get("ConnectDevicesAPI"), sdk: get("PlayerSDK") };
  };

  var isAd = function (item) {
    return !!item && (item.type === "ad" || /^spotify:ad:/.test(item.uri || "") || item.provider === "ad" ||
      !!(item.metadata && (item.metadata.is_advertisement === "true" || item.metadata.is_advertisement === true)));
  };

  var localActive = null;
  var readActive = function () {
    if (!services || !services.devices || typeof services.devices.getDevices !== "function") return;
    Promise.resolve(services.devices.getDevices()).then(function (list) {
      var me = (list || []).find(function (d) { return d && d.isLocal; });
      if (!me) return;
      localActive = !!me.isActive;
      // A fallback for a registration that was not seen: the device list names it later.
      if (me.id && Date.now() - started > 15000) reportDevice(me.id, me.name);
    }).catch(function () {});
  };

  var lastJson = "";
  var pushState = function (force) {
    if (!services) return;
    var s = null;
    try { s = services.player.getState(); } catch (e) { return; }
    if (!s) return;
    var item = s.item || null;
    var state = {
      t: "state",
      uri: item ? item.uri : null,
      ad: isAd(item),
      paused: !!s.isPaused,
      buffering: !!s.isBuffering,
      positionMs: Number(s.positionAsOfTimestamp) || 0,
      timestamp: Number(s.timestamp) || Date.now(),
      durationMs: Number(s.duration) || 0,
      active: localActive
    };
    var json = JSON.stringify([state.uri, state.ad, state.paused, state.buffering, state.positionMs, state.durationMs, state.active]);
    if (!force && json === lastJson) return;
    lastJson = json;
    post(state);
  };

  var commands = {
    pause: function () { return services.player.pause(); },
    resume: function () { return services.player.resume(); },
    seek: function (a) { return services.player.seekTo(Number(a.positionMs) || 0); },
    // The page streams at its lowest quality: its audio is never heard.
    lowQuality: function () {
      var harmony = services.sdk && services.sdk.harmony;
      var target = [harmony && harmony._streamer, harmony].find(function (t) { return t && typeof t.setMediaPlaybackQuality === "function"; });
      return target ? target.setMediaPlaybackQuality({ audio: "low" }) : null;
    },
    state: function () { readActive(); pushState(true); return true; }
  };

  window.__spPlayCount = {
    run: function (a) {
      if (!services || !a || !commands[a.cmd]) return false;
      try {
        Promise.resolve(commands[a.cmd](a)).catch(function (e) { log(a.cmd + " failed: " + (e && e.message || e)); });
      } catch (e) { log(a.cmd + " failed: " + e); }
      return true;
    }
  };

  var started = Date.now();
  var boot = function () {
    if (!document.body) { setTimeout(boot, 250); return; }
    services = resolve();
    if (!services) {
      if (Date.now() - started < 90000) setTimeout(boot, 500);
      else post({ t: "error", m: "player services not found" });
      return;
    }
    try {
      var events = services.player.getEvents && services.player.getEvents();
      if (events && typeof events.addListener === "function") events.addListener("update", function () { pushState(false); });
    } catch (e) { /* polled below */ }
    readActive();
    post({ t: "ready" });
    pushState(true);
    setInterval(function () { readActive(); pushState(false); }, 2000);
  };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", boot);
  else boot();
})();
