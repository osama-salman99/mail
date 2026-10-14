/*
 * The build badge, shared by every page here and behaving as it does across the fleet.
 *
 * The version is baked into the page at build time and the server reports the version it is
 * actually running, so the two disagreeing means exactly one thing: this tab is showing a cached
 * copy of an older build. That is worth saying out loud, because a change that appears not to have
 * worked is far more often a stale page than a broken deploy — a phone browser will happily keep
 * running yesterday's script for hours.
 *
 * It re-checks every minute rather than only at load, so a tab left open while a deploy lands turns
 * red on its own instead of lying quietly until someone thinks to reload.
 *
 * Kept in its own file rather than inline on each page: two copies of this would drift, and a badge
 * that says something different on the detail page than on the list is worse than no badge.
 */
(function () {
  'use strict';

  var el = document.getElementById('osmosis-ver');
  if (!el) { return; }

  var baked = el.textContent.trim();
  el.title = 'Version ' + baked;

  function check() {
    // no-store, or the check itself could be answered from the very cache it exists to detect.
    fetch('/version', { cache: 'no-store', credentials: 'same-origin' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (running) {
        if (!running || !running.version) { return; }
        var stale = running.version !== baked;
        el.classList.toggle('stale', stale);
        el.title = stale
          ? 'Running ' + running.version + '; this tab has cached ' + baked + '. Reload to update.'
          : 'Version ' + baked + ' (latest)';
      })
      .catch(function () { /* offline, or signed out: the badge simply keeps its last word */ });
  }

  check();
  setInterval(check, 60000);
  // Also on coming back to the front (or out of the back-forward cache), so a reopened
  // home-screen app shows the right colour at once instead of up to a minute later.
  addEventListener('pageshow', check);
  document.addEventListener('visibilitychange', function () { if (!document.hidden) check(); });
})();
