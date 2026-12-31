// Reads an EPUB book, a chapter at a time.

import { EpubError, openEpub, resolve } from './epub.js';

const parameters = new URLSearchParams(location.search);
const page = document.getElementById('page');
const where = document.getElementById('where');
const tocElement = document.getElementById('toc');
const previousButton = document.getElementById('previous');
const nextButton = document.getElementById('next');

const korean = (parameters.get('lang') || navigator.language || '').startsWith('ko');
const TEXT = korean ? {
  toc: '목차', previous: '← 이전 장', next: '다음 장 →', chapter: '장', untitled: '(제목 없음)'
} : {
  toc: 'Contents', previous: '← Previous', next: 'Next →', chapter: '', untitled: '(untitled)'
};

let size = Number(parameters.get('size')) || 20;
let gap = Number(parameters.get('gap')) || 175;
let book = null;
let index = 0;
let blobs = new Map();
let saveTimer = 0;

const MIME = {
  png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif',
  webp: 'image/webp', svg: 'image/svg+xml'
};
const REMOVED = 'script,iframe,object,embed,link,meta,style,form,audio,video,base,input,button,' +
  'select,textarea,canvas,applet';

// The font that the person added; the file is served by the app as "userfont".
let defaultFace = '';
async function useFont(version) {
  const root = document.documentElement;
  if (!defaultFace) {
    defaultFace = getComputedStyle(root).getPropertyValue('--face').trim();
  }
  let style = document.getElementById('userfont');
  if (!style) {
    style = document.createElement('style');
    style.id = 'userfont';
    document.head.appendChild(style);
  }
  const element = document.scrollingElement;
  const room = element.scrollHeight - element.clientHeight;
  const keep = room > 0 ? element.scrollTop / room : 0;
  if (version > 0) {
    style.textContent = `@font-face { font-family: "UserFont"; src: url("userfont?v=${version}"); }`;
    root.style.setProperty('--face', `"UserFont", ${defaultFace}`);
    try {
      await document.fonts.load('1em "UserFont"', '가Aa');
    } catch (e) {
      root.style.setProperty('--face', defaultFace);
    }
  } else {
    style.textContent = '';
    root.style.setProperty('--face', defaultFace);
  }
  const after = element.scrollHeight - element.clientHeight;
  if (room > 0 && after > 0) {
    element.scrollTop = keep * after;
  }
}

function setLook() {
  document.documentElement.style.setProperty('--size', `${size}px`);
  document.documentElement.style.setProperty('--gap', String(gap / 100));
}

const scroller = () => document.scrollingElement;

function fraction() {
  const element = scroller();
  const room = element.scrollHeight - element.clientHeight;
  return room > 0 ? Math.min(1, Math.max(0, element.scrollTop / room)) : 0;
}

function showWhere() {
  where.textContent = `${index + 1}/${book.spine.length} · ${Math.round(fraction() * 100)}%`;
}

function reportSoon() {
  showWhere();
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => Native.onPosition(index, fraction()), 400);
}

async function pictureOf(path) {
  if (blobs.has(path)) {
    return blobs.get(path);
  }
  const data = await book.read(path);
  if (!data) {
    return null;
  }
  const extension = path.split('.').pop().toLowerCase();
  const type = MIME[extension];
  if (!type) {
    return null;
  }
  const url = URL.createObjectURL(new Blob([data], { type }));
  blobs.set(path, url);
  return url;
}

/** Makes what a chapter holds fit to show: no scripts, no looks of its own, no outside links. */
async function clean(body, path) {
  for (const element of body.querySelectorAll(REMOVED)) {
    element.remove();
  }
  // A picture drawn as an svg is shown as a picture.
  for (const svg of [...body.querySelectorAll('svg')]) {
    const image = svg.querySelector('image');
    const link = image?.getAttribute('xlink:href') ?? image?.getAttribute('href');
    if (link) {
      const replacement = document.createElement('img');
      replacement.setAttribute('data-source', link);
      svg.replaceWith(replacement);
    } else {
      svg.remove();
    }
  }
  for (const element of body.querySelectorAll('*')) {
    for (const attribute of [...element.attributes]) {
      const name = attribute.name.toLowerCase();
      if (name.startsWith('on') || name === 'style' || name === 'class' || name === 'srcset') {
        element.removeAttribute(attribute.name);
      }
    }
  }
  for (const image of body.querySelectorAll('img')) {
    const source = image.getAttribute('data-source') ?? image.getAttribute('src') ?? '';
    image.removeAttribute('src');
    image.removeAttribute('data-source');
    if (/^data:image\//i.test(source)) {
      image.setAttribute('src', source);
      continue;
    }
    if (source && !/^[a-z][a-z0-9+.-]*:/i.test(source)) {
      const url = await pictureOf(resolve(path, source));
      if (url) {
        image.setAttribute('src', url);
        continue;
      }
    }
    image.replaceWith(document.createTextNode(image.getAttribute('alt') ?? ''));
  }
  for (const link of body.querySelectorAll('a')) {
    const href = link.getAttribute('href') ?? '';
    link.removeAttribute('href');
    if (href.startsWith('#')) {
      link.dataset.path = path;
      link.dataset.fragment = href.slice(1);
    } else if (href && !/^[a-z][a-z0-9+.-]*:/i.test(href)) {
      const [file, fragment = ''] = href.split('#');
      link.dataset.path = resolve(path, file);
      link.dataset.fragment = fragment;
    }
  }
}

async function documentOf(path) {
  const data = await book.text(path);
  if (data === null) {
    throw new EpubError('damaged');
  }
  let parsed = new DOMParser().parseFromString(data, 'application/xhtml+xml');
  if (parsed.getElementsByTagName('parsererror').length) {
    parsed = new DOMParser().parseFromString(data, 'text/html');
  }
  return parsed;
}

async function show(number, fragment = '', at = 0) {
  index = Math.min(book.spine.length - 1, Math.max(0, number));
  const item = book.spine[index];
  let parsed;
  try {
    parsed = await documentOf(item.path);
  } catch (error) {
    page.textContent = String(error?.message ?? error);
    return;
  }
  const body = parsed.body ?? parsed.documentElement;
  await clean(body, item.path);
  page.replaceChildren(...[...body.childNodes].map(node => document.importNode(node, true)));
  previousButton.disabled = index === 0;
  nextButton.disabled = index === book.spine.length - 1;
  tocElement.hidden = true;
  Native.onToc(false);
  const target = fragment && document.getElementById(fragment);
  if (target) {
    target.scrollIntoView();
  } else {
    // Where the last reading stopped; the pictures need a moment to give the chapter its height.
    scroller().scrollTop = 0;
    if (at > 0) {
      const place = () => {
        const element = scroller();
        element.scrollTop = at * Math.max(0, element.scrollHeight - element.clientHeight);
      };
      place();
      setTimeout(place, 150);
    }
  }
  reportSoon();
}

function showToc() {
  const items = book.toc.length ? book.toc : book.spine.map((item, number) => ({
    title: `${number + 1}${TEXT.chapter}`, href: item.path, fragment: '', level: 0
  }));
  const header = document.createElement('h2');
  header.textContent = TEXT.toc;
  const here = book.spine[index].path;
  const buttons = items.map(entry => {
    const button = document.createElement('button');
    button.textContent = entry.title || TEXT.untitled;
    button.style.paddingLeft = `${16 + entry.level * 20}px`;
    if (entry.href === here) {
      button.className = 'now';
    }
    button.addEventListener('click', () => go(entry.href, entry.fragment));
    return button;
  });
  tocElement.replaceChildren(header, ...buttons);
  tocElement.hidden = false;
  Native.onToc(true);
  tocElement.querySelector('.now')?.scrollIntoView({ block: 'center' });
}

function go(path, fragment) {
  const number = book.spine.findIndex(item => item.path === path);
  if (number >= 0) {
    return show(number, fragment);
  }
  tocElement.hidden = true;
  Native.onToc(false);
}

page.addEventListener('click', event => {
  const link = event.target.closest('a');
  if (link?.dataset.path !== undefined) {
    event.preventDefault();
    go(link.dataset.path, link.dataset.fragment);
  }
});
window.addEventListener('scroll', () => book && reportSoon(), { passive: true });
previousButton.addEventListener('click', () => show(index - 1));
nextButton.addEventListener('click', () => show(index + 1));

// Moving between chapters by hand: a swipe to the left or right, or a pull up at the end of a
// chapter or down at its start. The page follows the finger with some resistance, a note says what
// letting go will do, and the chapters slide past each other.
const SWIPE_DISTANCE = 40;
const PULL_DISTANCE = 50;
let drag = null;
let isTurning = false;

const hint = document.createElement('div');
hint.id = 'hint';
document.body.append(hint);

const NOTE = isKorean => isKorean ? {
  next: '다음 장 →', previous: '← 이전 장', pullNext: '↑ 위로 당겨 다음 장', pullPrevious: '↓ 아래로 당겨 이전 장',
  release: '놓으면 이동', last: '마지막 장입니다', first: '첫 장입니다'
} : {
  next: 'Next →', previous: '← Previous', pullNext: '↑ Pull up for next', pullPrevious: '↓ Pull down for previous',
  release: 'Release to go', last: 'This is the last chapter', first: 'This is the first chapter'
};
const note = NOTE(korean);

// How far the page moves for how far the finger has: more and more reluctantly.
function rubber(distance, range) {
  const sign = Math.sign(distance);
  const amount = Math.abs(distance);
  return sign * (1 - 1 / (amount * 0.55 / range + 1)) * range;
}

function placeHint(axis, direction) {
  hint.style.left = hint.style.right = hint.style.top = hint.style.bottom = 'auto';
  hint.style.transform = '';
  if (axis === 'h') {
    hint.style[direction === 'next' ? 'right' : 'left'] = '10px';
    hint.style.top = '45%';
  } else {
    hint.style.left = '50%';
    hint.style.transform = 'translateX(-50%)';
    hint.style[direction === 'next' ? 'bottom' : 'top'] = direction === 'next' ? '28px' : '14px';
  }
}

function showHint(text, progress, isReady) {
  hint.textContent = text;
  hint.style.opacity = String(Math.min(1, progress * 1.4));
  hint.classList.toggle('ready', isReady);
}

function springBack() {
  hint.style.opacity = '0';
  page.classList.add('snap');
  page.style.transform = '';
  setTimeout(() => page.classList.remove('snap'), 260);
}

const sleep = milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds));

/**
 * Turns to the other chapter. The chapter on the screen is copied into a card that slides away,
 * while the new chapter slides in underneath it, so the text never disappears for a moment.
 */
async function turn(direction, axis) {
  isTurning = true;
  const sign = direction === 'next' ? -1 : 1;
  const exitX = axis === 'h' ? sign * innerWidth : 0;
  const exitY = axis === 'v' ? sign * innerHeight : 0;
  hint.style.opacity = '0';
  const box = page.getBoundingClientRect();
  const scrolled = window.scrollY;
  const shown = page.style.transform;
  const ghost = document.createElement('div');
  ghost.id = 'ghost';
  const card = document.createElement('div');
  card.className = 'card';
  card.style.background = getComputedStyle(document.body).backgroundColor;
  card.style.transform = shown;
  const inner = document.createElement('div');
  inner.style.transform = `translateY(${-scrolled}px)`;
  const copy = page.cloneNode(true);
  copy.classList.remove('snap');
  copy.style.cssText = `position:absolute;margin:0;left:${box.left}px;top:0;width:${box.width}px;`;
  inner.append(copy);
  card.append(inner);
  ghost.append(card);
  ghost.style.top = `${scrolled}px`;
  document.body.append(ghost);
  document.documentElement.style.overflowX = 'hidden';
  page.style.transform = '';
  try {
    // Pulling down from the start of a chapter comes to the end of the one before.
    await show(direction === 'next' ? index + 1 : index - 1, '', direction === 'previous' && axis === 'v' ? 1 : 0);
    ghost.style.top = `${window.scrollY}px`;
    inner.style.transform = `translateY(${-scrolled}px)`;
    void card.offsetWidth;
    // A cross-fade: the new chapter is already there, and the old one melts away over it.
    card.classList.add('slide');
    card.style.opacity = '0';
    await sleep(340);
  } finally {
    ghost.remove();
    page.classList.remove('snap');
    page.style.transform = '';
    document.documentElement.style.overflowX = '';
    isTurning = false;
  }
}

// Two fingers on the page make the letters larger or smaller.
let pinch = null;
const distanceOf = touches => Math.hypot(touches[0].clientX - touches[1].clientX,
  touches[0].clientY - touches[1].clientY);
document.addEventListener('touchstart', event => {
  pinch = event.touches.length === 2 && book && tocElement.hidden
    ? { distance: distanceOf(event.touches) || 1, size } : null;
}, { passive: true });
document.addEventListener('touchmove', event => {
  if (!pinch || event.touches.length !== 2) {
    return;
  }
  event.preventDefault();
  const next = Math.min(44, Math.max(14, Math.round(pinch.size * distanceOf(event.touches) / pinch.distance)));
  if (next !== size) {
    const keep = fraction();
    size = next;
    setLook();
    scroller().scrollTop = keep * (scroller().scrollHeight - scroller().clientHeight);
  }
}, { passive: false });
const endPinch = event => {
  if (pinch && event.touches.length < 2) {
    pinch = null;
    Native.onLook(size, gap);
    reportSoon();
  }
};
document.addEventListener('touchend', endPinch, { passive: true });
document.addEventListener('touchcancel', endPinch, { passive: true });

document.addEventListener('touchstart', event => {
  drag = null;
  if (event.touches.length !== 1 || !book || !tocElement.hidden || isTurning) {
    return;
  }
  const element = scroller();
  const point = event.touches[0];
  page.classList.remove('snap');
  drag = {
    x: point.clientX, y: point.clientY, mode: null, direction: null, isReady: false,
    // Only a pull that starts where the chapter can't move any further counts.
    atTop: element.scrollTop <= 1,
    atBottom: element.scrollTop + element.clientHeight >= element.scrollHeight - 2,
    wide: Boolean(event.target.closest?.('pre, table'))
  };
}, { passive: true });

document.addEventListener('touchmove', event => {
  if (!drag) {
    return;
  }
  if (event.touches.length > 1) {
    const wasMoving = drag.mode !== null;
    drag = null;
    if (wasMoving) {
      springBack();
    }
    return;
  }
  const point = event.touches[0];
  const dx = point.clientX - drag.x;
  const dy = point.clientY - drag.y;
  const hasNext = index < book.spine.length - 1;
  const hasPrevious = index > 0;
  if (drag.mode === null) {
    if (String(window.getSelection?.() ?? '').length > 0) {
      drag = null;
      return;
    }
    if (Math.abs(dx) > 14 && Math.abs(dx) > Math.abs(dy) * 1.5 && !drag.wide) {
      drag.mode = 'h';
    } else if (Math.abs(dy) > 14 && Math.abs(dy) > Math.abs(dx) * 1.5) {
      const canPull = dy < 0 ? drag.atBottom && hasNext : drag.atTop && hasPrevious;
      if (!canPull) {
        drag = null;
        return;
      }
      drag.mode = 'v';
    } else {
      return;
    }
  }
  event.preventDefault();
  const distance = drag.mode === 'h' ? dx : dy;
  const direction = distance < 0 ? 'next' : 'previous';
  const exists = direction === 'next' ? hasNext : hasPrevious;
  const limit = drag.mode === 'h' ? SWIPE_DISTANCE : PULL_DISTANCE;
  drag.direction = direction;
  // Where there is no chapter the page gives only a little.
  const shift = rubber(distance, 300) * (exists ? 1 : 0.35);
  page.style.transform = drag.mode === 'h' ? `translateX(${shift}px)` : `translateY(${shift}px)`;
  placeHint(drag.mode, direction);
  const progress = Math.min(1, Math.abs(distance) / limit);
  const isReady = exists && progress >= 1;
  if (!exists) {
    showHint(direction === 'next' ? note.last : note.first, progress, false);
  } else if (isReady) {
    showHint(note.release, 1, true);
  } else if (drag.mode === 'h') {
    showHint(direction === 'next' ? note.next : note.previous, progress, false);
  } else {
    showHint(direction === 'next' ? note.pullNext : note.pullPrevious, progress, false);
  }
  if (isReady !== drag.isReady) {
    drag.isReady = isReady;
    window.Native?.onTick?.();
  }
}, { passive: false });

const endDrag = () => {
  const finished = drag;
  drag = null;
  if (!finished || finished.mode === null) {
    return;
  }
  if (finished.isReady) {
    turn(finished.direction, finished.mode);
  } else {
    springBack();
  }
};
document.addEventListener('touchend', endDrag, { passive: true });
document.addEventListener('touchcancel', () => {
  const wasMoving = drag?.mode != null;
  drag = null;
  if (wasMoving) {
    springBack();
  }
}, { passive: true });

// A tap on the right or left side turns the page: a screen's worth of the chapter, and at the
// end or start of it the next or previous chapter. A tap in the middle does nothing.
let tap = null;
document.addEventListener('touchstart', event => {
  tap = event.touches.length === 1 && book && tocElement.hidden && !isTurning
    ? { x: event.touches[0].clientX, y: event.touches[0].clientY, time: Date.now(),
        onLink: Boolean(event.target.closest?.('a')) }
    : null;
}, { passive: true });
document.addEventListener('touchmove', event => {
  if (tap && (event.touches.length > 1 ||
      Math.hypot(event.touches[0].clientX - tap.x, event.touches[0].clientY - tap.y) > 10)) {
    tap = null;
  }
}, { passive: true });
document.addEventListener('touchend', event => {
  const started = tap;
  tap = null;
  if (!started || started.onLink || Date.now() - started.time > 500 || isTurning ||
      String(window.getSelection?.() ?? '').length > 0) {
    return;
  }
  const edge = innerWidth / 4;
  const direction = started.x > innerWidth - edge ? 'next' : started.x < edge ? 'previous' : null;
  if (direction) {
    turnScreen(window.Native?.isOneHand?.() ? 'next' : direction);
  }
}, { passive: true });

function turnScreen(direction) {
  const element = scroller();
  const step = Math.max(100, element.clientHeight - 48);
  if (direction === 'next') {
    const atEnd = element.scrollTop + element.clientHeight >= element.scrollHeight - 2;
    if (!atEnd) {
      element.scrollBy({ top: step, behavior: 'smooth' });
    } else if (index < book.spine.length - 1) {
      turn('next', 'h');
    }
  } else if (element.scrollTop > 1) {
    element.scrollBy({ top: -step, behavior: 'smooth' });
  } else if (index > 0) {
    turn('previous', 'h');
  }
}

window.epubViewerPage = {
  turn(direction) {
    if (book && tocElement.hidden && !isTurning) {
      turnScreen(direction > 0 ? 'next' : 'previous');
    }
  },
  toc() {
    if (!book) {
      return;
    }
    if (tocElement.hidden) {
      showToc();
    } else {
      tocElement.hidden = true;
      Native.onToc(false);
    }
  },
  next() { if (book && index < book.spine.length - 1) { show(index + 1); } },
  previous() { if (book && index > 0) { show(index - 1); } },
  sizeBy(delta) {
    const keep = fraction();
    size = Math.min(44, Math.max(14, size + delta));
    setLook();
    scroller().scrollTop = keep * (scroller().scrollHeight - scroller().clientHeight);
    Native.onLook(size, gap);
    reportSoon();
  },
  gapBy(delta) {
    const keep = fraction();
    gap = Math.min(260, Math.max(120, gap + delta));
    setLook();
    scroller().scrollTop = keep * (scroller().scrollHeight - scroller().clientHeight);
    Native.onLook(size, gap);
    reportSoon();
  },
  bookmarkNow() {
    if (!book) {
      return;
    }
    let snippet = '';
    const walker = document.createTreeWalker(page, NodeFilter.SHOW_TEXT);
    while (walker.nextNode()) {
      const node = walker.currentNode;
      const text = node.textContent.replace(/\s+/g, ' ').trim();
      if (!text) {
        continue;
      }
      const range = document.createRange();
      range.selectNodeContents(node);
      const rect = range.getBoundingClientRect();
      if (rect.bottom > 70) {
        snippet = text.slice(0, 40);
        break;
      }
    }
    Native.onBookmark(index, fraction(), snippet);
  },
  jumpTo(chapter, at) { if (book) { show(chapter, '', at); } },
  night(enabled) { document.body.classList.toggle('night', enabled); },
  font(version) { return useFont(version); }
};

function codeOf(error) {
  return error instanceof EpubError ? error.code : 'error';
}

async function start() {
  window.epubViewerPage.night(parameters.get('night') === '1');
  document.documentElement.classList.toggle('wood', parameters.get('wood') === '1');
  setLook();
  await useFont(Number(parameters.get('font')) || 0);
  previousButton.textContent = TEXT.previous;
  nextButton.textContent = TEXT.next;
  Native.onReady();
  try {
    const response = await fetch('document');
    if (!response.ok) {
      throw new Error(`${response.status} ${response.statusText}`);
    }
    book = await openEpub(new Uint8Array(await response.arrayBuffer()));
    const number = Number(parameters.get('chapter')) || 0;
    const at = Number(parameters.get('at')) || 0;
    await show(number, '', at);
    Native.onLoaded(book.title, book.spine.length);
  } catch (error) {
    console.warn(error);
    Native.onFailed(codeOf(error), error?.message ?? String(error));
  }
}

start();
