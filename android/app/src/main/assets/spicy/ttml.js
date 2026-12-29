/*
 * The "Your TTML" part of the lyrics settings, and word to the app when the settings open or close.
 * The page can run in its own process, so it only sends actions; the app answers "ttml-status" by
 * calling ttmlState.
 */
(() => {
  const bridge = window.Spotishit;
  const dialog = document.getElementById("lyrics-settings");
  const status = document.getElementById("ttml-status");
  const add = document.getElementById("ttml-import");
  const remove = document.getElementById("ttml-remove");
  if (!bridge || !dialog || !status || !add || !remove) return;
  let timer = 0;
  window.ttmlState = state => {
    status.textContent = state.message || "";
    remove.hidden = !state.imported;
    add.textContent = state.imported ? "Replace TTML" : "Import TTML";
    remove.disabled = add.disabled = !!state.busy || !state.available;
  };
  function poll() {
    clearTimeout(timer);
    if (!dialog.open || document.hidden) return;
    bridge.action("ttml-status", 0);
    timer = setTimeout(poll, 700);
  }
  add.addEventListener("click", () => bridge.action("ttml-import", 0));
  remove.addEventListener("click", () => bridge.action("ttml-remove", 0));
  new MutationObserver(() => {
    bridge.action("settings", dialog.open ? 1 : 0);
    poll();
  }).observe(dialog, { attributes: true, attributeFilter: ["open"] });
  document.addEventListener("visibilitychange", poll);
})();
