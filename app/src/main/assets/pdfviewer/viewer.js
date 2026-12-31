// The page of the PDF viewer. Everything it needs comes from the app; nothing is loaded from the
// network. `Native` is the object of the app, see PdfViewerActivity.

import * as pdfjsLib from './pdfjs/pdf.min.mjs';
import { createDrafts } from './drafts.js';
import { createPen } from './pen.js';

globalThis.pdfjsLib = pdfjsLib;

const {
  AnnotationEditorParamsType, AnnotationEditorType, PermissionFlag
} = pdfjsLib;

const {
  EventBus, LinkTarget, PDFFindController, PDFLinkService, PDFViewer
} = await import('./pdfjs/pdf_viewer.mjs');

const HIGHLIGHT_COLORS =
  'yellow=#FFFF98,green=#53FFBC,blue=#80EBFF,pink=#FFCBE6,red=#FF4F5F';
// Bytes of a saved document handed to the app at a time; a multiple of three for base64.
const SAVE_CHUNK_SIZE = 384 * 1024;
const TOOLS = {
  none: AnnotationEditorType.NONE,
  highlight: AnnotationEditorType.HIGHLIGHT,
  ink: AnnotationEditorType.INK,
  eraser: AnnotationEditorType.INK,
  text: AnnotationEditorType.FREETEXT
};
const PARAMETERS = {
  highlightColor: AnnotationEditorParamsType.HIGHLIGHT_COLOR,
  inkColor: AnnotationEditorParamsType.INK_COLOR,
  inkThickness: AnnotationEditorParamsType.INK_THICKNESS,
  textColor: AnnotationEditorParamsType.FREETEXT_COLOR,
  textSize: AnnotationEditorParamsType.FREETEXT_SIZE
};
const FIND_NOT_FOUND = 1;
const FIND_PENDING = 3;

pdfjsLib.GlobalWorkerOptions.workerSrc =
  new URL('pdfjs/pdf.worker.min.mjs', location.href).href;

const parameters = new URLSearchParams(location.search);
const container = document.getElementById('viewerContainer');

const eventBus = new EventBus();
const linkService = new PDFLinkService({ eventBus, externalLinkTarget: LinkTarget.SELF });
const findController = new PDFFindController({ eventBus, linkService });
const viewer = new PDFViewer({
  container,
  eventBus,
  linkService,
  findController,
  annotationEditorMode: AnnotationEditorType.NONE,
  annotationEditorHighlightColors: HIGHLIGHT_COLORS,
  imageResourcesPath: 'pdfjs/images/'
});
linkService.setViewer(viewer);

let pdfDocument = null;
let outlineDestinations = [];
let passwordCallback = null;
let password;
let query = '';
let isCaseSensitive = false;
let findState = 0;
let editorManager = null;
// Whether to go back to reading once a highlight has been added to the selected text.
let isHighlightingSelection = false;
let isSaving = false;
let hasBeenSaved = false;

const pen = createPen({
  viewer,
  container,
  types: AnnotationEditorType,
  getManager: () => editorManager,
  onPen: () => Native.onPen(),
  onPenDown: () => cancelPinch(),
  onChanged: () => {
    Native.onModified();
    drafts.mark();
  }
});

const drafts = createDrafts({
  getDocument: () => pdfDocument,
  getManager: () => editorManager,
  inkType: AnnotationEditorType.INK,
  prepare: () => addMemoPictures(),
  isSaving: () => isSaving,
  hasChanges: () => hasSomethingToSave(),
  send(data, length) {
    Native.onDraftStart();
    sendChunks(data, chunk => Native.onDraftChunk(chunk));
    Native.onDraftEnd(length, data.length);
  }
});

function asset(name) {
  return new URL('pdfjs/' + name + '/', location.href).href;
}

function load(source) {
  return pdfjsLib.getDocument({
    ...source,
    cMapUrl: asset('cmaps'),
    cMapPacked: true,
    standardFontDataUrl: asset('standard_fonts'),
    wasmUrl: asset('wasm'),
    iccUrl: asset('iccs'),
    // The app answers requests of the page, not necessarily those of the worker.
    useWorkerFetch: false,
    // The whole file is on the phone, so it is read in one piece.
    disableRange: true,
    enableXfa: false
  });
}

async function open() {
  Native.onReady();
  const task = load({ url: new URL('document.pdf', location.href).href });
  task.onPassword = (callback, reason) => {
    passwordCallback = callback;
    Native.onPasswordNeeded(reason === pdfjsLib.PasswordResponses.INCORRECT_PASSWORD);
  };
  task.onProgress = ({ loaded, total }) => {
    if (total > 0) {
      Native.onLoadProgress(Math.min(100, Math.floor(loaded * 100 / total)));
    }
  };
  try {
    pdfDocument = await task.promise;
  } catch (error) {
    Native.onError(String(error && error.message || error));
    return;
  }
  const storage = pdfDocument.annotationStorage;
  storage.onSetModified = () => {
    // Drawing a page with radio buttons or check boxes already puts their values into the
    // storage, which PDF.js reports as a change and would make leaving ask about saving. In a
    // tool the report is taken as it is, because what is being written is not there to see yet.
    if (viewer.annotationEditorMode === AnnotationEditorType.NONE && !hasSomethingToSave()) {
      // So that the next change is reported again.
      storage.resetModified();
      return;
    }
    Native.onModified();
  };
  Native.onExtractable(await isExtractable());
  viewer.setDocument(pdfDocument);
  linkService.setDocument(pdfDocument, null);
}

// Whether a form has been filled in by hand since the document was opened or saved.
let hasTypedIntoForm = false;
for (const type of ['input', 'change']) {
  // Before PDF.js takes the value over, so that the report of the change finds this set.
  container.addEventListener(type, () => { hasTypedIntoForm = true; }, true);
}

// Whether there is something that the user has added, removed or filled in. The values that
// PDF.js itself sets for a form are plain ones, unlike what is added or removed.
function hasSomethingToSave() {
  if (hasTypedIntoForm) {
    return true;
  }
  try {
    return Array.from(pdfDocument.annotationStorage).some(([, entry]) =>
      typeof entry?.serialize === 'function' || entry?.annotationType !== undefined ||
      entry?.deleted);
  } catch (error) {
    // Better to ask once too often than to lose a change.
    return true;
  }
}

// A document may forbid putting its pages into another one.
async function isExtractable() {
  const permissions = await pdfDocument.getPermissions();
  if (!permissions) {
    return true;
  }
  const allowed = Array.from(permissions);
  return allowed.includes(PermissionFlag.ASSEMBLE) ||
    allowed.includes(PermissionFlag.MODIFY_CONTENTS);
}

eventBus.on('annotationeditoruimanager', event => {
  editorManager = event.uiManager;
});

eventBus.on('annotationeditormodechanged', event => {
  if (isHighlightingSelection && event.mode === AnnotationEditorType.HIGHLIGHT) {
    isHighlightingSelection = false;
    // The highlight is added right after the mode has changed.
    setTimeout(() => setMode(AnnotationEditorType.NONE), 100);
    return;
  }
  if (event.mode !== AnnotationEditorType.INK) {
    pen.setEraser(false);
  }
  reportTool(event.mode);
});

function reportTool(mode) {
  const tool = pen.isEraser ? 'eraser' : Object.keys(TOOLS).find(name => TOOLS[name] === mode);
  if (tool) {
    applyDefaults(tool);
    Native.onTool(tool);
  }
}

// PDF.js asks for another mode, for example to highlight or when something added is tapped twice.
// Not while erasing: undoing the erasing of a highlight would otherwise leave the eraser.
eventBus.on('showannotationeditorui', event => {
  if (!pen.isEraser) {
    setMode(event.mode);
  }
});

eventBus.on('switchannotationeditormode', event => {
  if (editorManager && !pen.isEraser) {
    viewer.annotationEditorMode = event;
  }
});

// The colors and sizes for what is added next, by the name of the parameter.
const defaults = new Map();

function applyDefaults(tool) {
  // Something still selected would be changed instead.
  deselect();
  for (const [name, value] of defaults) {
    if (name.startsWith(tool)) {
      editorManager.updateParams(PARAMETERS[name], value);
    }
  }
}

function deselect() {
  // The first call only finishes what is being written.
  editorManager.unselectAll();
  editorManager.unselectAll();
}

function setMode(mode) {
  if (editorManager && viewer.annotationEditorMode !== mode) {
    // While it is still shown; otherwise a memo being changed would be measured as empty.
    editorManager.commitOrRemove();
    deselect();
    viewer.annotationEditorMode = { mode };
  }
}

// Documents may forbid changes.
const isEditable = () => Boolean(editorManager);

// Letters that PDF.js can't write itself, such as Korean ones. A memo containing them is given a
// picture of its text, which pdf.worker.min.mjs (modified for this) puts into the document.
const OTHER_LETTERS = /[^\t\n\r\x20-\x7e\xa0-\xff]/;
// Pixels of the picture for one point of the page, about 360 dots per inch.
const PICTURE_SCALE = 5;
const PICTURE_MAX_PIXELS = 4000000;

function drawMemo({ value, rect, fontSize, rotation }) {
  let width = rect[2] - rect[0];
  let height = rect[3] - rect[1];
  if (rotation % 180 !== 0) {
    [width, height] = [height, width];
  }
  const scale = Math.min(PICTURE_SCALE, Math.sqrt(PICTURE_MAX_PIXELS / (width * height)));
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.round(width * scale));
  canvas.height = Math.max(1, Math.round(height * scale));
  const context = canvas.getContext('2d', { willReadFrequently: true });
  const font = size => `${size * scale}px Helvetica, Arial, sans-serif`;
  const lines = value.split('\n');
  context.font = font(fontSize);
  const widest = Math.max(1, ...lines.map(line => context.measureText(line).width));
  // Made smaller if it doesn't fit, as PDF.js does for other memos.
  const size = fontSize * Math.min(1, canvas.width / widest,
    canvas.height / (1.35 * fontSize * scale * lines.length));
  context.font = font(size);
  lines.forEach((line, index) => context.fillText(line, 0, (1 + 1.35 * index) * size * scale));
  const pixels = context.getImageData(0, 0, canvas.width, canvas.height).data;
  // One bit for each pixel; 0 is painted in the color of the memo, 1 is left as it is.
  const rowLength = Math.ceil(canvas.width / 8);
  const bytes = new Uint8Array(rowLength * canvas.height).fill(0xff);
  for (let y = 0; y < canvas.height; y++) {
    for (let x = 0; x < canvas.width; x++) {
      if (pixels[(y * canvas.width + x) * 4 + 3] > 110) {
        bytes[y * rowLength + (x >> 3)] &= ~(0x80 >> (x & 7));
      }
    }
  }
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
  return { width: canvas.width, height: canvas.height, hex };
}

// Returns a function that puts everything back.
function addMemoPictures() {
  const changed = [];
  for (const [, editor] of pdfDocument.annotationStorage) {
    if (editor?.constructor?._editorType !== AnnotationEditorType.FREETEXT ||
      typeof editor.serialize !== 'function') {
      continue;
    }
    const serialize = editor.serialize;
    editor.serialize = function (...parameters) {
      const result = serialize.apply(this, parameters);
      if (result?.value && OTHER_LETTERS.test(result.value)) {
        result.picture = drawMemo(result);
      }
      return result;
    };
    changed.push(editor);
  }
  return () => changed.forEach(editor => delete editor.serialize);
}

// A new document of some of the pages.
async function extractPages(includePages) {
  let source = pdfDocument;
  let task = null;
  // PDF.js leaves out some changes when it takes pages, such as the removal of a memo that had
  // been saved. So the pages are then taken from the document as it would be saved.
  if (pdfDocument.annotationStorage.size > 0) {
    task = load({ data: await pdfDocument.saveDocument(), password });
    source = await task.promise;
  }
  try {
    return await source.extractPages([{ document: null, includePages }]);
  } finally {
    await task?.destroy();
  }
}

// Has PDF.js make a document, with everything that has been added, and hands it to the app.
async function sendDocument(make) {
  if (!pdfDocument || isSaving) {
    return;
  }
  isSaving = true;
  try {
    // What is being drawn or written is taken over first.
    await pen.settle();
    editorManager?.endCurrentEditing();
    const restore = addMemoPictures();
    let data;
    try {
      drafts.collect(pdfDocument.annotationStorage.serializable.hash);
      data = await make();
    } finally {
      restore();
    }
    if (!data) {
      throw new Error('PDF.js could not make the document');
    }
    send(data);
  } catch (error) {
    Native.onSaveFailed(String(error && error.message || error));
  } finally {
    isSaving = false;
  }
}

// In base64, a piece at a time.
function sendChunks(data, sendChunk) {
  for (let start = 0; start < data.length; start += SAVE_CHUNK_SIZE) {
    const chunk = data.subarray(start, start + SAVE_CHUNK_SIZE);
    let text = '';
    for (let index = 0; index < chunk.length; index += 0x8000) {
      text += String.fromCharCode.apply(null, chunk.subarray(index, index + 0x8000));
    }
    sendChunk(btoa(text));
  }
}

function send(data) {
  Native.onSaveStart();
  sendChunks(data, chunk => Native.onSaveChunk(chunk));
  Native.onSaveEnd(data.length);
}

// Where the document was left, with the zoom: the pages are shown the way they were last time.
const savedScale = parseFloat(parameters.get('scale'));
const savedLeft = parseFloat(parameters.get('left'));
const savedTop = parseFloat(parameters.get('top'));
let hasMovedSinceOpen = false;
['touchstart', 'wheel', 'keydown'].forEach(type => {
  container.addEventListener(type, () => { hasMovedSinceOpen = true; }, { once: true, passive: true });
});

// The place is kept as the distance from the corner of the page, in pixels of a page that is not
// zoomed, so that it comes back to the same pixel at any zoom.
function goToSavedView(page) {
  const pageView = viewer.getPageView(page - 1);
  if (savedScale > 0 && pageView && isFinite(savedLeft) && isFinite(savedTop)) {
    const div = pageView.div;
    const scale = viewer.currentScale;
    container.scrollTop = div.offsetTop + div.clientTop + savedTop * scale;
    container.scrollLeft = div.offsetLeft + div.clientLeft + savedLeft * scale;
  } else {
    viewer.currentPageNumber = page;
  }
}

let viewTimer = 0;
let lastLocation = null;

// Tells the app how the pages are zoomed and where they are, so that it can keep that.
function reportView() {
  clearTimeout(viewTimer);
  viewTimer = 0;
  if (!pdfDocument || !lastLocation) {
    return;
  }
  const pageView = viewer.getPageView(lastLocation.pageNumber - 1);
  if (!pageView) {
    return;
  }
  const isPageWidth = viewer.currentScaleValue === 'page-width';
  const div = pageView.div;
  const scale = viewer.currentScale;
  const left = (container.scrollLeft - div.offsetLeft - div.clientLeft) / scale;
  const top = (container.scrollTop - div.offsetTop - div.clientTop) / scale;
  Native.onView(lastLocation.pageNumber, isPageWidth ? 0 : scale,
    Math.round(left * 1000) / 1000, Math.round(top * 1000) / 1000);
}

eventBus.on('updateviewarea', event => {
  lastLocation = event.location;
  if (viewTimer) {
    clearTimeout(viewTimer);
  }
  viewTimer = setTimeout(reportView, 200);
});

// The opening screen of the app stays until a page has been drawn, so that the blank pages that are
// there before that are not seen.
let isFirstPaintReported = false;
eventBus.on('pagerendered', () => {
  if (isFirstPaintReported) {
    return;
  }
  isFirstPaintReported = true;
  requestAnimationFrame(() => requestAnimationFrame(() => Native.onFirstPaint()));
});

eventBus.on('pagesinit', () => {
  viewer.currentScaleValue = savedScale > 0 ? String(savedScale) : 'page-width';
  isZoomedByTap = savedScale > 0;
  const page = parseInt(parameters.get('page'), 10);
  if (page >= 1 && page <= viewer.pagesCount && (page > 1 || savedScale > 0)) {
    goToSavedView(page);
    // The pages that are not drawn yet may turn out to be of another size, which moves the
    // place; once the page has been drawn it is put right again, if nobody has moved it.
    const again = event => {
      if (event.pageNumber !== page) {
        return;
      }
      eventBus.off('pagerendered', again);
      if (!hasMovedSinceOpen) {
        goToSavedView(page);
      }
    };
    eventBus.on('pagerendered', again);
  }
  Native.onEditable(isEditable());
  Native.onLoaded(viewer.pagesCount);
  Native.onPage(viewer.currentPageNumber);
});

eventBus.on('pagechanging', event => Native.onPage(event.pageNumber));

function reportMatches(count) {
  Native.onFind(count.current, count.total, findState === FIND_PENDING,
    findState === FIND_NOT_FOUND);
}

eventBus.on('updatefindmatchescount', event => reportMatches(event.matchesCount));

eventBus.on('updatefindcontrolstate', event => {
  findState = event.state;
  reportMatches(event.matchesCount);
});

function dispatchFind(type, findPrevious) {
  eventBus.dispatch('find', {
    source: window,
    type,
    query,
    caseSensitive: isCaseSensitive,
    entireWord: false,
    highlightAll: true,
    findPrevious,
    matchDiacritics: false
  });
}

async function flattenOutline() {
  const entries = [];
  outlineDestinations = [];
  const add = (items, level) => {
    for (const item of items) {
      if (entries.length >= 3000) {
        return;
      }
      entries.push({ title: item.title, level });
      outlineDestinations.push(item.dest);
      add(item.items || [], level + 1);
    }
  };
  add(await pdfDocument.getOutline() || [], 0);
  return entries;
}

function changedByButton() {
  drafts.mark();
  // After saving, taking something back is a change too, which PDF.js doesn't always tell.
  if (hasBeenSaved) {
    Native.onModified();
  }
}

// Places that were left by a jump, to go back to.
const places = [];

function rememberPlace() {
  const pageView = pdfDocument && viewer.getPageView(viewer.currentPageNumber - 1);
  if (!pageView) {
    return;
  }
  const { div } = pageView;
  const scale = viewer.currentScale;
  const place = {
    page: viewer.currentPageNumber,
    zoom: viewer.currentScaleValue,
    left: (container.scrollLeft - div.offsetLeft - div.clientLeft) / scale,
    top: (container.scrollTop - div.offsetTop - div.clientTop) / scale
  };
  const last = places[places.length - 1];
  if (last && last.page === place.page && Math.abs(last.top - place.top) < 20) {
    return;
  }
  places.push(place);
  if (places.length > 30) {
    places.shift();
  }
  Native.onHistory(places.length);
}

function goBack() {
  const place = places.pop();
  Native.onHistory(places.length);
  if (!place) {
    return;
  }
  viewer.currentScaleValue = place.zoom;
  const { div } = viewer.getPageView(place.page - 1);
  const scale = viewer.currentScale;
  container.scrollTop = div.offsetTop + div.clientTop + place.top * scale;
  container.scrollLeft = div.offsetLeft + div.clientLeft + place.left * scale;
}

// Links in the document and entries of the contents jump through here.
const goToDestination = linkService.goToDestination.bind(linkService);
linkService.goToDestination = destination => {
  rememberPlace();
  return goToDestination(destination);
};

// Small pictures of the pages over the document. Only those on the screen are drawn.
let thumbnails = null;

function closeThumbnails() {
  if (!thumbnails) {
    return;
  }
  thumbnails.observer.disconnect();
  thumbnails.root.remove();
  thumbnails = null;
  Native.onThumbnails(false);
}

async function drawThumbnail(cell) {
  const page = await pdfDocument.getPage(Number(cell.dataset.page));
  const rotation = (page.rotate + viewer.pagesRotation) % 360;
  const width = Math.min(360, cell.clientWidth * window.devicePixelRatio);
  const scale = width / page.getViewport({ scale: 1, rotation }).width;
  const viewport = page.getViewport({ scale, rotation });
  const canvas = cell.querySelector('canvas');
  canvas.width = Math.ceil(viewport.width);
  canvas.height = Math.ceil(viewport.height);
  await page.render({ canvasContext: canvas.getContext('2d'), viewport }).promise;
}

function showThumbnails() {
  if (!pdfDocument || thumbnails) {
    return;
  }
  const root = document.createElement('div');
  root.id = 'thumbnails';
  const grid = document.createElement('div');
  grid.className = 'grid';
  const close = document.createElement('button');
  close.className = 'close';
  close.textContent = '\u2715';
  close.addEventListener('click', closeThumbnails);
  root.append(grid, close);

  const wanted = new Set();
  let isDrawing = false;
  // One at a time, which is enough for the screen and spares the memory.
  async function draw() {
    if (isDrawing) {
      return;
    }
    isDrawing = true;
    while (wanted.size && thumbnails?.root === root) {
      const cell = wanted.values().next().value;
      wanted.delete(cell);
      try {
        await drawThumbnail(cell);
      } catch (error) {
        console.error(error);
      }
    }
    isDrawing = false;
  }

  const observer = new IntersectionObserver(entries => {
    for (const { target, isIntersecting } of entries) {
      if (isIntersecting) {
        wanted.add(target);
      } else {
        wanted.delete(target);
        target.querySelector('canvas').width = 0;
      }
    }
    draw();
  }, { root, rootMargin: '300px 0px' });

  let current = null;
  for (let number = 1; number <= viewer.pagesCount; number++) {
    const cell = document.createElement('div');
    cell.className = 'cell';
    cell.dataset.page = number;
    const box = document.createElement('div');
    box.className = 'box';
    const canvas = document.createElement('canvas');
    canvas.width = 0;
    box.append(canvas);
    const label = document.createElement('span');
    label.textContent = number;
    cell.append(box, label);
    cell.addEventListener('click', () => {
      rememberPlace();
      closeThumbnails();
      viewer.currentPageNumber = number;
    });
    if (number === viewer.currentPageNumber) {
      cell.classList.add('current');
      current = cell;
    }
    grid.append(cell);
  }
  document.body.append(root);
  thumbnails = { root, observer };
  current?.scrollIntoView({ block: 'center' });
  grid.querySelectorAll('.cell').forEach(cell => observer.observe(cell));
  Native.onThumbnails(true);
}

window.pdfViewerPage = {
  back() {
    goBack();
  },
  thumbnails() {
    showThumbnails();
  },
  closeThumbnails() {
    closeThumbnails();
  },
  password(value) {
    password = value;
    passwordCallback?.(value);
  },
  find(text, caseSensitive) {
    if (!query && text) {
      rememberPlace();
    }
    query = text;
    isCaseSensitive = caseSensitive;
    dispatchFind('', false);
  },
  findAgain(previous) {
    dispatchFind('again', previous);
  },
  closeFind() {
    query = '';
    eventBus.dispatch('findbarclose', { source: window });
  },
  goToPage(page) {
    if (page >= 1 && page <= viewer.pagesCount) {
      rememberPlace();
      viewer.currentPageNumber = page;
    }
  },
  async showOutline() {
    if (pdfDocument) {
      Native.onOutline(JSON.stringify(await flattenOutline()));
    }
  },
  goToOutline(index) {
    const destination = outlineDestinations[index];
    if (destination) {
      linkService.goToDestination(destination);
    }
  },
  fit(value) {
    viewer.currentScaleValue = value;
  },
  night(enabled) {
    document.body.classList.toggle('night', enabled);
  },
  rotate() {
    viewer.pagesRotation = (viewer.pagesRotation + 90) % 360;
  },
  tool(name) {
    isHighlightingSelection = false;
    if (!(name in TOOLS)) {
      return;
    }
    pen.setEraser(name === 'eraser');
    if (editorManager && viewer.annotationEditorMode === TOOLS[name]) {
      // Between the pen and the eraser the mode stays the same.
      deselect();
      reportTool(TOOLS[name]);
    } else {
      setMode(TOOLS[name]);
    }
  },
  fingerDraws(value) {
    pen.setFingerDraws(value);
  },
  flushDraft() {
    drafts.flush();
  },
  flushView() {
    reportView();
  },
  saved() {
    hasBeenSaved = true;
    hasTypedIntoForm = false;
    drafts.saved();
  },
  // Highlights the selected text. Without a selection, highlights can be changed instead.
  highlight() {
    if (!editorManager) {
      return;
    }
    pen.setEraser(false);
    drafts.mark();
    const selection = getSelection();
    if (selection && !selection.isCollapsed &&
      selection.anchorNode?.parentElement?.closest('.textLayer')) {
      if (viewer.annotationEditorMode === AnnotationEditorType.NONE) {
        isHighlightingSelection = true;
        const color = defaults.get('highlightColor');
        if (color) {
          editorManager.updateParams(PARAMETERS.highlightColor, color);
        }
      }
      editorManager.highlightSelection('main_toolbar');
    } else {
      setMode(AnnotationEditorType.HIGHLIGHT);
    }
  },
  // A color or size, for what is selected and for what is added next.
  parameter(name, value) {
    drafts.mark();
    if (!(name in PARAMETERS)) {
      return;
    }
    defaults.set(name, value);
    if (!editorManager || viewer.annotationEditorMode === AnnotationEditorType.NONE) {
      return;
    }
    if (editorManager.hasSelection) {
      editorManager.updateParams(PARAMETERS[name], value);
      deselect();
    }
    editorManager.updateParams(PARAMETERS[name], value);
  },
  undo() {
    editorManager?.undo();
    changedByButton();
  },
  redo() {
    editorManager?.redo();
    changedByButton();
  },
  remove() {
    editorManager?.delete();
    changedByButton();
  },
  save() {
    return sendDocument(() => pdfDocument.saveDocument());
  },
  // A new document of some of the pages, given as an array of first and last page numbers.
  extract(ranges) {
    const includePages = ranges.map(([first, last]) => [first - 1, last - 1]);
    return sendDocument(() => extractPages(includePages));
  }
};

window.pdfViewerPage.night(parameters.get('night') === '1');
document.documentElement.classList.toggle('wood', parameters.get('wood') === '1');

// Fit again after the phone was turned. A keyboard coming up changes the height only.
let windowWidth = window.innerWidth;
window.addEventListener('resize', () => {
  if (window.innerWidth === windowWidth) {
    return;
  }
  windowWidth = window.innerWidth;
  const value = viewer.currentScaleValue;
  if (pdfDocument && (value === 'page-width' || value === 'page-fit')) {
    viewer.currentScaleValue = value;
  }
});

// Zooming and moving with two fingers, which also works while one finger draws: the pages are only
// stretched while the fingers move, and drawn again when they are lifted.
let pinch = null;
const distance = touches => Math.hypot(
  touches[0].clientX - touches[1].clientX, touches[0].clientY - touches[1].clientY);
const middle = touches => [
  (touches[0].clientX + touches[1].clientX) / 2, (touches[0].clientY + touches[1].clientY) / 2
];

function cancelPinch() {
  if (pinch) {
    pinch = null;
    viewer.viewer.style.transform = '';
    viewer.viewer.style.transformOrigin = '';
  }
}

container.addEventListener('touchstart', event => {
  if (event.touches.length === 2 && pdfDocument && pen.mayZoom()) {
    const [x, y] = middle(event.touches);
    const rectangle = viewer.viewer.getBoundingClientRect();
    pinch = { start: distance(event.touches), factor: 1, x, y, dx: 0, dy: 0 };
    viewer.viewer.style.transformOrigin = `${x - rectangle.left}px ${y - rectangle.top}px`;
  }
}, { passive: true });

container.addEventListener('touchmove', event => {
  if (pinch && event.touches.length === 2) {
    event.preventDefault();
    const factor = distance(event.touches) / pinch.start;
    pinch.factor = Math.min(8 / viewer.currentScale,
      Math.max(0.25 / viewer.currentScale, factor));
    const [x, y] = middle(event.touches);
    pinch.dx = x - pinch.x;
    pinch.dy = y - pinch.y;
    viewer.viewer.style.transform =
      `translate(${pinch.dx}px, ${pinch.dy}px) scale(${pinch.factor})`;
  }
}, { passive: false });

function endPinch(event) {
  if (!pinch || event.touches.length >= 2) {
    return;
  }
  const { factor, x, y, dx, dy } = pinch;
  pinch = null;
  viewer.viewer.style.transform = '';
  viewer.viewer.style.transformOrigin = '';
  if (Math.abs(factor - 1) > 0.02) {
    viewer.updateScale({ scaleFactor: factor, origin: [x, y] });
  }
  container.scrollLeft -= dx;
  container.scrollTop -= dy;
}

container.addEventListener('touchend', endPinch);
container.addEventListener('touchcancel', endPinch);

// Tapping twice switches between the width of the screen and a closer look.
let isZoomedByTap = false;
container.addEventListener('dblclick', event => {
  // At the edges two quick taps turn two pages.
  if (!pdfDocument || viewer.annotationEditorMode !== AnnotationEditorType.NONE ||
      edgeOf(event.clientX) !== 0) {
    return;
  }
  getSelection()?.removeAllRanges();
  if (isZoomedByTap) {
    viewer.currentScaleValue = 'page-width';
  } else {
    viewer.updateScale({ scaleFactor: 2.2, origin: [event.clientX, event.clientY] });
  }
  isZoomedByTap = !isZoomedByTap;
});

open();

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
const canTurn = () => Boolean(pdfDocument) && viewer.annotationEditorMode === AnnotationEditorType.NONE;
function turnScreen(direction) {
  if (canTurn()) {
    container.scrollBy({
      top: direction * Math.max(100, container.clientHeight - 48), behavior: 'instant'
    });
  }
}
let pageTap = null;
document.addEventListener('touchstart', event => {
  pageTap = event.touches.length === 1 && canTurn() && !event.target.closest?.('a, input, textarea, select, button, label, .linkAnnotation, .annotationLayer section')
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
window.pdfViewerPage.turn = turnScreen;
