// Saving automatically. What has been added is handed to the app as the bytes that would follow
// the document in a saved one, so the app can put the two together again if the viewer is closed
// without saving. The document itself is never changed.

const IDLE_MILLIS = 3000;
const MIN_GAP_MILLIS = 5000;
// A large document takes longer to make, so it is made less often.
const BYTES_PER_GAP_MILLISECOND = 4000;
const DRAFT_KEY = 'pdfjs_internal_editor_draft';

export function createDrafts({ getDocument, getManager, inkType, prepare, isSaving, hasChanges, send }) {
  let isEnabled = true;
  let isDirty = false;
  let isRunning = false;
  let activityTime = 0;
  let runTime = -MIN_GAP_MILLIS;
  let gap = MIN_GAP_MILLIS;
  let savedHash = null;
  let writtenHash = null;
  let collectedHash = null;
  let length = null;
  const pointers = new Set();

  function mark() {
    isDirty = true;
    activityTime = performance.now();
  }

  addEventListener('pointerdown', event => {
    pointers.add(event.pointerId);
    activityTime = performance.now();
  }, true);
  for (const type of ['pointerup', 'pointercancel']) {
    addEventListener(type, event => {
      pointers.delete(event.pointerId);
      mark();
    }, true);
  }
  for (const type of ['keyup', 'input', 'change']) {
    addEventListener(type, mark, true);
  }

  // The rectangle of the page that the curves, including their control points, stay inside.
  function boundsOf(lines, margin) {
    const bounds = [Infinity, Infinity, -Infinity, -Infinity];
    for (const line of lines) {
      for (let index = 0; index + 1 < line.length; index += 2) {
        const x = line[index];
        const y = line[index + 1];
        if (!Number.isNaN(x) && !Number.isNaN(y) && x !== null && y !== null) {
          bounds[0] = Math.min(bounds[0], x - margin);
          bounds[1] = Math.min(bounds[1], y - margin);
          bounds[2] = Math.max(bounds[2], x + margin);
          bounds[3] = Math.max(bounds[3], y + margin);
        }
      }
    }
    return bounds;
  }

  // The strokes of a drawing that is still going on, as PDF.js would save them.
  function drawing() {
    const peeked = getManager()?.peekDrawing();
    if (!peeked) {
      return null;
    }
    const { layer, outlines, options } = peeked;
    const { pageX, pageY, pageWidth, pageHeight } = layer.viewport.rawDims;
    const { lines, points } =
      outlines.serialize([pageX, pageY, pageWidth, pageHeight], false);
    const thickness = options['stroke-width'];
    const color = options.stroke;
    return {
      annotationType: inkType,
      color: [1, 3, 5].map(start => parseInt(color.slice(start, start + 2), 16)),
      opacity: options['stroke-opacity'],
      thickness,
      paths: { lines, points },
      pageIndex: layer.pageIndex,
      rect: boundsOf(lines, thickness),
      rotation: layer.viewport.rotation
    };
  }

  async function prefixMatches(document, data) {
    const original = await document.getData();
    return data.length >= original.length &&
      original.every((byte, index) => data[index] === byte);
  }

  async function run() {
    const document = getDocument();
    if (!document || !isEnabled || isRunning || isSaving()) {
      return;
    }
    isRunning = true;
    isDirty = false;
    runTime = performance.now();
    try {
      const storage = document.annotationStorage;
      const pending = drawing();
      if ((storage.size === 0 || !hasChanges()) && !pending) {
        if (writtenHash !== null) {
          writtenHash = null;
          Native.onDraftEmpty();
        }
        return;
      }
      const restore = prepare();
      let made;
      let hash;
      try {
        if (pending) {
          storage.setValue(DRAFT_KEY, pending);
        }
        hash = storage.serializable.hash;
        if (hash !== writtenHash && hash !== savedHash) {
          // What is saved is taken from the storage before this returns.
          made = document.saveDocument();
        }
      } finally {
        if (pending) {
          storage.remove(DRAFT_KEY);
        }
        restore();
      }
      if (!made) {
        if (hash === savedHash && writtenHash !== null) {
          writtenHash = null;
          Native.onDraftEmpty();
        }
        return;
      }
      const data = await made;
      if (length === null) {
        const { length: originalLength } = await document.getDownloadInfo();
        if (!await prefixMatches(document, data)) {
          isEnabled = false;
          Native.onDraftUnsupported();
          return;
        }
        length = originalLength;
      }
      if (!isEnabled || hash === savedHash) {
        return;
      }
      gap = Math.max(MIN_GAP_MILLIS, data.length / BYTES_PER_GAP_MILLISECOND);
      send(data.subarray(length), length);
      writtenHash = hash;
    } catch (error) {
      console.warn('Draft: ' + error);
      isDirty = true;
    } finally {
      isRunning = false;
    }
  }

  setInterval(() => {
    const now = performance.now();
    if (isDirty && !pointers.size && now - activityTime >= IDLE_MILLIS && now - runTime >= gap) {
      run();
    }
  }, 1000);

  return {
    mark,
    // Right away, for example when the app is left.
    flush() {
      pointers.clear();
      if (isDirty) {
        run();
      }
    },
    // Called with what a document is being made of.
    collect(hash) {
      collectedHash = hash;
    },
    // That document has been saved.
    saved() {
      savedHash = collectedHash;
      writtenHash = null;
      isDirty = false;
    }
  };
}
