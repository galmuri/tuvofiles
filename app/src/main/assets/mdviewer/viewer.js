// Shows a Markdown file as a page.



const parameters = new URLSearchParams(location.search);
const page = document.getElementById('page');
let size = Number(parameters.get('size')) || 19;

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

function setSize(value) {
  size = Math.min(40, Math.max(12, value));
  document.documentElement.style.setProperty('--size', `${size}px`);
  Native.onSize(size);
}

function decode(bytes) {
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch (e) {
    return new TextDecoder('euc-kr').decode(bytes);
  }
}

window.mdViewerPage = {
  sizeBy(delta) { setSize(size + delta); },
  night(enabled) { document.body.classList.toggle('night', enabled); },
  font(version) { return useFont(version); }
};

// Two fingers on the page make the letters larger or smaller.
let pinch = null;
const distanceOf = touches => Math.hypot(touches[0].clientX - touches[1].clientX,
  touches[0].clientY - touches[1].clientY);
document.addEventListener('touchstart', event => {
  pinch = event.touches.length === 2 && true
    ? { distance: distanceOf(event.touches) || 1, size } : null;
}, { passive: true });
document.addEventListener('touchmove', event => {
  if (!pinch || event.touches.length !== 2) {
    return;
  }
  event.preventDefault();
  const next = Math.min(40, Math.max(12, Math.round(pinch.size * distanceOf(event.touches) / pinch.distance)));
  if (next !== size) {
    const ratio = next / size;
    size = next;
    document.documentElement.style.setProperty('--size', `${size}px`);
    document.scrollingElement.scrollTop *= ratio;
  }
}, { passive: false });
const endPinch = event => {
  if (pinch && event.touches.length < 2) {
    pinch = null;
    Native.onSize(size);
  }
};
document.addEventListener('touchend', endPinch, { passive: true });
document.addEventListener('touchcancel', endPinch, { passive: true });

// Links to a place in the page stay in the page.
document.addEventListener('click', event => {
  const link = event.target.closest('a');
  const href = link?.getAttribute('href');
  if (href?.startsWith('#')) {
    event.preventDefault();
    const target = document.getElementById(decodeURIComponent(href.slice(1)).toLowerCase());
    target?.scrollIntoView();
  }
});

async function start() {
  window.mdViewerPage.night(parameters.get('night') === '1');
  document.documentElement.style.setProperty('--size', `${size}px`);
  await useFont(Number(parameters.get('font')) || 0);
  Native.onReady();
  try {
    const response = await fetch('document');
    if (!response.ok) throw new Error(`${response.status} ${response.statusText}`);
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (bytes.length > 8 * 1024 * 1024) throw new Error('big');
    const { render } = await import('./markdown.js');
    page.innerHTML = render(decode(bytes));
    Native.onLoaded();
  } catch (error) {
    console.warn(error);
    page.innerHTML = '';
    Native.onFailed(String(error?.message ?? error));
  }
}

start();

// A tap near the left or right edge turns the page by a screen's worth.
const TAP_EDGE = 0.25;
function edgeOf(x) {
  const view = window.visualViewport;
  const at = (x - view.offsetLeft) / view.width;
  if (at >= TAP_EDGE && at <= 1 - TAP_EDGE) {
    return 0;
  }
  // With one hand mode both edges go on.
  return at > 1 - TAP_EDGE || window.Native?.isOneHand?.() ? 1 : -1;
}
const canTurn = () => true;
function turnScreen(direction) {
  if (canTurn()) {
    window.scrollBy({
      top: direction * Math.max(100, window.visualViewport.height - 48), behavior: 'instant'
    });
  }
}
let pageTap = null;
document.addEventListener('touchstart', event => {
  pageTap = event.touches.length === 1 && canTurn() && !event.target.closest?.('a, input, button, summary')
    ? { x: event.touches[0].clientX, y: event.touches[0].clientY, time: Date.now() }
    : null;
}, { passive: true });
document.addEventListener('touchmove', event => {
  if (pageTap && (event.touches.length > 1 || Math.hypot(
    event.touches[0].clientX - pageTap.x, event.touches[0].clientY - pageTap.y) > 10)) {
    pageTap = null;
  }
}, { passive: true });
document.addEventListener('touchend', () => {
  const tap = pageTap;
  pageTap = null;
  // A long press selects text, and a tap with text selected only takes the selection away.
  if (tap && Date.now() - tap.time < 400 && String(window.getSelection?.() ?? '') === '') {
    const direction = edgeOf(tap.x);
    if (direction) {
      turnScreen(direction);
    }
  }
}, { passive: true });
window.mdViewerPage.turn = turnScreen;
