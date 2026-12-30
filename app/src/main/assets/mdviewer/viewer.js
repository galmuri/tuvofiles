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
