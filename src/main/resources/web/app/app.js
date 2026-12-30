/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
import 'htmx.org';
import { renderSVG } from 'uqr';

// The browser's time zone, so pages show times in it (unless the operator chose another in My account).
try {
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  if (zone && !document.cookie.split('; ').includes('tz=' + encodeURIComponent(zone))) {
    document.cookie = 'tz=' + encodeURIComponent(zone) + '; path=/; max-age=31536000; SameSite=Lax';
  }
} catch (e) {
  // an old browser: the console's default zone is used
}

// JavaScript is on: controls meant only for pages without it (class no-js) hide. Set on <html>, which htmx never swaps;
// <noscript> would not do, because htmx parses swapped pages with scripting off and its content comes back.
document.documentElement.classList.add('js');

// htmx requests carry the CSRF token in the header quarkus-rest-csrf checks (the forms carry it as a field too).
// htmx 4 names its events htmx:<phase>:<what>; the request being built is event.detail.ctx.request.
document.addEventListener('htmx:config:request', (event) => {
  // GET forms (filters): leave out fields with no value, so the address says only what is chosen
  // (/team?status=locked, not /team?role=&status=locked); htmx builds the address from this body after the event
  const request = event.detail.ctx.request;
  if (/GET/i.test(request.method) && request.body instanceof FormData) {
    for (const [key, value] of [...request.body.entries()]) {
      if (value === '') {
        request.body.delete(key);
      }
    }
  }
  // a preview says what a user will get, or what Save would change: the passwords typed stay in the page
  if (request.body instanceof FormData && /\/users\/(preview|.+\/changes)$/.test(String(request.action))) {
    ['password', 'confirmPassword', 'code'].forEach((name) => request.body.delete(name));
  }
  const meta = document.querySelector('meta[name="csrf-token"]');
  if (meta && meta.content) {
    event.detail.ctx.request.headers['X-CSRF-TOKEN'] = meta.content;
  }
});

// The navigation entry of the page you are on.
function markNavigation() {
  // a page opened from another section says so (data-nav-section), and stays under it
  const section = document.querySelector('[data-nav-section]');
  const path = section ? section.dataset.navSection : location.pathname;
  document.querySelectorAll('.side nav a').forEach((a) => {
    const href = a.getAttribute('href');
    const here = href === '/' ? path === '/' : path === href || path.startsWith(href + '/');
    if (here) {
      a.setAttribute('aria-current', 'page');
    } else {
      a.removeAttribute('aria-current');
    }
  });
}
document.addEventListener('DOMContentLoaded', markNavigation);
document.addEventListener('htmx:after:settle', markNavigation);

// Copy buttons: data-copy names the field to copy.
document.addEventListener('click', (event) => {
  const button = event.target.closest('[data-copy]');
  if (!button) {
    return;
  }
  const field = document.getElementById(button.dataset.copy);
  if (field && navigator.clipboard) {
    navigator.clipboard.writeText(field.value).then(() => {
      button.textContent = 'Copied';
    }).catch(() => { // the browser refused: the text is selected, to copy by hand
      button.textContent = 'Not copied';
      field.select();
    });
  }
});

// Filters apply as soon as a choice changes (data-autosubmit); without JavaScript a Show button does it.
document.addEventListener('change', (event) => {
  // a search box sends itself as you type (or on Enter); its "change" when it loses focus — also when an update
  // replaces the page — must not send it a second time
  if (event.target.matches('[data-search-as-you-type]')) {
    return;
  }
  // event.target.form also finds the form of a field placed outside it (form="…")
  const form = event.target.form || event.target.closest('form');
  if (form && form.matches('[data-autosubmit]')) {
    form.requestSubmit();
  }
});

// QR codes for authenticator apps: data-otpauth holds the otpauth:// address; drawn here, nothing leaves the browser.
function drawQrCodes() {
  document.querySelectorAll('[data-otpauth]').forEach((el) => {
    if (!el.firstChild) {
      el.innerHTML = renderSVG(el.dataset.otpauth, { border: 1 });
    }
  });
}
document.addEventListener('DOMContentLoaded', drawQrCodes);
document.addEventListener('htmx:after:settle', drawQrCodes);

// Search as you type (data-search-as-you-type): the form is sent 300 ms after typing stops, from 3 characters (shorter
// searches can't use the database's trigram index) or when the box is emptied; Enter always sends it. The cursor stays
// in the box across the page update.
let searchTimer;
let keepFocus = null;
document.addEventListener('input', (event) => {
  const box = event.target.closest('input[data-search-as-you-type]');
  if (!box || !box.form) {
    return;
  }
  clearTimeout(searchTimer);
  const length = box.value.trim().length;
  if (length > 0 && length < 3) {
    return;
  }
  searchTimer = setTimeout(() => {
    keepFocus = { id: box.id, start: box.selectionStart, end: box.selectionEnd };
    box.form.requestSubmit();
  }, 300);
});
document.addEventListener('htmx:after:settle', () => {
  if (!keepFocus) {
    return;
  }
  const box = document.getElementById(keepFocus.id);
  if (box) {
    box.focus();
    try {
      box.setSelectionRange(keepFocus.start, keepFocus.end);
    } catch (e) {
      // not a text field any more
    }
  }
  keepFocus = null;
});

// Forms with an unsaved bar (Settings): Save and Discard stay disabled until something changes; then a sticky bar
// names the changed sections, and leaving the page asks first. Fields marked data-no-dirty (where a test goes) are not
// settings. A checkbox with data-controls switches the fieldset it names on and off.
const unsaved = new Set();
function markUnsaved(form, el) {
  const card = el && el.closest ? el.closest('section.card') : null;
  const title = card && card.querySelector('h2') ? card.querySelector('h2').textContent : null;
  if (title) {
    unsaved.add(title);
  }
  document.querySelectorAll('[data-save],[data-discard]').forEach((b) => { b.disabled = false; });
  const bar = document.getElementById('savebar');
  if (bar) {
    bar.hidden = false;
    const where = bar.querySelector('[data-dirty-where]');
    if (where) {
      where.textContent = unsaved.size ? 'in ' + [...unsaved].join(', ') : '';
    }
  }
  form.dataset.dirty = 'true';
}
function onSettingInput(event) {
  const el = event.target;
  const form = el.closest && el.closest('form[data-unsaved-bar]');
  if (!form || el.hasAttribute('data-no-dirty') || el.type === 'hidden') {
    return;
  }
  if (el.dataset.controls) {
    const target = document.getElementById(el.dataset.controls);
    if (target) {
      target.disabled = !el.checked;
    }
  }
  markUnsaved(form, el);
}
document.addEventListener('input', onSettingInput);
document.addEventListener('change', onSettingInput);
document.addEventListener('submit', (event) => {
  if (event.target.matches && event.target.matches('form[data-unsaved-bar]')) {
    event.target.dataset.dirty = 'false';
    unsaved.clear();
  }
}, true);
document.addEventListener('click', (event) => {
  if (event.target.closest && event.target.closest('[data-discard]')) {
    const form = document.querySelector('form[data-unsaved-bar]');
    if (form) {
      form.dataset.dirty = 'false';
    }
    unsaved.clear();
    location.href = location.pathname;
  }
});
window.addEventListener('beforeunload', (event) => {
  const form = document.querySelector('form[data-unsaved-bar]');
  if (form && form.dataset.dirty === 'true') {
    event.preventDefault();
    event.returnValue = '';
  }
});
function startUnsaved() {
  unsaved.clear();
  const form = document.querySelector('form[data-unsaved-bar][data-start-dirty]');
  if (form) {
    markUnsaved(form, null); // came back with typed values (a refused save, a test): they are not saved yet
  }
  markSettingsNav();
}
document.addEventListener('DOMContentLoaded', startUnsaved);
document.addEventListener('htmx:after:settle', startUnsaved);

// The Settings section list marks the section in view, or the one a link (#mail) opened.
function markSettingsNav() {
  const links = [...document.querySelectorAll('.settings-nav a')];
  if (!links.length) {
    return;
  }
  let current = (location.hash || '').slice(1);
  if (!current || !document.getElementById(current)) {
    const sections = [...document.querySelectorAll('.settings-form > section[id]')];
    current = sections.length ? sections[0].id : '';
    for (const s of sections) {
      if (s.getBoundingClientRect().top < window.innerHeight * 0.3) {
        current = s.id;
      }
    }
  }
  links.forEach((a) => {
    if (a.getAttribute('href') === '#' + current) {
      a.setAttribute('aria-current', 'true');
    } else {
      a.removeAttribute('aria-current');
    }
  });
}
window.addEventListener('scroll', () => { if (!location.hash) markSettingsNav(); }, { passive: true });
window.addEventListener('hashchange', markSettingsNav);

// "reset to default" beside a changed setting: puts the default in its field(s) and marks the change as unsaved; Save
// (with the password, where it asks) applies it, as any other change.
document.addEventListener('click', (event) => {
  const button = event.target.closest && event.target.closest('[data-reset-for]');
  if (!button) {
    return;
  }
  const form = button.closest('form[data-unsaved-bar]');
  const key = button.dataset.resetFor;
  const value = button.dataset.resetTo;
  const fields = form ? [...form.querySelectorAll('[name]')].filter((f) => f.name === key) : [];
  const roles = value.split(',').map((r) => r.trim());
  fields.forEach((f) => {
    if (f.type === 'checkbox') {
      f.checked = fields.length === 1 ? value === 'true' : roles.includes(f.value);
      f.dispatchEvent(new Event('change', { bubbles: true }));
    } else {
      f.value = value;
      f.dispatchEvent(new Event('input', { bubbles: true }));
    }
  });
  if (fields[0]) {
    fields[0].focus();
  }
});

// A transport's ports only while it is ticked (data-enables names its fields): as the mockups show, and nothing sent
// for one left off. Without JavaScript every field stays open and the server ignores the ports of an unticked one.
function enableTicked(box) {
  const form = box.form;
  if (!form) {
    return;
  }
  box.dataset.enables.split(' ').forEach((name) => {
    const field = form.elements.namedItem(name);
    if (field) {
      field.disabled = !box.checked || field.hasAttribute('data-off'); // data-off: the servers rule it out
    }
  });
}
// in the capture phase, before any element's own listener: htmx sends the form for "what you will get" on the same
// change, and a ticked transport's ports must be enabled by then, or they are not sent
document.addEventListener('change', (event) => {
  if (event.target.matches('input[type="checkbox"][data-enables]')) {
    enableTicked(event.target);
  }
}, true);
// on a full load, and after a boosted navigation (htmx swaps the body; DOMContentLoaded does not fire again)
function enableAllTicked() {
  document.querySelectorAll('input[type="checkbox"][data-enables]').forEach(enableTicked);
}
document.addEventListener('DOMContentLoaded', enableAllTicked);
document.addEventListener('htmx:after:settle', enableAllTicked);

// A part of a form that only counts with one choice (data-enabled-by="nasMode=catch-all"): disabled otherwise, so its
// fields are neither edited nor sent. The server ignores them anyway without that choice.
function enableByChoice() {
  document.querySelectorAll('[data-enabled-by]').forEach((part) => {
    const [name, value] = part.dataset.enabledBy.split('=');
    const form = part.closest('form');
    const chosen = form && form.querySelector(`input[name="${name}"]:checked`);
    part.disabled = !chosen || chosen.value !== value;
  });
}
document.addEventListener('change', (event) => {
  if (event.target.matches('input[type="radio"]')) {
    enableByChoice();
  }
}, true); // before htmx sends the form for a preview, as above
document.addEventListener('DOMContentLoaded', enableByChoice);
document.addEventListener('htmx:after:settle', enableByChoice);


// After a refused form, the first field with a problem gets the cursor and comes into view (not the first field of the
// page): a problem below the fold would otherwise look like nothing happened.
function focusFirstProblem() {
  if (!document.querySelector('.vs-summary')) {
    return;
  }
  const problem = document.querySelector('.field-problem');
  const named = problem && problem.dataset.for && problem.closest('form')?.elements.namedItem(problem.dataset.for);
  const holder = problem && (problem.closest('label') || problem.closest('fieldset') || problem.parentElement);
  // data-for: a problem shown beside its field (a port in the transports grid) names it; else the field it sits in
  const field = named && !named.disabled ? named
      : holder && holder.querySelector('input:not([type=hidden]):not(:disabled), select:not(:disabled)');
  if (field) {
    field.focus({ preventScroll: true });
    (problem || field).scrollIntoView({ block: 'center' });
  }
}
// after the browser's own autofocus and htmx's settling, so the problem wins
document.addEventListener('DOMContentLoaded', () => setTimeout(focusFirstProblem, 0));
document.addEventListener('htmx:after:settle', () => setTimeout(focusFirstProblem, 0));

// The loopback warning follows "Listens on": shown only while the option it is about is chosen.
function followLoopback() {
  const select = document.querySelector('select[name="host"]');
  if (!select) {
    return;
  }
  document.querySelectorAll('[data-loopback-for]').forEach((warning) => {
    warning.hidden = select.value !== warning.dataset.loopbackFor;
  });
}
document.addEventListener('change', (event) => {
  if (event.target.matches('select[name="host"]')) {
    followLoopback();
  }
});
document.addEventListener('DOMContentLoaded', followLoopback);
document.addEventListener('htmx:after:settle', followLoopback);


// Add NAS client: RADIUS over UDP comes from an address, so while the admin has not touched its box it follows the
// fields: unticked for a device with no address and a certificate name (known by its certificate alone), ticked again
// once an address is typed. Only when adding (data-follows-certificate): an edit never changes a saved choice.
const CERTIFICATE_NAMES = ['radsecIdentity', 'dtlsIdentity', 'tacacsIdentity'];
function followCertificateOnly(form) {
  const udp = form.querySelector('input[name="udp"][data-follows-certificate]');
  const address = form.elements.namedItem('address');
  if (!udp || !address || udp.dataset.touched) {
    return;
  }
  const named = CERTIFICATE_NAMES.some((name) => {
    const field = form.elements.namedItem(name);
    return field && !field.disabled && field.value.trim() !== '';
  });
  const wanted = address.value.trim() !== '' || !named;
  if (udp.checked !== wanted) {
    udp.checked = wanted;
    udp.dispatchEvent(new Event('change', { bubbles: true })); // so "On the device" follows too
  }
}
document.addEventListener('input', (event) => {
  if (event.target.form && ['address', ...CERTIFICATE_NAMES].includes(event.target.name)) {
    followCertificateOnly(event.target.form);
  }
});
document.addEventListener('change', (event) => {
  if (event.isTrusted && event.target.matches('input[name="udp"][data-follows-certificate]')) {
    event.target.dataset.touched = 'true'; // the admin's own choice from now on
  } else if (event.target.form && event.target.matches('input[type="checkbox"], input[type="radio"]')) {
    followCertificateOnly(event.target.form); // a transport ticked or unticked enables or disables its name
  }
});

// A part of a form shown only for some values of a select or a radio group (data-shown-when="store0.type=sql|ldap"): hidden and
// disabled otherwise, so its fields are neither seen nor sent.
function showWhen() {
  document.querySelectorAll('[data-shown-when]').forEach((part) => {
    const [name, values] = part.dataset.shownWhen.split('=');
    const form = part.closest('form');
    const field = form && form.elements.namedItem(name);
    const on = !field || values.split('|').includes(field.value);
    part.hidden = !on;
    part.querySelectorAll('input, select, textarea').forEach((input) => {
      input.disabled = !on; // a disabled fieldset around it disables it as well
    });
  });
}
document.addEventListener('change', (event) => {
  if (event.target.matches('select, input[type=radio]')) {
    showWhen();
  }
});
document.addEventListener('DOMContentLoaded', showWhen);
document.addEventListener('htmx:after:settle', showWhen);

// A form that changes something hard to undo asks first (data-confirm: the question). Without JavaScript it is sent
// as it is: the page it leads to says what was done.
document.addEventListener('submit', (event) => {
  const form = event.target;
  if (form instanceof HTMLFormElement && form.dataset.confirm && !window.confirm(form.dataset.confirm)) {
    event.preventDefault();
    event.stopImmediatePropagation();
  }
}, true);

// A form whose answer takes seconds (data-once) is sent once, and says that it waits (data-wait).
document.addEventListener('submit', (event) => {
  const form = event.target;
  if (!(form instanceof HTMLFormElement) || !form.matches('[data-once]') || event.defaultPrevented) {
    return;
  }
  if (form.dataset.sent) {
    event.preventDefault();
    event.stopImmediatePropagation();
    return;
  }
  form.dataset.sent = 'true';
  const button = event.submitter;
  if (button && button.name === 'edit') { // Back: nothing is waited for
    return;
  }
  form.querySelector('[data-wait]').hidden = false;
  if (button) {
    button.dataset.label = button.textContent;
    setTimeout(() => { // once the form is on its way
      if (form.dataset.sent) {
        button.textContent = 'Waiting…';
        button.disabled = true;
      }
    });
  }
}, true);
function sendAgain() { // the request failed, or the page is back from the browser's history
  document.querySelectorAll('form[data-once]').forEach((form) => {
    delete form.dataset.sent;
    form.querySelector('[data-wait]').hidden = true;
    form.querySelectorAll('button[data-label]').forEach((button) => {
      button.textContent = button.dataset.label;
      button.disabled = false;
      delete button.dataset.label;
    });
  });
}
document.addEventListener('htmx:error', sendAgain);
document.addEventListener('htmx:response:error', sendAgain);
window.addEventListener('pageshow', sendAgain);

// A list that follows new records (data-live="seconds" on its cards): the page is read again in the background and its
// cards and rows replaced, unless paused (Pause, remembered for this tab) or the window is in the background. Started
// for every page that has one, also when a link brought it (htmx swaps the body, this script is not run again).
let liveTimer = null;
function livePaused() {
  try {
    return sessionStorage.getItem('live-paused:' + location.pathname) === '1';
  } catch (e) {
    return false; // no storage: not remembered
  }
}
function showLive() {
  const toggle = document.querySelector('[data-live-toggle]');
  const state = document.querySelector('[data-live-state]');
  if (toggle) {
    toggle.textContent = livePaused() ? 'Resume' : 'Pause';
  }
  if (state) {
    state.textContent = livePaused() ? 'paused' : 'following new records';
  }
}
document.addEventListener('click', (event) => {
  if (!event.target.closest('[data-live-toggle]')) {
    return;
  }
  try {
    sessionStorage.setItem('live-paused:' + location.pathname, livePaused() ? '0' : '1');
  } catch (e) {
    // no storage: it goes on following
  }
  showLive();
});
function readLive(cards, rows) {
  if (livePaused() || document.hidden) {
    return;
  }
  fetch(location.href, { credentials: 'same-origin', headers: { 'X-Live': '1' } })
    .then((r) => (r.ok && !r.redirected ? r.text() : null))
    .then((html) => {
      if (!html || livePaused() || !cards.isConnected) { // paused, or another page by now
        return;
      }
      const next = new DOMParser().parseFromString(html, 'text/html');
      const nextCards = next.getElementById('acct-live');
      const nextRows = next.getElementById('acct-rows');
      if (nextCards && nextRows) {
        cards.innerHTML = nextCards.innerHTML;
        rows.innerHTML = nextRows.innerHTML;
      }
    })
    .catch(() => {
      // the next turn tries again
    });
}
function startLive() {
  clearInterval(liveTimer); // the page before may have had one
  const cards = document.querySelector('[data-live]');
  const rows = document.getElementById('acct-rows');
  if (!cards || !rows) {
    return;
  }
  showLive();
  const seconds = Math.max(2, Number.parseInt(cards.dataset.live, 10) || 5);
  liveTimer = setInterval(() => readLive(cards, rows), seconds * 1000);
}
document.addEventListener('DOMContentLoaded', startLive);
document.addEventListener('htmx:after:settle', startLive);

// A type-ahead that asks the server (data-suggest="/path"): its datalist filled with the names that match what is
// typed, so a page with thousands of names to choose from carries only a few of them.
let suggestTimer = null;
document.addEventListener('input', (event) => {
  const input = event.target.closest('input[data-suggest][list]');
  const list = input && document.getElementById(input.getAttribute('list'));
  if (!list) {
    return;
  }
  clearTimeout(suggestTimer);
  suggestTimer = setTimeout(() => {
    fetch(input.dataset.suggest + '?q=' + encodeURIComponent(input.value), { credentials: 'same-origin' })
      .then((r) => (r.ok ? r.json() : []))
      .then((names) => {
        list.replaceChildren(...names.map((n) => {
          const option = document.createElement('option');
          option.value = n;
          return option;
        }));
      })
      .catch(() => {
        // the names already in the page stay
      });
  }, 150);
});

// The Login log's strip: what the bar under the pointer holds, in the line under it.
document.addEventListener('mouseover', (e) => {
  const bar = e.target.closest ? e.target.closest('.strip-bars a[data-label]') : null;
  const label = document.querySelector('[data-strip-label]');
  if (bar && label) {
    label.textContent = bar.dataset.label;
  }
});

// a long form's section list: the section whose heading is nearest above the top of the view is marked
function markSections() {
  const links = [...document.querySelectorAll('.section-nav a[href^="#"]')];
  const targets = links.map((a) => document.getElementById(a.getAttribute('href').slice(1)));
  if (links.length === 0) {
    return;
  }
  let current = 0;
  targets.forEach((t, i) => {
    if (t && t.getBoundingClientRect().top <= 80) {
      current = i;
    }
  });
  links.forEach((a, i) => (i === current ? a.setAttribute('aria-current', 'true') : a.removeAttribute('aria-current')));
}
document.addEventListener('DOMContentLoaded', markSections);
document.addEventListener('scroll', markSections, { passive: true });

// a narrow screen: the panel beside the form gives way to one line in the save bar; "show" opens the panel there
function followPreview() {
  const strip = document.querySelector('.vs-preview-strip');
  if (!strip) {
    return;
  }
  // New and Edit virtual server: the panel and its line; Add NAS client: "On the device"
  const panel = document.getElementById(strip.dataset.copyFrom || 'vs-preview');
  const line = strip.querySelector('[data-preview-strip]');
  if (panel && line && panel.dataset.strip) {
    line.textContent = panel.dataset.strip;
  }
  const copy = strip.querySelector('[data-preview-copy]');
  if (panel && copy && strip.open) {
    copy.innerHTML = panel.innerHTML;
    copy.querySelectorAll('[id]').forEach((e) => e.removeAttribute('id')); // the panel keeps its ids, the copy none
  }
}
document.addEventListener('htmx:after:settle', followPreview);
document.addEventListener('toggle', (event) => {
  if (event.target.classList && event.target.classList.contains('vs-preview-strip')) {
    followPreview();
  }
}, true);

// A menu that opens over the page ("Test login…"): Escape, or a click anywhere else, closes it.
document.addEventListener('click', (event) => {
  document.querySelectorAll('details.test-on[open]').forEach((menu) => {
    if (!menu.contains(event.target)) {
      menu.open = false;
    }
  });
});
document.addEventListener('keydown', (event) => {
  const menu = event.key === 'Escape' && document.querySelector('details.test-on[open]');
  if (menu) {
    menu.open = false;
    menu.querySelector('summary').focus();
  }
});

// Ordered chips (data-chips="<datalist id>" on a text field of comma-separated names, such as a user's groups): each
// name a chip with its place, moved up or down or taken out; a name added from the list goes last. The field keeps
// the list in order and is what the form sends; without JavaScript it is typed as it is.
function chips(field) {
  if (field.dataset.chipsReady) {
    return;
  }
  field.dataset.chipsReady = 'true';
  const box = document.createElement('div');
  box.className = 'chips';
  box.setAttribute('role', 'list');
  box.setAttribute('aria-label', field.getAttribute('aria-label') || 'In order');
  const add = document.createElement('input');
  add.setAttribute('list', field.dataset.chips);
  add.placeholder = '+ add, then a comma or Enter';
  add.setAttribute('aria-label', 'Add one');
  add.className = 'chip-add';
  field.type = 'hidden';
  field.after(box, add);
  const names = () => field.value.split(',').map((n) => n.trim()).filter((n) => n);
  const save = (list) => {
    field.value = list.join(', ');
    field.dispatchEvent(new Event('change', { bubbles: true }));
    draw();
  };
  const button = (text, label, onClick) => {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = text;
    b.setAttribute('aria-label', label);
    b.addEventListener('click', onClick);
    return b;
  };
  function draw() {
    box.replaceChildren();
    const list = names();
    list.forEach((name, i) => {
      const chip = document.createElement('span');
      chip.className = 'chip';
      chip.setAttribute('role', 'listitem');
      const place = document.createElement('b');
      place.textContent = String(i + 1);
      chip.append(place, ' ' + name + ' ');
      if (i > 0) {
        chip.append(button('↑', 'Move ' + name + ' up', () => {
          [list[i - 1], list[i]] = [list[i], list[i - 1]];
          save(list);
        }));
      }
      if (i < list.length - 1) {
        chip.append(button('↓', 'Move ' + name + ' down', () => {
          [list[i], list[i + 1]] = [list[i + 1], list[i]];
          save(list);
        }));
      }
      chip.append(button('✕', 'Remove ' + name, () => save(list.filter((n, j) => j !== i))));
      box.append(chip);
    });
  }
  const take = () => {
    const list = names();
    const more = add.value.split(',').map((n) => n.trim()).filter((n, i, all) => n && !list.includes(n) && all.indexOf(n) === i);
    add.value = '';
    if (more.length > 0) {
      save([...list, ...more]);
    }
  };
  add.addEventListener('change', take);
  // a comma ends a name, and one picked from the list is whole: the form (and its preview) has it at once
  add.addEventListener('input', (event) => {
    const picked = !event.inputType || event.inputType === 'insertReplacementText';
    if (add.value.includes(',') || (picked && add.value)) {
      take();
    }
  });
  add.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      take();
    }
  });
  draw();
}
document.addEventListener('DOMContentLoaded', () => document.querySelectorAll('input[data-chips]').forEach(chips));
document.addEventListener('htmx:after:settle', () => document.querySelectorAll('input[data-chips]').forEach(chips));

// A file chosen (data-file-into="<textarea id>") is read into that text field, so the form sends its text; without
// JavaScript the text is pasted.
document.addEventListener('change', (event) => {
  const input = event.target.closest('input[type=file][data-file-into]');
  if (!input || !input.files || input.files.length === 0) {
    return;
  }
  const into = document.getElementById(input.dataset.fileInto);
  const most = Number(input.dataset.most || Infinity);
  const large = input.files[0].size > most;
  input.setCustomValidity(large ? 'The file is larger than ' + most / 1048576 + ' MiB: split it.' : '');
  if (large) {
    into.value = '';
    input.reportValidity();
    return;
  }
  const reader = new FileReader();
  reader.onload = () => {
    into.value = String(reader.result);
  };
  reader.readAsText(input.files[0]);
});

// Users selected in the list (data-picks): the bar that acts on them shows while any is, with how many.
// What acts on the whole list (data-unless-picked) gives way to it, so the two are not mistaken for each other.
function countPicked() {
  document.querySelectorAll('[data-unless-picked]').forEach((other) => {
    other.hidden = document.querySelector('form[data-picks] tbody .pick input:checked') !== null;
  });
  document.querySelectorAll('form[data-picks]').forEach((form) => {
    const boxes = [...form.querySelectorAll('tbody .pick input[type=checkbox]')];
    const picked = boxes.filter((b) => b.checked).length;
    form.querySelector('[data-picked]').hidden = picked === 0;
    const most = Number(form.dataset.most) || Infinity; // data-most: more at once are not taken
    form.querySelector('[data-picked-count]').textContent = picked + ' selected'
      + (picked > most ? ': at most ' + most + ' at once, filter the list first' : '');
    form.querySelectorAll('[data-picked] button').forEach((b) => {
      b.disabled = picked > most;
    });
    const all = form.querySelector('[data-pick-all]');
    all.checked = picked > 0 && picked === boxes.length;
    all.indeterminate = picked > 0 && picked < boxes.length;
  });
}
document.addEventListener('change', (event) => {
  if (event.target.matches('[data-pick-all]')) {
    event.target.closest('form').querySelectorAll('tbody .pick input[type=checkbox]').forEach((b) => {
      b.checked = event.target.checked;
    });
  }
  countPicked();
});
document.addEventListener('DOMContentLoaded', countPicked);
document.addEventListener('htmx:after:settle', countPicked);
window.addEventListener('pageshow', countPicked);

// A day picked next to a date field (data-date) is put into the form's date field, as if typed.
document.addEventListener('click', (event) => {
  const pick = event.target.closest('button[data-date]');
  if (pick) {
    const field = pick.closest('form').querySelector('input[type=date]');
    field.value = pick.dataset.date;
    field.dispatchEvent(new Event('change', { bubbles: true }));
  }
});

// The password a change needs (data-asked) shows once the preview of the change says so (data-asks). It is not in the
// part a preview replaces: what was typed in it stays.
function showAsked() {
  const changes = document.getElementById('user-changes');
  document.querySelectorAll('[data-asked], [data-asked-by]').forEach((asked) => {
    // without a preview (a device): once the field named holds another value than the one kept (data-was)
    const by = asked.dataset.askedBy && asked.closest('form').elements[asked.dataset.askedBy];
    asked.hidden = by ? by.value === by.dataset.was : !(changes && changes.hasAttribute('data-asks'));
    asked.querySelectorAll('input').forEach((input) => {
      input.required = !asked.hidden;
    });
  });
}
document.addEventListener('DOMContentLoaded', showAsked);
document.addEventListener('change', showAsked);
document.addEventListener('htmx:after:settle', showAsked);

// A test login in a user's panel: the password typed for it does not stay on the screen, whatever the answer.
document.addEventListener('htmx:finally:request', (event) => {
  if (String(event.detail.ctx.request.action).endsWith('/test-login')) {
    document.querySelectorAll('.test-here input[name=testPassword]').forEach((input) => {
      input.value = '';
    });
  }
});

// The Overview replaces itself every ten seconds: what someone unfolded (details[data-keep]) stays unfolded.
const unfolded = new Set();
document.addEventListener('toggle', (event) => {
  const key = event.target.dataset && event.target.dataset.keep;
  if (key && event.target.isConnected) {
    if (event.target.open) {
      unfolded.add(key);
    } else {
      unfolded.delete(key);
    }
  }
}, true);
document.addEventListener('htmx:after:settle', () => {
  document.querySelectorAll('details[data-keep]').forEach((d) => {
    if (unfolded.has(d.dataset.keep)) {
      d.open = true;
    }
  });
});
