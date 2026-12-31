// Shows an HWP or HWPX document. rhwp, in WebAssembly, lays out the pages and draws each as SVG.
// Text can be typed right into the document, within a paragraph, and the result saved.

import init, { HwpDocument } from './rhwp.js';

// How many pages around the visible one are kept drawn.
const KEPT_AROUND = 6;
// Space kept left and right of the text when the margins are cut off, in units of the page.
const TRIM_SPACE = 12;

const parameters = new URLSearchParams(location.search);
const container = document.getElementById('pages');

let bytes = null;
// The document as it came, and the password it was opened with.
let originalBytes = null;
let usedPassword;
let hwp = null;
// { element, sheet, width, height, bodyLeft, bodyRight, url, layout }
const pages = [];
const near = new Set();
let currentPage = 0;
let isTrimmed = false;

// rhwp asks the page how wide text is, with the fonts of this web view.
let measureContext = null;
let measureFont = '';
globalThis.measureTextWidth = (font, text) => {
  measureContext ??= document.createElement('canvas').getContext('2d');
  if (font !== measureFont) {
    measureContext.font = font;
    measureFont = font;
  }
  return measureContext.measureText(text).width;
};

const messageOf = error => String(error && error.message || error);

function open(password) {
  try {
    hwp = password === undefined
      ? new HwpDocument(bytes) : HwpDocument.openWithPassword(bytes, password);
  } catch (error) {
    const message = messageOf(error);
    if (password === undefined && message.includes('비밀번호가 필요')) {
      Native.onPasswordNeeded(false);
    } else if (password !== undefined && message.includes('일치하지')) {
      Native.onPasswordNeeded(true);
    } else {
      Native.onFailed(message);
    }
    return;
  }
  originalBytes = bytes;
  bytes = null;
  usedPassword = password;
  try {
    showPages();
  } catch (error) {
    Native.onFailed(messageOf(error));
  }
}

function measureOf(index) {
  const info = JSON.parse(hwp.getPageInfo(index));
  return {
    width: info.width, height: info.height,
    bodyLeft: info.bodyLeft ?? 0, bodyRight: info.bodyRight ?? info.width
  };
}

function addPage() {
  const index = pages.length;
  const element = document.createElement('div');
  element.className = 'page';
  element.dataset.index = index;
  const sheet = document.createElement('div');
  sheet.className = 'sheet';
  element.append(sheet);
  container.append(element);
  pages.push({ element, sheet, ...measureOf(index), url: null, layout: null });
}

function showPages() {
  const count = hwp.pageCount();
  while (pages.length < count) {
    addPage();
  }
  shapePages();
  pages.forEach(page => observer.observe(page.element));
  const first = Math.min(Math.max(parseInt(parameters.get('page'), 10) || 1, 1), count);
  Native.onLoaded(count);
  if (first > 1) {
    goToPage(first);
  }
  reportPage(true);
}

// The part of a page that is shown, from its left edge to its right one.
function visiblePart(page) {
  if (!isTrimmed || page.bodyRight - page.bodyLeft < page.width / 3) {
    return [0, page.width];
  }
  return [
    Math.max(0, page.bodyLeft - TRIM_SPACE), Math.min(page.width, page.bodyRight + TRIM_SPACE)
  ];
}

function shapePages() {
  for (const page of pages) {
    const [left, right] = visiblePart(page);
    page.element.style.aspectRatio = `${right - left} / ${page.height}`;
    page.sheet.style.width = `${100 * page.width / (right - left)}%`;
    page.sheet.style.left = `${-100 * left / (right - left)}%`;
  }
}

// Drawing the pages that can be seen, and forgetting the ones far away.

const waiting = [];
let isDrawing = false;

const observer = new IntersectionObserver(entries => {
  for (const entry of entries) {
    const index = Number(entry.target.dataset.index);
    if (entry.isIntersecting) {
      near.add(index);
      if (!pages[index].url && !waiting.includes(index)) {
        waiting.push(index);
      }
    } else {
      near.delete(index);
    }
  }
  draw();
}, { rootMargin: '100% 0px' });

function draw() {
  if (isDrawing) {
    return;
  }
  isDrawing = true;
  // One page at a time, so that scrolling goes on in between.
  setTimeout(() => {
    isDrawing = false;
    // The one nearest to what is read comes first.
    waiting.sort((a, b) => Math.abs(a - currentPage) - Math.abs(b - currentPage));
    const index = waiting.shift();
    if (index === undefined) {
      return;
    }
    if (near.has(index) && !pages[index].url) {
      drawPage(index);
      forgetFarPages();
    }
    draw();
  }, 0);
}

function drawPage(index) {
  const page = pages[index];
  page.sheet.querySelector('.failed')?.remove();
  try {
    // As a picture of its own, so that nothing of a document ever runs and names that are used
    // within one page don't meet those of another.
    const svg = hwp.renderPageSvg(index);
    page.url = URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml' }));
    const image = document.createElement('img');
    image.alt = '';
    image.src = page.url;
    page.sheet.prepend(image);
  } catch (error) {
    console.warn(messageOf(error));
    const note = document.createElement('div');
    note.className = 'failed';
    note.textContent = `${index + 1}쪽을 그리지 못했습니다.`;
    page.sheet.append(note);
  }
}

function forgetFarPages() {
  pages.forEach((page, index) => {
    if (page.url && !near.has(index) && Math.abs(index - currentPage) > KEPT_AROUND) {
      page.sheet.querySelectorAll('img').forEach(image => {
        URL.revokeObjectURL(image.src);
        image.remove();
      });
      URL.revokeObjectURL(page.url);
      page.url = null;
    }
  });
}

// Where one is. While zoomed in, what is seen is only a part of the window.

function reportPage(isForced) {
  if (!pages.length) {
    return;
  }
  const view = window.visualViewport;
  const middle = view.pageTop + view.height / 2;
  let low = 0;
  let high = pages.length - 1;
  while (low < high) {
    const half = (low + high + 1) >> 1;
    if (pages[half].element.offsetTop <= middle) {
      low = half;
    } else {
      high = half - 1;
    }
  }
  if (low !== currentPage || isForced) {
    currentPage = low;
    Native.onPage(low + 1);
  }
}

let isReporting = false;
function scheduleReport() {
  if (!isReporting) {
    isReporting = true;
    requestAnimationFrame(() => {
      isReporting = false;
      reportPage(false);
    });
  }
}
addEventListener('scroll', scheduleReport, { passive: true });
window.visualViewport.addEventListener('scroll', scheduleReport);
window.visualViewport.addEventListener('resize', scheduleReport);

function scrollToElement(element, offset) {
  const top = element.getBoundingClientRect().top + window.scrollY + offset;
  window.scrollTo(window.scrollX, top);
}

function goToPage(number) {
  const page = pages[number - 1];
  if (page) {
    scrollToElement(page.element, 0);
    scheduleReport();
  }
}

// Searching.

let search = null;
let searchNumber = 0;

// The text of a page, with the place of every letter of it. Pieces that follow each other on a
// line are joined, so that words are found where the look of the letters changes within them.
function textOf(page, index) {
  if (page.layout) {
    return page.layout;
  }
  const letters = [];
  const places = [];
  let end = null;
  for (const run of JSON.parse(hwp.getPageTextLayout(index)).runs) {
    const own = Array.from(run.displayText ?? run.text);
    const edges = run.displayCharX ?? run.charX;
    if (!own.length) {
      continue;
    }
    const follows = end && Math.abs(end.y - run.y) < run.h / 2 &&
      Math.abs(end.x - run.x) < run.h / 2;
    if (end && !follows) {
      letters.push('\n');
      places.push(null);
    }
    own.forEach((letter, number) => {
      letters.push(letter);
      const left = edges[number] ?? 0;
      places.push({ x: run.x + left, y: run.y, w: (edges[number + 1] ?? left) - left, h: run.h });
    });
    end = { x: run.x + run.w, y: run.y };
  }
  page.layout = { letters, places };
  return page.layout;
}

function matchesIn(page, index, wanted, isCaseSensitive) {
  const fold = letter => isCaseSensitive ? letter : letter.toLowerCase();
  const { letters, places } = textOf(page, index);
  const text = letters.map(fold);
  const target = Array.from(wanted).map(fold);
  const found = [];
  for (let start = 0; start + target.length <= text.length; start++) {
    if (target.every((letter, number) => text[start + number] === letter)) {
      // One box for each line that the match is on.
      const boxes = [];
      for (const place of places.slice(start, start + target.length)) {
        if (!place) {
          continue;
        }
        const box = boxes[boxes.length - 1];
        if (box && Math.abs(box.y - place.y) < 1) {
          box.w = place.x + place.w - box.x;
        } else {
          boxes.push({ ...place });
        }
      }
      found.push({ index, boxes });
      start += target.length - 1;
    }
  }
  return found;
}

function clearMarks() {
  container.querySelectorAll('.match').forEach(element => element.remove());
}

function mark(match, isCurrent) {
  const page = pages[match.index];
  match.elements = match.boxes.map(box => {
    const element = document.createElement('div');
    element.className = isCurrent ? 'match current' : 'match';
    element.style.left = `${100 * box.x / page.width}%`;
    element.style.top = `${100 * box.y / page.height}%`;
    element.style.width = `${100 * box.w / page.width}%`;
    element.style.height = `${100 * box.h / page.height}%`;
    page.sheet.append(element);
    return element;
  });
}

function select(number) {
  const { matches } = search;
  matches[search.current]?.elements.forEach(element => element.classList.remove('current'));
  search.current = (number + matches.length) % matches.length;
  const match = matches[search.current];
  match.elements.forEach(element => element.classList.add('current'));
  const element = match.elements[0];
  if (element) {
    const view = window.visualViewport;
    const box = element.getBoundingClientRect();
    // Into the middle of what is seen, also sideways when zoomed in.
    window.scrollBy(
      box.left + box.width / 2 - view.offsetLeft - view.width / 2,
      box.top + box.height / 2 - view.offsetTop - view.height / 3
    );
    scheduleReport();
  }
}

function report(isPending) {
  const total = search.matches.length;
  Native.onFind(total ? search.current + 1 : 0, total, isPending, !isPending && !total);
}

function find(query, isCaseSensitive) {
  const number = ++searchNumber;
  clearMarks();
  search = null;
  if (!query || !pages.length) {
    return;
  }
  search = { matches: [], current: -1 };
  const startPage = currentPage;
  let index = 0;
  const step = () => {
    if (number !== searchNumber) {
      return;
    }
    const until = performance.now() + 50;
    while (index < pages.length && performance.now() < until) {
      try {
        for (const match of matchesIn(pages[index], index, query, isCaseSensitive)) {
          search.matches.push(match);
          mark(match, false);
        }
      } catch (error) {
        console.warn(messageOf(error));
      }
      index++;
    }
    // The first one from where one has been reading is shown as soon as there is one.
    if (search.current < 0) {
      const first = search.matches.findIndex(match => match.index >= startPage);
      if (first >= 0) {
        select(first);
      } else if (index === pages.length && search.matches.length) {
        select(0);
      }
    }
    const isPending = index < pages.length;
    report(isPending);
    if (isPending) {
      setTimeout(step, 0);
    }
  };
  step();
}

// Printing. Android prints what this web view shows on paper, which is every page, each on a sheet
// of its own. The lines stay sharp.

let printNumber = 0;
let printUrls = [];

function endPrint() {
  printNumber++;
  document.getElementById('print')?.remove();
  printUrls.forEach(url => URL.revokeObjectURL(url));
  printUrls = [];
}

// A page that lies the other way than the paper is turned, so that it isn't made small.
function turned(svg, width, height) {
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${height}" height="${width}" ` +
    `viewBox="0 0 ${height} ${width}"><g transform="translate(${height} 0) rotate(90)">` +
    `${svg.replace(/^\s*<\?xml[^>]*\?>/, '')}</g></svg>`;
}

// The size and direction of paper that most pages have.
function paperOf() {
  const counts = new Map();
  for (const page of pages) {
    const key = `${Math.round(page.width)}x${Math.round(page.height)}`;
    const entry = counts.get(key) ?? { width: page.width, height: page.height, count: 0 };
    entry.count++;
    counts.set(key, entry);
  }
  return Array.from(counts.values()).sort((a, b) => b.count - a.count)[0];
}

async function preparePrint() {
  // No cursor on paper.
  closeCursor();
  endPrint();
  const number = printNumber;
  try {
    const paper = paperOf();
    const isLandscape = paper.width > paper.height;
    const sheets = document.createElement('div');
    sheets.id = 'print';
    document.body.append(sheets);
    for (let index = 0; index < pages.length; index++) {
      const { width, height } = pages[index];
      let svg = hwp.renderPageSvg(index);
      if ((width > height) !== isLandscape) {
        svg = turned(svg, width, height);
      }
      const url = URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml' }));
      printUrls.push(url);
      const sheet = document.createElement('div');
      sheet.className = 'printPage';
      const image = document.createElement('img');
      image.alt = '';
      const loaded = new Promise((resolve, reject) => {
        image.onload = resolve;
        image.onerror = () => reject(new Error(`${index + 1}쪽을 그리지 못했습니다.`));
      });
      image.src = url;
      sheet.append(image);
      sheets.append(sheet);
      await loaded;
      // The app can show how far it is, and stop it.
      await new Promise(resolve => setTimeout(resolve, 0));
      if (number !== printNumber) {
        return;
      }
      Native.onPrintProgress(index + 1, pages.length);
    }
    // In units of the page, of which there are 96 to an inch.
    Native.onPrintReady(paper.width, paper.height);
  } catch (error) {
    if (number === printNumber) {
      endPrint();
      Native.onPrintFailed(messageOf(error));
    }
  }
}

// Typing into the document. A tap puts a cursor into a paragraph, of the text itself, of a cell of
// a table or of a text box, or into a field that is there to be filled in. What is typed goes into
// a hidden text box that holds the same text, so that the keyboard, also while it puts a Korean
// letter together, works as anywhere else; every change of that box is made to the document.

// How many changes can be taken back.
const UNDO_LIMIT = 30;
// What is typed without a longer pause is taken back at once.
const PAUSE_MILLIS = 1500;
const EMPTY_BOXES = '□☐';
const FILLED_BOX = '■';

let isEditing = false;
// The paragraph or field with the cursor in it: { text, input, place, cursorOf, apply, read }
let target = null;
// { snapshot, revision } of the states before the changes that can be taken back.
const history = [];
let revision = 0;
let lastRevision = 0;
let savedRevision = 0;
// Whether the next change belongs to the same step as the one before.
let isSameStep = false;
let lastChangeTime = 0;

// A document that has been made for handing out is not to be changed.
function isForHandingOut() {
  const copy = usedPassword === undefined
    ? new HwpDocument(originalBytes) : HwpDocument.openWithPassword(originalBytes, usedPassword);
  try {
    return JSON.parse(copy.convertToEditable()).converted === true;
  } finally {
    copy.free();
  }
}

let isAllowed = null;

function startEditing() {
  try {
    isAllowed ??= !isForHandingOut();
  } catch (error) {
    console.warn(messageOf(error));
    isAllowed = false;
  }
  isEditing = isAllowed;
  Native.onEditing(isAllowed);
}

function paragraphOf(hit) {
  const section = hit.sectionIndex;
  if (hit.cellPath?.length && hit.parentParaIndex !== undefined) {
    const parent = hit.parentParaIndex;
    const path = JSON.stringify(hit.cellPath);
    return {
      read: () => hwp.getTextInCellByPath(
        section, parent, path, 0, hwp.getCellParagraphLengthByPath(section, parent, path)),
      insert: (offset, text) => hwp.insertTextInCellByPath(section, parent, path, offset, text),
      remove: (offset, count) => hwp.deleteTextInCellByPath(section, parent, path, offset, count),
      cursor: offset => hwp.getCursorRectByPath(section, parent, path, offset),
      fieldAt: offset => hwp.getFieldInfoAtByPath(section, parent, path, offset)
    };
  }
  const paragraph = hit.paragraphIndex;
  return {
    read: () => hwp.getTextRange(section, paragraph, 0, hwp.getParagraphLength(section, paragraph)),
    insert: (offset, text) => hwp.insertText(section, paragraph, offset, text),
    remove: (offset, count) => hwp.deleteText(section, paragraph, offset, count),
    cursor: offset => hwp.getCursorRect(section, paragraph, offset),
    fieldAt: offset => hwp.getFieldInfoAt(section, paragraph, offset)
  };
}

// The field to be filled in that was tapped, if it was one.
function fieldAt(hit, paragraph) {
  if (hit.isField) {
    return hit.fieldId;
  }
  const info = JSON.parse(paragraph.fieldAt(hit.charOffset ?? 0));
  return info.inField && info.fieldType === 'clickhere' ? info.fieldId : undefined;
}

// What a tap has picked, and where in its text, as a count of letters.
function targetOf(hit) {
  const paragraph = paragraphOf(hit);
  const offset = hit.charOffset ?? 0;
  const fieldId = fieldAt(hit, paragraph);
  if (fieldId !== undefined) {
    const find = () => JSON.parse(hwp.getFieldList()).find(field => field.fieldId === fieldId);
    const field = find();
    if (field) {
      const read = () => find()?.value ?? '';
      const text = read();
      const start = field.startCharIdx ?? offset;
      return {
        picked: {
          text, read,
          cursor: within => paragraph.cursor(start + within),
          apply: value => {
            hwp.setFieldValue(fieldId, value);
          }
        },
        offset: Math.min(Math.max(offset - start, 0), Array.from(text).length)
      };
    }
  }
  const text = paragraph.read();
  const picked = {
    text, read: paragraph.read, cursor: paragraph.cursor,
    apply: value => {
      // Only what differs is replaced, so that the rest keeps its look.
      const before = Array.from(picked.text);
      const after = Array.from(value);
      let start = 0;
      while (start < before.length && start < after.length && before[start] === after[start]) {
        start++;
      }
      let end = 0;
      while (end < before.length - start && end < after.length - start &&
          before[before.length - 1 - end] === after[after.length - 1 - end]) {
        end++;
      }
      const removed = before.length - start - end;
      const added = after.slice(start, after.length - end).join('');
      // The new text is put behind the old one first, to look like it.
      if (added) {
        paragraph.insert(start + removed, added);
      }
      if (removed) {
        paragraph.remove(start, removed);
      }
      if (paragraph.read() !== value) {
        throw new Error('이 자리의 글은 고칠 수 없습니다.');
      }
    }
  };
  return { picked, offset: Math.min(Math.max(offset, 0), Array.from(text).length) };
}

// As the text box counts, in code units, and back as the document counts, in letters.
const unitsOf = (text, letters) => Array.from(text).slice(0, letters).join('').length;
const lettersOf = (text, units) => Array.from(text.slice(0, units)).length;

let cursor = null;

function hideCursor() {
  cursor?.remove();
  cursor = null;
}

// Shows the cursor where the text box has it, and keeps the box there, so that the web view
// brings that place into view.
function placeCursor(isBroughtIntoView) {
  if (!target) {
    return;
  }
  const { input } = target;
  let rect;
  try {
    rect = JSON.parse(target.cursor(lettersOf(input.value, input.selectionEnd)));
  } catch (error) {
    console.warn(messageOf(error));
    hideCursor();
    return;
  }
  const page = pages[rect.pageIndex];
  if (!page) {
    return;
  }
  if (!cursor) {
    cursor = document.createElement('div');
    cursor.className = 'cursor';
  }
  cursor.style.left = `${100 * rect.x / page.width}%`;
  cursor.style.top = `${100 * rect.y / page.height}%`;
  cursor.style.height = `${100 * rect.height / page.height}%`;
  page.sheet.append(cursor);
  const box = cursor.getBoundingClientRect();
  input.style.left =
    `${Math.max(0, Math.min(box.left + window.scrollX, document.body.clientWidth - 4))}px`;
  input.style.top = `${box.top + window.scrollY}px`;
  if (isBroughtIntoView) {
    const view = window.visualViewport;
    const x = box.left - view.offsetLeft;
    const y = box.top - view.offsetTop;
    const right = x < 8 || x > view.width - 8 ? x - view.width / 2 : 0;
    const down = y < 8 || y + box.height > view.height - 8 ? y - view.height / 2 : 0;
    if (right || down) {
      window.scrollBy(right, down);
    }
  }
}

function closeCursor() {
  const old = target;
  target = null;
  hideCursor();
  old?.input.remove();
  isSameStep = false;
}

function openCursor(picked, offset) {
  const input = document.createElement('textarea');
  input.className = 'typing';
  input.spellcheck = false;
  input.setAttribute('autocomplete', 'off');
  input.setAttribute('autocorrect', 'off');
  input.setAttribute('autocapitalize', 'off');
  input.value = picked.text;
  const old = target;
  target = Object.assign(picked, { input });
  isSameStep = false;
  document.body.append(input);
  // A box of its own for every tap, so that the keyboard starts afresh and comes up again.
  input.focus({ preventScroll: true });
  old?.input.remove();
  const units = unitsOf(picked.text, offset);
  input.setSelectionRange(units, units);
  input.addEventListener('input', () => typed(input));
  placeCursor(true);
}

// Makes the document say what the text box says.
function typed(input) {
  if (target?.input !== input) {
    return;
  }
  const value = input.value.replace(/\r/g, '');
  if (value === target.text) {
    placeCursor(true);
    return;
  }
  const now = performance.now();
  const isNewStep = !isSameStep || now - lastChangeTime > PAUSE_MILLIS;
  const snapshot = hwp.saveSnapshot();
  try {
    target.apply(value);
    target.text = target.read();
  } catch (error) {
    hwp.restoreSnapshot(snapshot);
    hwp.discardSnapshot(snapshot);
    closeCursor();
    showChanges();
    Native.onEditFailed(messageOf(error));
    return;
  }
  if (isNewStep) {
    history.push({ snapshot, revision });
    if (history.length > UNDO_LIMIT) {
      hwp.discardSnapshot(history.shift().snapshot);
    }
  } else {
    hwp.discardSnapshot(snapshot);
  }
  isSameStep = true;
  lastChangeTime = now;
  revision = ++lastRevision;
  scheduleChanges();
  reportEdits();
}

// While typing, a keystroke must not wait for the pages to be drawn.
let isShowingScheduled = false;
function scheduleChanges() {
  if (!isShowingScheduled) {
    isShowingScheduled = true;
    setTimeout(() => {
      isShowingScheduled = false;
      showChanges();
    }, 30);
  }
}

document.addEventListener('selectionchange', () => {
  // Moved with the keys of a keyboard, for example.
  if (target && document.activeElement === target.input && target.input.value === target.text &&
      !isShowingScheduled) {
    placeCursor(false);
  }
});

addEventListener('resize', () => {
  // The keyboard has come up or gone. Zooming doesn't come here, so that it isn't fought against.
  if (target) {
    placeCursor(true);
  }
});

// A touch of a page must not take the keyboard away before the new cursor is there.
container.addEventListener('mousedown', event => {
  if (isEditing) {
    event.preventDefault();
  }
});

container.addEventListener('click', event => {
  const element = event.target.closest?.('.page');
  if (!isEditing || !element) {
    return;
  }
  const index = Number(element.dataset.index);
  const page = pages[index];
  const box = page.sheet.getBoundingClientRect();
  const x = (event.clientX - box.left) / box.width * page.width;
  const y = (event.clientY - box.top) / box.height * page.height;
  if (stamp) {
    // A tap beside it brings it there. What ends a drag of it is not such a tap.
    if (!event.target.closest('.stamp')) {
      moveStamp(index, x, y);
    }
    return;
  }
  try {
    const { picked, offset } = targetOf(JSON.parse(hwp.hitTest(index, x, y)));
    openCursor(picked, offset);
  } catch (error) {
    console.warn(messageOf(error));
    closeCursor();
    Native.onEditFailed(messageOf(error));
    return;
  }
  Native.onCursor();
});

// A seal or a signature, which is first moved to its place over the page and then made a part of
// the document, lying over the text.

const STAMP_MIN_MM = 5;
const STAMP_MAX_MM = 150;
// 96 units of a page, and 7200 of a document, make an inch.
const PAGE_UNITS_PER_MM = 96 / 25.4;
const DOCUMENT_UNITS_PER_PAGE_UNIT = 75;

let stamp = null;
let stampNumber = 0;

function stampSizeOf(value) {
  const width = value.widthMm * PAGE_UNITS_PER_MM;
  return { width, height: width * value.naturalHeight / value.naturalWidth };
}

// Where its upper left corner is, which stays on the page.
function stampPlaceOf(value) {
  const page = pages[value.pageIndex];
  const { width, height } = stampSizeOf(value);
  const left = Math.min(Math.max(value.x - width / 2, 0), Math.max(page.width - width, 0));
  const top = Math.min(Math.max(value.y - height / 2, 0), Math.max(page.height - height, 0));
  return { page, left, top, width, height };
}

function showStamp() {
  const { page, left, top, width, height } = stampPlaceOf(stamp);
  stamp.x = left + width / 2;
  stamp.y = top + height / 2;
  const { style } = stamp.element;
  style.left = `${100 * left / page.width}%`;
  style.top = `${100 * top / page.height}%`;
  style.width = `${100 * width / page.width}%`;
  style.height = `${100 * height / page.height}%`;
  if (stamp.element.parentNode !== page.sheet) {
    page.sheet.append(stamp.element);
  }
}

// Where a stamp is expected to go: on "(인)" or "(印)" in the line with the cursor, at the cursor,
// or in the middle of what is seen.
function stampSpot() {
  if (target) {
    try {
      const { input } = target;
      const at = input.selectionStart;
      const rectAt = units => JSON.parse(target.cursor(lettersOf(input.value, units)));
      const mark = Array.from(input.value.matchAll(/[(（]\s*[인印]?\s*[)）]/g))
        .sort((a, b) => Math.abs(a.index - at) - Math.abs(b.index - at))[0];
      let first = rectAt(mark ? mark.index : at);
      let last = mark ? rectAt(mark.index + mark[0].length) : first;
      if (last.pageIndex !== first.pageIndex || Math.abs(last.y - first.y) > first.height / 2) {
        last = first;
      }
      return {
        pageIndex: first.pageIndex, x: (first.x + last.x) / 2, y: first.y + first.height / 2
      };
    } catch (error) {
      console.warn(messageOf(error));
    }
  }
  const view = window.visualViewport;
  const x = view.pageLeft + view.width / 2;
  const y = view.pageTop + view.height / 2;
  const index = Math.max(0, Math.min(currentPage, pages.length - 1));
  const box = pages[index].sheet.getBoundingClientRect();
  const page = pages[index];
  return {
    pageIndex: index,
    x: (x - window.scrollX - box.left) / box.width * page.width,
    y: (y - window.scrollY - box.top) / box.height * page.height
  };
}

async function startStamp(data, widthMm) {
  cancelStamp();
  const number = ++stampNumber;
  const url = `data:image/png;base64,${data}`;
  const image = new Image();
  image.src = url;
  try {
    await image.decode();
  } catch (error) {
    if (number === stampNumber) {
      Native.onStampEnded();
      Native.onEditFailed(messageOf(error));
    }
    return;
  }
  if (number !== stampNumber || !isEditing) {
    return;
  }
  const spot = stampSpot();
  closeCursor();
  const element = document.createElement('div');
  element.className = 'stamp';
  element.style.backgroundImage = `url(${url})`;
  stamp = {
    ...spot, data, element, widthMm,
    naturalWidth: image.naturalWidth, naturalHeight: image.naturalHeight
  };
  let from = null;
  element.addEventListener('pointerdown', event => {
    element.setPointerCapture(event.pointerId);
    from = { x: event.clientX, y: event.clientY };
  });
  element.addEventListener('pointermove', event => {
    if (!from || !element.hasPointerCapture(event.pointerId)) {
      return;
    }
    const page = pages[stamp.pageIndex];
    const box = page.sheet.getBoundingClientRect();
    stamp.x += (event.clientX - from.x) / box.width * page.width;
    stamp.y += (event.clientY - from.y) / box.height * page.height;
    from = { x: event.clientX, y: event.clientY };
    showStamp();
  });
  showStamp();
  const box = element.getBoundingClientRect();
  const view = window.visualViewport;
  if (box.top < view.offsetTop || box.bottom > view.offsetTop + view.height) {
    element.scrollIntoView({ block: 'center', inline: 'nearest' });
  }
}

function moveStamp(index, x, y) {
  Object.assign(stamp, { pageIndex: index, x, y });
  showStamp();
}

function stampSize(factor) {
  if (stamp) {
    stamp.widthMm = Math.min(Math.max(stamp.widthMm * factor, STAMP_MIN_MM), STAMP_MAX_MM);
    showStamp();
  }
}

function cancelStamp() {
  stampNumber++;
  stamp?.element.remove();
  stamp = null;
}

// The places in the text that the picture may belong to. It lies where it has been put whichever it
// is, but it must belong to one that is on the same page.
function stampAnchors(hit) {
  const section = hit.sectionIndex;
  if (hit.cellPath?.length && hit.parentParaIndex !== undefined) {
    // The paragraph of the table first, as a picture in a cell is bound to the cell.
    return [
      [section, hit.parentParaIndex, 0, ''],
      [section, hit.parentParaIndex, 0, JSON.stringify(hit.cellPath)]
    ];
  }
  return [[section, hit.paragraphIndex, hit.charOffset ?? 0, '']];
}

// Puts the picture into the document, and returns whether it is where it was meant to be.
function insertStamp(anchor, value, place) {
  const [section, paragraph, offset, cellPath] = anchor;
  const units = number => Math.round(number * DOCUMENT_UNITS_PER_PAGE_UNIT);
  const png = Uint8Array.from(atob(value.data), letter => letter.charCodeAt(0));
  const result = JSON.parse(hwp.insertPicture(section, paragraph, offset, cellPath, png,
    units(place.width), units(place.height), value.naturalWidth, value.naturalHeight, 'png',
    'stamp', units(place.left), units(place.top)));
  if (!result.ok) {
    return false;
  }
  hwp.setPictureProperties(section, result.paraIdx, result.controlIdx, JSON.stringify({
    treatAsChar: false, textWrap: 'InFrontOfText', vertRelTo: 'Paper', horzRelTo: 'Paper',
    vertAlign: 'Top', horzAlign: 'Left',
    vertOffset: units(place.top), horzOffset: units(place.left)
  }));
  return JSON.parse(hwp.getPageControlLayout(value.pageIndex)).controls.some(control =>
    control.type === 'image' && control.secIdx === section &&
    control.paraIdx === result.paraIdx && control.controlIdx === result.controlIdx &&
    Math.abs(control.x - place.left) < 3 && Math.abs(control.y - place.top) < 3);
}

function placeStamp() {
  if (!stamp) {
    return;
  }
  const value = stamp;
  const place = stampPlaceOf(value);
  let failure = '';
  let isPlaced = false;
  const snapshot = hwp.saveSnapshot();
  try {
    const anchors = [];
    // What is under its middle, then under its corners, as there may be no text under it.
    for (const [across, down] of [[0.5, 0.5], [0, 0.5], [1, 0.5], [0.5, 0], [0.5, 1]]) {
      const hit = JSON.parse(hwp.hitTest(value.pageIndex,
        place.left + across * place.width, place.top + down * place.height));
      anchors.push(...stampAnchors(hit));
    }
    const tried = new Set();
    for (const anchor of anchors) {
      const key = JSON.stringify(anchor);
      if (tried.has(key)) {
        continue;
      }
      tried.add(key);
      try {
        isPlaced = insertStamp(anchor, value, place);
      } catch (error) {
        failure = messageOf(error);
        console.warn(failure);
      }
      if (isPlaced) {
        break;
      }
      hwp.restoreSnapshot(snapshot);
    }
  } catch (error) {
    failure = messageOf(error);
    console.warn(failure);
  }
  if (!isPlaced) {
    hwp.restoreSnapshot(snapshot);
    hwp.discardSnapshot(snapshot);
    showChanges();
    // It stays, to be put somewhere else.
    showStamp();
    Native.onStampFailed(failure);
    return;
  }
  history.push({ snapshot, revision });
  if (history.length > UNDO_LIMIT) {
    hwp.discardSnapshot(history.shift().snapshot);
  }
  isSameStep = false;
  revision = ++lastRevision;
  const { widthMm } = value;
  cancelStamp();
  showChanges();
  reportEdits();
  Native.onStamped(widthMm);
}

// Puts something in at the cursor, as if it had been typed, for the buttons of the app.
function type(value) {
  if (!target) {
    Native.onNoCursor();
    return;
  }
  const { input } = target;
  input.setRangeText(value, input.selectionStart, input.selectionEnd, 'end');
  // A step of its own.
  isSameStep = false;
  typed(input);
  isSameStep = false;
}

// Fills the empty box that is nearest to the cursor.
function fillBox() {
  if (!target) {
    Native.onNoCursor();
    return;
  }
  const { input } = target;
  const at = input.selectionStart;
  let nearest = -1;
  for (let index = 0; index < input.value.length; index++) {
    if (EMPTY_BOXES.includes(input.value[index]) &&
        (nearest < 0 || Math.abs(index - at) < Math.abs(nearest - at))) {
      nearest = index;
    }
  }
  if (nearest < 0) {
    Native.onNoBox();
    return;
  }
  input.setSelectionRange(nearest, nearest + 1);
  type(FILLED_BOX);
}

// Puts in the mark of where a seal goes, "(인)" or "(印)". If the line already has the other one,
// the one nearest to the cursor is changed into this one.
function sealMark(letter) {
  if (!target) {
    Native.onNoCursor();
    return;
  }
  const { input } = target;
  const other = letter === '인' ? '印' : '인';
  const at = input.selectionStart;
  const distance = match => Math.abs(match.index - at);
  const found = Array.from(input.value.matchAll(new RegExp(`[(（]\\s*${other}\\s*[)）]`, 'g')))
    .sort((a, b) => distance(a) - distance(b))[0];
  if (found) {
    input.setSelectionRange(found.index, found.index + found[0].length);
  }
  type(`(${letter})`);
}

// Everything on screen follows the document again.
function showChanges() {
  searchNumber++;
  search = null;
  clearMarks();
  endPrint();
  const count = hwp.pageCount();
  while (pages.length > count) {
    const page = pages.pop();
    observer.unobserve(page.element);
    near.delete(pages.length);
    if (page.url) {
      URL.revokeObjectURL(page.url);
    }
    page.element.remove();
  }
  pages.forEach((page, index) => {
    Object.assign(page, measureOf(index), { layout: null });
    if (!page.url) {
      return;
    }
    if (near.has(index)) {
      redrawPage(page, index);
    } else {
      // Drawn again when it comes near.
      page.sheet.querySelectorAll('img').forEach(image => {
        URL.revokeObjectURL(image.src);
        image.remove();
      });
      URL.revokeObjectURL(page.url);
      page.url = null;
    }
  });
  while (pages.length < count) {
    addPage();
    observer.observe(pages[pages.length - 1].element);
  }
  shapePages();
  Native.onPages(count);
  reportPage(true);
  placeCursor(true);
}

// The old picture stays until the new one is there, so that nothing flickers while typing.
function redrawPage(page, index) {
  const url = URL.createObjectURL(
    new Blob([hwp.renderPageSvg(index)], { type: 'image/svg+xml' }));
  page.url = url;
  const image = document.createElement('img');
  image.alt = '';
  const show = () => {
    if (page.url !== url) {
      // A newer one is on its way.
      return;
    }
    page.sheet.querySelectorAll('img').forEach(old => {
      URL.revokeObjectURL(old.src);
      old.remove();
    });
    page.sheet.prepend(image);
  };
  image.src = url;
  image.decode().then(show, show);
}

let reported = '';
function reportEdits() {
  const canTakeBack = history.length > 0;
  const isChanged = revision !== savedRevision;
  const state = `${canTakeBack} ${isChanged}`;
  if (state !== reported) {
    reported = state;
    Native.onEdited(canTakeBack, isChanged);
  }
}

function undo() {
  const last = history.pop();
  if (!last) {
    return;
  }
  hwp.restoreSnapshot(last.snapshot);
  hwp.discardSnapshot(last.snapshot);
  revision = last.revision;
  isSameStep = false;
  if (target) {
    // The cursor stays where it was, with the text as it was.
    const { input } = target;
    const at = input.selectionStart;
    target.text = target.read();
    input.value = target.text;
    const units = Math.min(at, input.value.length);
    input.setSelectionRange(units, units);
  }
  showChanges();
  reportEdits();
}

// Saving, in the kind of file that the document came in, with the same password.

const SAVE_PIECE = 384 * 1024;

function exportDocument() {
  const isHwpx = hwp.getSourceFormat() === 'hwpx';
  const result = usedPassword === undefined
    ? (isHwpx ? hwp.exportHwpxWithReport() : hwp.exportHwpWithReport())
    : (isHwpx ? hwp.exportHwpxWithPasswordAndReport(usedPassword)
      : hwp.exportHwpWithPasswordAndReport(usedPassword));
  try {
    const losses = JSON.parse(result.contentLoss()).count ?? 0;
    return { data: result.takeBytes(), losses };
  } finally {
    result.free();
  }
}

function save() {
  try {
    const { data, losses } = exportDocument();
    // What can't even be opened again here must not take the place of anything.
    const again = usedPassword === undefined
      ? new HwpDocument(data) : HwpDocument.openWithPassword(data, usedPassword);
    const isDifferent = again.pageCount() !== hwp.pageCount();
    again.free();
    Native.onSaveStart();
    for (let start = 0; start < data.length; start += SAVE_PIECE) {
      const piece = data.subarray(start, start + SAVE_PIECE);
      let text = '';
      for (let from = 0; from < piece.length; from += 0x8000) {
        text += String.fromCharCode(...piece.subarray(from, from + 0x8000));
      }
      Native.onSaveChunk(btoa(text));
    }
    Native.onSaveEnd(data.length, losses, isDifferent, revision, hwp.getSourceFormat() === 'hwpx');
  } catch (error) {
    Native.onSaveFailed(messageOf(error));
  }
}

window.hwpViewerPage = {
  startEditing,
  stopEditing() {
    isEditing = false;
    cancelStamp();
    closeCursor();
  },
  startStamp,
  stampSize,
  placeStamp,
  cancelStamp,
  type,
  fillBox,
  sealMark,
  undo,
  save,
  saved(value) {
    savedRevision = value;
    isSameStep = false;
    reportEdits();
  },
  preparePrint,
  endPrint,
  password(value) {
    open(value);
  },
  goToPage,
  find,
  findAgain(isPrevious) {
    if (search?.matches.length) {
      select(search.current + (isPrevious ? -1 : 1));
      report(false);
    }
  },
  closeFind() {
    searchNumber++;
    search = null;
    clearMarks();
  },
  night(enabled) {
    document.body.classList.toggle('night', enabled);
  },
  trim(enabled) {
    const page = currentPage;
    isTrimmed = enabled;
    shapePages();
    if (pages.length) {
      goToPage(page + 1);
    }
  }
};

async function start() {
  window.hwpViewerPage.night(parameters.get('night') === '1');
  document.documentElement.classList.toggle('wood', parameters.get('wood') === '1');
  isTrimmed = parameters.get('trim') === '1';
  Native.onReady();
  try {
    await init({ module_or_path: 'rhwp_bg.wasm' });
    const response = await fetch('document');
    if (!response.ok) {
      throw new Error(`${response.status} ${response.statusText}`);
    }
    bytes = new Uint8Array(await response.arrayBuffer());
  } catch (error) {
    Native.onFailed(messageOf(error));
    return;
  }
  open();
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
const canTurn = () => !isEditing && !stamp;
function turnScreen(direction) {
  if (canTurn()) {
    window.scrollBy({
      top: direction * Math.max(100, window.visualViewport.height - 48), behavior: 'instant'
    });
  }
}
let pageTap = null;
document.addEventListener('touchstart', event => {
  pageTap = event.touches.length === 1 && canTurn() && !event.target.closest?.('a, input, textarea, button, .stamp')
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
window.hwpViewerPage.turn = turnScreen;
