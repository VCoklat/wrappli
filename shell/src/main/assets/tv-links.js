// Android TV, jumping between links: finds what on the page answers a press, and which one is next
// in the direction of an arrow. Runs in the page when the remote is used (TvLinks.kt); returns
// plain numbers and never changes the page, except to scroll it.
(function () {
  if (window.__wrappliLinks) return;
  // What says about itself that it can be pressed: links, form controls, and the accessibility
  // roles sites give their own buttons for screen readers.
  var STRONG = 'a[href],area[href],button,input:not([type=hidden]),select,textarea,summary,video[controls],audio[controls],iframe,' +
    '[role=button],[role=link],[role=tab],[role=menuitem],[role=menuitemcheckbox],[role=menuitemradio],[role=checkbox],[role=switch],' +
    '[role=radio],[role=option],[role=combobox],[role=textbox],[role=searchbox],[role=slider],[role=treeitem],' +
    '[onclick],[contenteditable=""],[contenteditable=true],[tabindex]:not([tabindex="-1"])';
  var SKIP = { SCRIPT: 1, STYLE: 1, BR: 1, OPTION: 1, HEAD: 1, META: 1, LINK: 1, NOSCRIPT: 1, TEMPLATE: 1, PATH: 1, path: 1, g: 1, use: 1 };
  var cur = null, anchorX = null;

  function up(e) { return e.parentNode && e.parentNode.nodeType === 1 ? e.parentNode : (e.getRootNode && e.getRootNode().host) || null; }
  function inside(e, box) { for (; e; e = up(e)) if (e === box) return true; return false; }
  function hit(x, y) {
    var e = document.elementFromPoint(x, y);
    while (e && e.shadowRoot) { var i = e.shadowRoot.elementFromPoint(x, y); if (!i || i === e) break; e = i; }
    return e;
  }
  function pinned(e) {
    for (; e; e = up(e)) { var p = getComputedStyle(e).position; if (p === 'fixed' || p === 'sticky') return e; }
    return null;
  }
  // The thing's box. A link around a picture or a block often has a box of one empty line: its content's counts.
  function box(e) {
    var r = e.getBoundingClientRect(), l = r.left, t = r.top, R = r.right, b = r.bottom;
    if (e.tagName === 'A' && e.firstElementChild) {
      for (var c = e.firstElementChild, n = 0; c && n < 6; c = c.nextElementSibling, n++) {
        var q = c.getBoundingClientRect();
        if (q.width < 2 || q.height < 2) continue;
        if (R - l < 2 || b - t < 2) { l = q.left; t = q.top; R = q.right; b = q.bottom; }
        else { l = Math.min(l, q.left); t = Math.min(t, q.top); R = Math.max(R, q.right); b = Math.max(b, q.bottom); }
      }
    }
    return { e: e, l: l, t: t, r: R, b: b };
  }
  // Where in the box a press reaches it: its middle, or (a link broken over two lines, a partly
  // covered one) another point of it. Null: nothing of it can be pressed now.
  function point(c) {
    var l = Math.max(c.l, 0), t = Math.max(c.t, 0), r = Math.min(c.r, innerWidth), b = Math.min(c.b, innerHeight);
    if (r - l < 2 || b - t < 2) return null;
    var pts = [[(l + r) / 2, (t + b) / 2]], f = c.e.getClientRects()[0];
    if (f && f.width > 2 && f.height > 2) pts.push([f.left + f.width / 2, f.top + f.height / 2]);
    pts.push([l + (r - l) * 0.15, t + (b - t) * 0.5], [l + (r - l) * 0.85, t + (b - t) * 0.5], [(l + r) / 2, t + (b - t) * 0.2], [(l + r) / 2, t + (b - t) * 0.8]);
    for (var i = 0; i < pts.length; i++) {
      var x = pts[i][0], y = pts[i][1];
      if (x < 0 || y < 0 || x >= innerWidth || y >= innerHeight) continue;
      var h = hit(x, y);
      if (h && (inside(h, c.e) || (c.e.labels && [].some.call(c.e.labels, function (n) { return inside(h, n); })))) return [x, y];
    }
    return null;
  }
  // A scrolling box (not the page itself) the element sits in.
  function scroller(e) {
    for (e = up(e); e && e !== document.body && e !== document.documentElement; e = up(e)) {
      if (e.scrollHeight > e.clientHeight + 4 || e.scrollWidth > e.clientWidth + 4) {
        var s = getComputedStyle(e);
        if (/auto|scroll/.test(s.overflowY + s.overflowX)) return e;
      }
    }
    return null;
  }

  // Everything that can be pressed, on the screen and up to a screen around it.
  function things() {
    var root = document.body, dialogs = document.querySelectorAll('dialog[open],[aria-modal=true]');
    // An open dialog holds the remote inside it.
    for (var i = dialogs.length - 1; i >= 0; i--) {
      var d = dialogs[i].getBoundingClientRect();
      if (d.width > 40 && d.height > 40 && getComputedStyle(dialogs[i]).visibility !== 'hidden') { root = dialogs[i]; break; }
    }
    var out = [], set = new Set(), weak = new Set(), n = 0, H = innerHeight;
    (function walk(base, hand) {
      for (var e = base.firstElementChild; e; e = e.nextElementSibling) {
        if (SKIP[e.tagName] || n++ > 12000) continue;
        var r = e.getBoundingClientRect(), near = r.bottom > -H && r.top < 2 * H;
        var strong = e.matches(STRONG), h = hand;
        if (near && (r.width > 1 || strong)) {
          // A hand cursor that starts here: a button the site made out of plain boxes.
          h = getComputedStyle(e).cursor === 'pointer';
          if (strong || (h && !hand)) {
            var b = box(e);
            if (b.r - b.l > 7 && b.b - b.t > 7 && !e.disabled && e.getAttribute('aria-disabled') !== 'true' && !e.closest('[inert],[aria-hidden=true]') &&
                (!e.checkVisibility || e.checkVisibility({ opacityProperty: true, visibilityProperty: true }) || e.tagName === 'INPUT')) {
              out.push(b); set.add(e); if (!strong) weak.add(e);
            }
          }
        }
        if (e.shadowRoot) walk(e.shadowRoot, h);
        if (e.tagName !== 'IFRAME' && e.tagName !== 'SELECT' && e.tagName !== 'svg') walk(e, h);
      }
    })(root, false);
    // Once for each thing: no plain box around (or inside) a real link, no label next to its field.
    var holds = new Set();
    out.forEach(function (c) { for (var p = up(c.e); p && p !== root; p = up(p)) if (set.has(p)) { if (weak.has(c.e)) { set.delete(c.e); break; } holds.add(p); } });
    out = out.filter(function (c) {
      if (!set.has(c.e)) return false;
      if (weak.has(c.e) && holds.has(c.e)) return false;
      var l = c.e.tagName === 'LABEL' ? c.e.control : null;
      return !(l && set.has(l) && l.checkVisibility && l.getBoundingClientRect().width > 7);
    });
    // A picture and a title that lead to the same page, next to each other: one stop.
    var byHref = new Map();
    out.forEach(function (c) {
      if (c.e.tagName !== 'A') return;
      var o = byHref.get(c.e.href);
      if (o && c.l < o.r + 24 && c.r > o.l - 24 && c.t < o.b + 24 && c.b > o.t - 24) {
        var small = (c.r - c.l) * (c.b - c.t) > (o.r - o.l) * (o.b - o.t) ? o : c;
        small.drop = small.e !== cur; if (small === o) byHref.set(c.e.href, c);
      } else byHref.set(c.e.href, c);
    });
    return out.filter(function (c) { return !c.drop; });
  }

  // How far [b] is from [a] in the direction, smaller is nearer; null: not that way.
  function cost(a, b, dir) {
    var v = dir === 'u' || dir === 'd', gap, side, ahead;
    if (dir === 'd') { gap = b.t - a.b; ahead = b.t > a.t + 2 && b.b > a.b + 1; }
    else if (dir === 'u') { gap = a.t - b.b; ahead = b.b < a.b - 2 && b.t < a.t - 1; }
    else if (dir === 'r') { gap = b.l - a.r; ahead = b.l > a.l + 2 && b.r > a.r + 1; }
    else { gap = a.l - b.r; ahead = b.r < a.r - 2 && b.l < a.l - 1; }
    if (!ahead) return null;
    // Overlapping by more than half its size is beside, not ahead.
    var size = v ? Math.min(a.b - a.t, b.b - b.t) : Math.min(a.r - a.l, b.r - b.l);
    if (gap < -size * 0.5) return null;
    gap = Math.max(gap, 0);
    if (v) {
      side = Math.max(b.l - a.r, a.l - b.r, 0);
      var x = anchorX === null ? (a.l + a.r) / 2 : anchorX;
      return gap + side * 2 + Math.max(b.l - x, x - b.r, 0) * 0.3;
    }
    side = Math.max(b.t - a.b, a.t - b.b, 0);
    // Sideways stays on its own row.
    if (side > Math.max(a.b - a.t, 24)) return null;
    return gap + side * 4 + Math.abs((b.t + b.b) / 2 - (a.t + a.b) / 2) * 0.5;
  }

  // [found, left, top, right, bottom, pressX, pressY, innerWidth, href]
  function answer(c) {
    var p = c && point(c);
    if (!p) return null;
    return [1, c.l, c.t, c.r, c.b, p[0], p[1], innerWidth, c.e.href || ''];
  }
  // Another site's frame over nearly the whole screen (a full-page ad, a page that is all one frame):
  // what is in it cannot be seen from here, so its own close button has to be reached with the pointer.
  function framed() {
    var f = null, at = [[0.5, 0.5], [0.1, 0.1], [0.9, 0.1], [0.1, 0.9], [0.9, 0.9]];
    for (var i = 0; i < at.length; i++) {
      var h = hit(innerWidth * at[i][0], innerHeight * at[i][1]);
      if (!h || h.tagName !== 'IFRAME' || f && h !== f) return false;
      f = h;
    }
    return true;
  }
  function here() { return cur && cur.isConnected ? answer(box(cur)) : null; }
  function take(c) {
    cur = c.e;
    // A link the page itself had focused shows the browser's own ring: two rings, one of them wrong.
    var f = document.activeElement;
    if (f && f !== c.e && /^(A|BUTTON)$/.test(f.tagName)) f.blur();
    return answer(c);
  }

  function scrollTop() { return document.scrollingElement || document.documentElement; }
  function canScroll(dir) {
    var s = scrollTop();
    return dir === 'd' ? s.scrollTop + innerHeight < s.scrollHeight - 2 : dir === 'u' ? s.scrollTop > 1 : false;
  }

  // The first stop on a page: what was chosen here before ([href]), else the first thing of the
  // page's own content (not its menus) on the screen.
  function first(href, pastNotice) {
    var all = things().filter(function (c) { return c.b > 0 && c.t < innerHeight && point(c); });
    if (!all.length) return null;
    var back = href && all.filter(function (c) { return c.e.href === href; })[0];
    if (back) return take(back);
    // A message that stays over the bottom of the page (cookies): its button first, since the way
    // down the page passes by such bars.
    var notice = !pastNotice && all.filter(function (c) {
      var bar = pinned(c.e);
      if (!bar || c.e.tagName === 'A' && !/button/.test(c.e.className + (c.e.getAttribute('role') || ''))) return false;
      var r = bar.getBoundingClientRect();
      return r.bottom > innerHeight - 40 && r.top > innerHeight * 0.4 && r.width > innerWidth * 0.4 && bar.innerText.length > 60 && bar.querySelectorAll('a,button').length < 7;
    }).sort(function (a, b) { return (b.r - b.l) * (b.b - b.t) - (a.r - a.l) * (a.b - a.t); })[0];
    if (notice) return take(notice);
    var own = all.filter(function (c) { return c.t >= 0 && !c.e.closest('header,nav,aside,footer,[role=banner],[role=navigation]') && !pinned(c.e); });
    var rtl = getComputedStyle(document.body).direction === 'rtl';
    (own.length ? own : all).sort(function (a, b) { return Math.abs(a.t - b.t) > 8 ? a.t - b.t : rtl ? b.r - a.r : a.l - b.l; });
    return take((own.length ? own : all)[0]);
  }

  // One arrow press. Returns the new place, [2] when the page moved and has to be asked again, [0] when
  // there is nothing more that way.
  function move(dir, moved) {
    var v = dir === 'u' || dir === 'd', now = here(), a = now && { e: cur, l: now[1], t: now[2], r: now[3], b: now[4] };
    if (!a) {
      // What was chosen is gone from the screen (scrolled past, removed): from the screen's edge.
      if (!moved && !v) return first() || [0];
      a = dir === 'u' ? { l: 0, r: innerWidth, t: innerHeight, b: innerHeight + 1 } : { l: 0, r: innerWidth, t: -1, b: 0 };
    }
    var aPin = a.e && pinned(a.e), page = v && canScroll(dir), best = null;
    // Down from a bar at the bottom of the screen: to what is on the screen, not past all of it.
    if (page && dir === 'd' && aPin && a.t > innerHeight * 0.6) {
      var f = first(null, true);
      if (f && !pinned(cur)) return f;
    }
    var list = things().map(function (c) { return [c, c.e === a.e ? null : cost(a, c, dir)]; })
      .filter(function (p) { return p[1] !== null; }).sort(function (p, q) { return p[1] - q[1]; });
    for (var i = 0; i < list.length; i++) {
      var c = list[i][0], p = point(c), s;
      if (p) {
        // A bar that stays on the screen does not stop the way down the page.
        if (page && !aPin && pinned(c.e)) continue;
        best = c; break;
      }
      // Not on the screen: can scrolling bring it? (else it is covered or closed)
      if ((v && page && (c.b > innerHeight || c.t < 0))) { best = c; best.far = 1; break; }
      if ((s = scroller(c.e))) {
        var q = s.getBoundingClientRect();
        if (c.t < q.top + 2 || c.b > q.bottom - 2 || c.l < q.left + 2 || c.r > q.right - 2) { best = c; best.box = s; break; }
      }
      if (v && page) {
        var o = hit((Math.max(c.l, 0) + Math.min(c.r, innerWidth)) / 2, (c.t + c.b) / 2);
        if (o && pinned(o)) { best = c; best.far = 1; break; }
      }
    }
    if (best && !best.far && !best.box) {
      if (!v) anchorX = null; else if (anchorX === null) anchorX = (a.l + a.r) / 2;
      var edge = innerHeight * 0.12;
      // Near the edge: bring some of what follows into view with it.
      if (v && page && !pinned(best.e) && (dir === 'd' ? best.b > innerHeight - edge : best.t < edge)) {
        var by = dir === 'd' ? Math.min(innerHeight * 0.35, Math.max(best.t - edge, 0)) : -innerHeight * 0.35;
        cur = best.e; scrollTop().scrollBy({ top: by, behavior: 'instant' });
        return here() || [2];
      }
      return take(best);
    }
    if (best && best.box) {
      best.e.scrollIntoView({ block: 'nearest', inline: 'center', behavior: 'instant' });
      return take(best) || [2];
    }
    if (page) {
      // The next one is further on: at most half a screen at a time, so nothing in between goes by unread.
      var step = innerHeight * 0.5;
      if (best) step = Math.min(step, Math.max(24, dir === 'd' ? best.b - innerHeight * 0.75 : innerHeight * 0.25 - best.t));
      scrollTop().scrollBy({ top: dir === 'd' ? step : -step, behavior: 'instant' });
      if (best && point(best)) return take(best);
      return here() || [2];
    }
    return [0];
  }

  // The first press on a page: where it was before, else its first thing; a page of text scrolls.
  function start(href, dir) {
    return here() || first(href) || (dir ? move(dir, true) : null);
  }

  // Reader view: up and down only scroll, as reading needs; left and right go over the links on the screen.
  function read(dir) {
    if (dir === 'u' || dir === 'd') {
      if (!canScroll(dir)) return [0];
      scrollTop().scrollBy({ top: innerHeight * (dir === 'd' ? 0.4 : -0.4), behavior: 'smooth' });
      return [2];
    }
    var all = things().filter(point), rtl = getComputedStyle(document.querySelector('main') || document.body).direction === 'rtl';
    var on = (dir === 'l') === rtl, i = -1;
    all.forEach(function (c, n) { if (c.e === cur) i = n; });
    var next = i < 0 ? all[on ? 0 : all.length - 1] : all[i + (on ? 1 : -1)];
    return next ? take(next) : here() || [3];
  }

  Object.defineProperty(window, '__wrappliLinks', { value: {
    move: function (dir) { return framed() ? [4] : move(dir); },
    start: function (href, dir) { return framed() ? [4] : start(href, dir); },
    framed: function () { return framed() ? [4] : [0]; },
    here: here, read: read
  } });
})();
