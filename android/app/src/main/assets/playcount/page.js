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
 *  - names the page's playback device "__DEVICE_NAME__", registers it without volume control
 *    (so a Spotify app on the phone does not take the volume keys for it), and reports its id;
 *  - forwards the Spotify Connect player commands that reach the page from other devices, so
 *    Spotishit's player can follow them;
 *  - reports the page player's state with its shuffle and repeat, and runs pause, resume, seek,
 *    shuffle and repeat on the page player;
 *  - keeps the page small: no service worker, and an interface that is never drawn (see "interface"
 *    below), because the page's player works without either;
 *  - plays songs at the speed Spotishit plays at (the rate command, 0.5x to 2x), so the page keeps
 *    step with what the listener hears;
 *  - while "Leave out advertisements" is on (shortAds), changes each track-playback reply so a
 *    song whose end leads to an advertisement item leads to the song after it instead (see
 *    withoutAds), plays an advertisement item that the player starts anyway at the highest
 *    playback rate the browser allows, still muted, so the page reaches the real track sooner,
 *    and reports whether the player's queue holds an advertisement item (PageAdFilter uses this
 *    to let that item's own requests through).
 *
 * Host -> page: window.__spPlayCount.run({cmd, ...})
 * Page -> host: one JSON string per message through window.SpotishitPlayCount.postMessage:
 *   {t:"ready"} | {t:"device", id, name} | {t:"state", ...} | {t:"command", text} | {t:"log", m}
 *   | {t:"queue", ad}
 */
(function () {
  if (window.__spPlayCount) return;

  var DEVICE_NAME = "__DEVICE_NAME__";
  // Elements are muted and also kept at a volume too low to hear, in case a mute is undone. The
  // page reports itself visible (below), so Chromium keeps muted media playing.
  var INAUDIBLE = 0.001;
  // "Leave out advertisements": set by the host when the page loads and by the adMode command.
  var shortAds = "__SHORT_ADS__" === "1";
  // The highest rate Chromium accepts for a media element.
  var AD_RATE = 16;
  // Media elements the page has played, including ones never attached to the document.
  var seenMedia = [];
  var rememberMedia = function (el) {
    if (!el || seenMedia.indexOf(el) >= 0) return;
    seenMedia.push(el);
    if (seenMedia.length > 8) seenMedia.shift();
  };
  var adNow = false;
  // The speed Spotishit plays at, set by the rate command. Songs play at it on the page too, so the
  // page keeps step with what the listener hears; the host sends 1 while it replays missed plays.
  var musicRate = 1;

  // An advertisement item plays at AD_RATE; every element changed here returns to the music rate
  // as soon as the player shows a track again.
  var fastIfAd = function (el) {
    try {
      if (!shortAds || !adNow || !el) return;
      if (el.playbackRate !== AD_RATE) { el.__spRate = true; el.playbackRate = AD_RATE; }
    } catch (e) { /* the element keeps its rate */ }
  };
  // Gives an element the rate it should have now: AD_RATE for a shortened advertisement, otherwise
  // the music rate. The default rate is set as well, because loading a new source resets an
  // element's rate to its default rate.
  var applyRate = function (el) {
    try {
      if (!el) return;
      if (shortAds && adNow) { fastIfAd(el); return; }
      if (musicRate !== 1) {
        el.__spRate = true;
        if (el.defaultPlaybackRate !== musicRate) el.defaultPlaybackRate = musicRate;
        if (el.playbackRate !== musicRate) el.playbackRate = musicRate;
      } else if (el.__spRate) {
        el.__spRate = false;
        el.defaultPlaybackRate = 1;
        el.playbackRate = 1;
      }
    } catch (e) { /* the element keeps its rate */ }
  };
  var refreshRates = function () {
    var elements = seenMedia.concat(Array.prototype.slice.call(document.querySelectorAll("audio,video")));
    elements.forEach(applyRate);
  };
  var setAdNow = function (value) {
    if (adNow === value) return;
    adNow = value;
    refreshRates();
    if (adNow && shortAds) log("advertisement item: played muted at " + AD_RATE + "x");
  };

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

  // Because the page counts as visible, Chromium would lay out, paint and animate the Web Player's
  // interface at the display's refresh rate, and drive that from Spotishit's main thread, although
  // nothing of it is ever drawn. The document is therefore not rendered at all, CSS animations are
  // off, and animation-frame callbacks run at most twice a second. Media and timers are unaffected.
  try {
    var unrendered = document.createElement("style");
    unrendered.textContent = "html,body{display:none!important}" +
      "*,*::before,*::after{animation:none!important;transition:none!important}";
    (document.head || document.documentElement).appendChild(unrendered);
    window.requestAnimationFrame = function (callback) {
      return window.setTimeout(function () { callback(performance.now()); }, 500);
    };
    window.cancelAnimationFrame = function (id) { window.clearTimeout(id); };
  } catch (e) { /* the page renders normally */ }

  // ---- service worker --------------------------------------------------------------------

  // The Web Player's service worker downloads every part of the site in advance (about 260 files,
  // again for each release) and keeps copies of its replies. The hidden page needs a few of them, so
  // it reports that it has no service workers, which the Web Player checks for. A worker and the
  // copies left by an earlier load are removed.
  try {
    if (navigator.serviceWorker) {
      navigator.serviceWorker.getRegistrations().then(function (list) {
        list.forEach(function (registration) { registration.unregister(); });
      }).catch(function () {});
      if (window.caches) {
        caches.keys().then(function (names) { names.forEach(function (name) { caches.delete(name); }); }).catch(function () {});
      }
      delete Navigator.prototype.serviceWorker;
    }
  } catch (e) { log("service worker kept: " + e); }

  // ---- interface -------------------------------------------------------------------------

  // The Web Player creates its services (player, devices, streaming) first and hands them to React,
  // which then builds the interface: about 1,800 elements that are drawn again with every change of
  // the player and that load the home page, the library and their scripts. React does all of its work
  // in empty messages (null) it sends to itself over a MessageChannel; the messages of other scripts,
  // such as reCAPTCHA, carry data. React's first message after the player exists is kept back, so the
  // interface is never built, and the services are read from the registry they were entered in. The
  // interface is built as usual when the registry was not seen, or when the page is not signed in: it
  // then leads to the sign-in page, which the host recognises.
  var PLAYER = Symbol.for("PlayerAPI");
  var registry = null;
  var interfaceHeld = false;
  var service = function (name) {
    var entry = registry && registry.get(Symbol.for(name));
    return (entry && entry.instance) || null;
  };
  var playerReady = function () {
    var player = service("PlayerAPI");
    return !!player && typeof player.getState === "function";
  };
  var signedIn = function () {
    try {
      return JSON.parse(atob(document.getElementById("appServerConfig").textContent)).isAnonymous === false;
    } catch (e) { return false; }
  };
  try {
    var ownSet = Map.prototype.set;
    Map.prototype.set = function (key, value) {
      if (key === PLAYER) {
        registry = this;
        Map.prototype.set = ownSet;
      }
      return ownSet.call(this, key, value);
    };
    var OwnChannel = window.MessageChannel;
    var onmessage = Object.getOwnPropertyDescriptor(MessagePort.prototype, "onmessage");
    window.MessageChannel = function () {
      var channel = new OwnChannel();
      Object.defineProperty(channel.port1, "onmessage", {
        configurable: true,
        get: function () { return onmessage.get.call(this); },
        set: function (work) {
          onmessage.set.call(this, function (event) {
            if (event.data !== null || !(interfaceHeld || (playerReady() && signedIn()))) {
              work.call(this, event);
            } else if (!interfaceHeld) {
              interfaceHeld = true;
              boot();
            }
          });
        }
      });
      return channel;
    };
  } catch (e) { log("the interface is built: " + e); }

  // Some tracks come with a short looping video that the Web Player shows beside the track. The
  // page is never on screen, so it reports that it cannot play video codecs: the player then
  // neither downloads nor decodes those videos, and no hardware video decoder runs for the whole
  // track. Track audio arrives as audio-only streams (for example audio/mp4 with mp4a) and is
  // unaffected.
  try {
    var VIDEO_CODEC = /\b(avc[13]|hev1|hvc1|vp0?[89]|av01|dvh[1e])/i;
    var declined = false;
    var isVideo = function (type) { return VIDEO_CODEC.test(String(type)); };
    var decline = function () { if (!declined) { declined = true; log("video streams declined"); } };
    var supported = MediaSource.isTypeSupported;
    MediaSource.isTypeSupported = function (type) {
      if (isVideo(type)) { decline(); return false; }
      return supported.call(MediaSource, type);
    };
    var addSourceBuffer = MediaSource.prototype.addSourceBuffer;
    MediaSource.prototype.addSourceBuffer = function (type) {
      if (isVideo(type)) { decline(); throw new DOMException("Video is not played on this page", "NotSupportedError"); }
      return addSourceBuffer.apply(this, arguments);
    };
    var canPlayType = HTMLMediaElement.prototype.canPlayType;
    HTMLMediaElement.prototype.canPlayType = function (type) {
      return isVideo(type) ? "" : canPlayType.apply(this, arguments);
    };
  } catch (e) { log("video guard not installed: " + e); }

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
    proto.play = function () { quiet(this); rememberMedia(this); applyRate(this); return play.apply(this, arguments); };
    document.addEventListener("playing", function (e) { if (e.target instanceof HTMLMediaElement) { quiet(e.target); applyRate(e.target); } }, true);
    document.addEventListener("volumechange", function (e) { if (e.target instanceof HTMLMediaElement) quiet(e.target); }, true);
    document.addEventListener("timeupdate", function (e) { if (adNow && e.target instanceof HTMLMediaElement) fastIfAd(e.target); }, true);
  } catch (e) { log("media guard not installed: " + e); }

  // ---- device name and id ---------------------------------------------------------------

  var deviceId = "";
  var reportDevice = function (id, name) {
    if (!id || id === deviceId) return;
    deviceId = id;
    post({ t: "device", id: id, name: name || DEVICE_NAME });
  };

  // The page registers its playback device with a JSON body that carries the device id, the
  // name other Spotify apps show and what the device can do. The name is changed, and the device
  // is registered without volume control: its audio is muted, and a Spotify app on the same phone
  // that shows the device as playing would otherwise take the phone's volume keys for that
  // device's volume instead of leaving them to the music the listener hears. The id is reported
  // once Spotify has accepted the registration, because commands for a device it does not know
  // yet are refused.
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
      var changed = false;
      if (typeof device.name === "string" && device.name !== DEVICE_NAME) {
        device.name = DEVICE_NAME;
        changed = true;
      }
      var caps = device.capabilities;
      if (caps && typeof caps === "object") {
        if (caps.change_volume !== false) {
          caps.change_volume = false;
          changed = true;
        }
        log("device registered without volume control (" + Object.keys(caps).join(",") + ")");
      }
      if (changed) return JSON.stringify(json);
    } catch (e) { /* the body is left unchanged */ }
    return body;
  };

  // A track-playback reply carries the player's queue ("state_machine"). Whether it names an
  // advertisement item is reported to the host.
  var AD_HINT = /"AD"|spotify:ad:|"is_advertisement"\s*:\s*"?true|"ad_id"\s*:\s*"[^"]/;

  // A track of the state machine that is an advertisement item: content_type "AD", or metadata
  // that marks it (is_advertisement true, a spotify:ad: uri, an ad_id). A song whose title merely
  // contains "ad" is not one.
  var isAdTrack = function (track) {
    if (!track || typeof track !== "object") return false;
    if (track.content_type === "AD") return true;
    var meta = track.metadata;
    if (!meta || typeof meta !== "object") return false;
    if (String(meta.is_advertisement).toLowerCase() === "true") return true;
    if (typeof meta.uri === "string" && meta.uri.indexOf("spotify:ad:") === 0) return true;
    return typeof meta.ad_id === "string" && meta.ad_id.trim() !== "";
  };

  // While "Leave out advertisements" is on, the reply's state machine is changed before the Web
  // Player reads it: a song state whose "advance" (what follows when the song ends) leads to an
  // advertisement item takes its "skip_next" target instead, when that target is a song. The
  // player then goes from one song to the next one, as Spotishit does, and the page keeps
  // following Spotishit's songs. Advertisement states themselves are left in place. The rule is
  // adapted from Revera's bridge/AdBlock.kt (caruno-git/Revera, GPL-3.0). Returns the text
  // unchanged when nothing applies or the reply cannot be read.
  var withoutAds = function (text) {
    if (!shortAds || typeof text !== "string" || text.indexOf('"state_machine"') < 0 || !AD_HINT.test(text)) return text;
    try {
      var root = JSON.parse(text);
      var machine = root && root.state_machine;
      var tracks = machine && machine.tracks;
      var states = machine && machine.states;
      if (!Array.isArray(tracks) || !Array.isArray(states)) return text;
      var number = function (value) {
        var n = typeof value === "number" ? value : parseInt(value, 10);
        return isNaN(n) ? null : n;
      };
      var isAdState = function (i) {
        var state = i === null ? null : states[i];
        var t = state && number(state.track);
        return t !== null && t !== undefined && isAdTrack(tracks[t]);
      };
      var changed = 0;
      for (var i = 0; i < states.length; i++) {
        var state = states[i];
        if (!state || typeof state !== "object" || isAdState(i)) continue;
        var ways = state.transitions;
        if (!ways || !ways.advance || !ways.skip_next) continue;
        var advance = number(ways.advance.state_index);
        var skip = number(ways.skip_next.state_index);
        if (advance === null || skip === null || !isAdState(advance) || isAdState(skip)) continue;
        ways.advance = ways.skip_next;
        changed++;
      }
      if (!changed) return text;
      log("advertisement item left out of the player's queue (" + changed + ")");
      return JSON.stringify(root);
    } catch (e) {
      return text;
    }
  };

  // Gives the page a track-playback reply whose state machine withoutAds changed. Headers that
  // describe the original body's length or encoding are not copied to the new body.
  var replyWithoutAds = function (result) {
    return result.then(function (response) {
      if (!shortAds || !response || !response.ok) return response;
      return response.clone().text().then(function (text) {
        var changed = withoutAds(text);
        if (changed === text) return response;
        var headers = new Headers();
        response.headers.forEach(function (value, name) {
          var key = name.toLowerCase();
          if (key !== "content-length" && key !== "content-encoding") headers.append(name, value);
        });
        return new Response(changed, { status: response.status, statusText: response.statusText, headers: headers });
      }).catch(function () { return response; });
    });
  };
  var queueAd = null;
  var watchQueue = function (result) {
    result.then(function (response) {
      if (!response || !response.ok) return;
      return response.clone().text().then(function (text) {
        if (typeof text !== "string" || text.indexOf('"state_machine"') < 0) return;
        var ad = AD_HINT.test(text);
        if (ad === queueAd) return;
        queueAd = ad;
        post({ t: "queue", ad: ad });
      });
    }).catch(function () {});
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
      if (/\/track-playback\//.test(String(url))) result = replyWithoutAds(result);
      if (/\/track-playback\/v1\/devices\/[^/?]+\/state/.test(String(url))) watchQueue(result);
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

  // Where the interface is built, the Web Player's registry of services is read from its React tree.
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
    var get = service;
    if (!interfaceHeld) {
      var shown = findRegistry();
      if (!shown || !shown._map) return null;
      get = function (name) { try { return shown.resolve(Symbol.for(name)); } catch (e) { return null; } };
    }
    var player = get("PlayerAPI");
    if (!player || typeof player.getState !== "function") return null;
    return { player: player, devices: get("ConnectDevicesAPI"), sdk: get("PlayerSDK") };
  };

  var isAd = function (item) {
    return !!item && (item.type === "ad" || /^spotify:ad:/.test(item.uri || "") || item.provider === "ad" ||
      !!(item.metadata && (item.metadata.is_advertisement === "true" || item.metadata.is_advertisement === true)));
  };

  var localActive = null, reads = 0;
  // An unknown device must never authorize a command. Invalidate old replies on timeout.
  var readActive = function () {
    var id = ++reads;
    var devices = services && services.devices;
    localActive = null;
    return new Promise(function (resolve) {
      var settled = false;
      function finish(me) {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        if (id !== reads || !services || services.devices !== devices) { resolve(false); return; }
        localActive = me && typeof me.isActive === "boolean" ? me.isActive : null;
        resolve(localActive === true);
        if (me && me.id && Date.now() - started > 15000) reportDevice(me.id, me.name);
      }
      var timer = setTimeout(function () { finish(null); }, 400);
      Promise.resolve().then(function () {
        return devices && typeof devices.getDevices === "function" ? devices.getDevices() : [];
      }).then(function (list) {
        finish(Array.isArray(list) ? list.find(function (d) { return d && d.isLocal; }) : null);
      }).catch(function () { finish(null); });
    });
  };

  var lastJson = "";
  var pushState = function (force) {
    if (!services) return;
    var s = null;
    try { s = services.player.getState(); } catch (e) { return; }
    if (!s) return;
    var item = s.item || null;
    setAdNow(isAd(item));
    var state = {
      t: "state",
      uri: item ? item.uri : null,
      ad: isAd(item),
      paused: !!s.isPaused,
      buffering: !!s.isBuffering,
      positionMs: Number(s.positionAsOfTimestamp) || 0,
      timestamp: Number(s.timestamp) || Date.now(),
      durationMs: Number(s.duration) || 0,
      active: localActive,
      // repeat: 0 off, 1 the list, 2 one song.
      shuffle: !!s.shuffle,
      repeat: Number(s.repeat) || 0
    };
    var json = JSON.stringify([state.uri, state.ad, state.paused, state.buffering, state.positionMs, state.durationMs, state.active,
      state.shuffle, state.repeat]);
    if (!force && json === lastJson) return;
    lastJson = json;
    post(state);
  };

  var checkingCommand = false;
  var newestAction = Object.create(null);
  var actionSequence = 0;
  function stopAction(result) {
    if (!result) return;
    var cancel = typeof result.abort === "function" ? result.abort : result.cancel;
    if (typeof cancel !== "function") return;
    try { Promise.resolve(cancel.call(result)).catch(function () {}); } catch (_) {}
  }
  var refreshWaiting = false, forceWaiting = false;
  var refresh = function (force) {
    if (checkingCommand) { refreshWaiting = true; forceWaiting = forceWaiting || force; return; }
    var pending = readActive(), seq = reads;
    pending.then(function () { if (seq === reads) pushState(force); });
  };

  // Read ownership for each command and wait for the preceding action to settle.
  var turn = Promise.resolve();
  var here = function (name, run, expected) {
    var action = turn.then(function () {
      checkingCommand = true;
      var pending = readActive(), seq = reads;
      return pending.then(function (confirmed) {
        checkingCommand = false;
        if (refreshWaiting) {
          var wanted = forceWaiting;
          refreshWaiting = forceWaiting = false;
          setTimeout(function () { refresh(wanted); }, 0);
        }
        if (!confirmed || seq !== reads || localActive !== true) {
          log(name + " left out: this device is not confirmed as the active one");
          return null;
        }
        if (expected && newestAction.transport !== expected) return null;
        var player = services.player;
        var group = name === "pause" || name === "resume" ? "transport" : name;
        var sequence = expected ? expected.sequence : ++actionSequence;
        if (!expected) newestAction[group] = { sequence: sequence, player: player, name: name, run: run };
        var operation, expired = false;
        return new Promise(function (resolve, reject) {
          var done = false;
          var deadline = setTimeout(function () {
            if (done) return;
            done = true;
          expired = true;
          stopAction(operation);
          localActive = null;
            refresh(true);
            resolve(null);
          }, 5000);
          function finish(value, failed) {
            if (done) {
              if (!expired || failed || !services || services.player !== player) return;
              refresh(true);
              var latest = newestAction[group];
              // A late transport completion must not undo the more recent pause/resume.
              if (group === "transport" && latest && latest.player === player && latest.sequence > sequence) {
                here(latest.name, function () {
                  if (!services || services.player !== player || newestAction[group] !== latest) return null;
                  return latest.run();
                }, latest).catch(function () {});
              }
              return;
            }
            done = true;
            clearTimeout(deadline);
            if (!services || services.player !== player) resolve(null);
            else if (failed) reject(value);
            else resolve(value);
          }
          try { operation = run(); Promise.resolve(operation && operation.promise || operation).then(function (v) { finish(v, false); }, function (e) { finish(e, true); }); }
          catch (e) { finish(e, true); }
        });
      });
    });
    turn = action.catch(function () { checkingCommand = false; });
    return action;
  };

  var commands = {
    pause: function () { return here("pause", function () { return services.player.pause(); }); },
    resume: function () { return here("resume", function () { return services.player.resume(); }); },
    seek: function (a) { return here("seek", function () { return services.player.seekTo(Number(a.positionMs) || 0); }); },
    shuffle: function (a) { return here("shuffle", function () { return services.player.setShuffle(!!a.on); }); },
    repeat: function (a) { return here("repeat", function () { return services.player.setRepeat(Number(a.mode) || 0); }); },
    // The page streams at its lowest quality: its audio is never heard.
    lowQuality: function () {
      var harmony = services.sdk && services.sdk.harmony;
      var target = [harmony && harmony._streamer, harmony].find(function (t) { return t && typeof t.setMediaPlaybackQuality === "function"; });
      return target ? target.setMediaPlaybackQuality({ audio: "low" }) : null;
    },
    state: function () { refresh(true); return true; },
    adMode: function (a) {
      shortAds = !!a.on;
      refreshRates();
      return true;
    },
    rate: function (a) {
      var value = Number(a.rate);
      musicRate = value >= 0.5 && value <= 2 ? value : 1;
      refreshRates();
      log("songs play at " + musicRate + "x");
      return true;
    }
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
    if (services) return;
    if (!document.body) { setTimeout(boot, 250); return; }
    services = resolve();
    if (!services) {
      if (Date.now() - started < 90000) setTimeout(boot, 500);
      else post({ t: "error", m: "player services not found" });
      return;
    }
    try {
      var events = services.player.getEvents && services.player.getEvents();
      if (events && typeof events.addListener === "function") events.addListener("update", function () { refresh(false); });
    } catch (e) { /* polled below */ }
    post({ t: "ready" });
    refresh(true);
    // Every 2 s the active device is read again and a changed state is sent. While an
    // advertisement item shows, its state is sent every time so the host can tell how long the
    // item has held the page.
    setInterval(function () { refresh(adNow); }, 2000);
  };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", boot);
  else boot();
})();
