// The pen and the fingers, and the eraser.
//
// Once only the pen draws, fingers move and zoom the pages. The eraser removes single strokes and
// highlights. It is a tool of its own, and also what the pen does while its button is pressed.

// How far around the pointer is erased, in pixels of the screen.
const PEN_RADIUS = 8;
const FINGER_RADIUS = 14;
// How long fingers are still ignored after the pen has been seen above the screen.
const HOVER_MILLIS = 300;

export function createPen({ viewer, container, types, getManager, onPen, onChanged, onPenDown }) {
  let fingerDraws = true;
  let isEraser = false;
  const pens = new Set();
  let hoverTime = -HOVER_MILLIS;
  let hasSeenPen = false;
  let gesture = null;
  // What the drawing that is going on is made with.
  let drawingType = null;

  const isDrawing = () => viewer.annotationEditorMode === types.INK ||
    viewer.annotationEditorMode === types.HIGHLIGHT;
  const isPenNear = () => pens.size > 0 || performance.now() - hoverTime < HOVER_MILLIS;
  const isEraserButton = event => Boolean(event.buttons & (2 | 32)) ||
    event.button === 2 || event.button === 5;

  function seePen() {
    if (!hasSeenPen) {
      hasSeenPen = true;
      onPen();
    }
  }

  const circle = document.createElement('div');
  circle.id = 'eraserCircle';
  circle.hidden = true;
  document.body.append(circle);

  function showCircle(x, y, radius) {
    circle.hidden = false;
    circle.style.width = circle.style.height = `${2 * radius}px`;
    circle.style.left = `${x - radius}px`;
    circle.style.top = `${y - radius}px`;
  }

  // The strokes of a mark in the coordinates of its page, and how thick they are.
  function shapeOf(editor) {
    const type = editor.constructor._editorType;
    if (type === types.INK) {
      const data = editor.serialize(true);
      return data && { data, strokes: data.paths.points, width: data.thickness };
    }
    if (type !== types.HIGHLIGHT) {
      return null;
    }
    // A highlight only tells about itself as if it had not been saved yet.
    const id = editor.annotationElementId;
    editor.annotationElementId = null;
    let data;
    try {
      data = editor.serialize();
    } finally {
      editor.annotationElementId = id;
    }
    if (!data) {
      return null;
    }
    const boxes = [];
    const points = data.quadPoints;
    for (let start = 0; points && start + 8 <= points.length; start += 8) {
      const xs = [0, 2, 4, 6].map(index => points[start + index]);
      const ys = [1, 3, 5, 7].map(index => points[start + index]);
      boxes.push([Math.min(...xs), Math.min(...ys), Math.max(...xs), Math.max(...ys)]);
    }
    // One drawn by hand rather than over text has an outline instead.
    const outline = data.outlines?.points;
    const strokes = !boxes.length && outline ? Array.from(outline) : [];
    return { boxes, strokes, width: data.thickness || 0 };
  }

  function isNear(stroke, x, y, distance) {
    for (let index = 0; index + 1 < stroke.length; index += 2) {
      const ax = stroke[index];
      const ay = stroke[index + 1];
      const last = index + 3 >= stroke.length;
      const dx = last ? 0 : stroke[index + 2] - ax;
      const dy = last ? 0 : stroke[index + 3] - ay;
      const length = dx * dx + dy * dy;
      const t = length ? Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / length)) : 0;
      if (Math.hypot(x - ax - t * dx, y - ay - t * dy) <= distance) {
        return true;
      }
    }
    return false;
  }

  function pageAt(x, y) {
    for (const element of document.elementsFromPoint(x, y)) {
      const page = element.closest?.('.page');
      if (page) {
        return viewer.getPageView(Number(page.dataset.pageNumber) - 1);
      }
    }
    return null;
  }

  async function eraseAt(current, x, y, radius) {
    const page = pageAt(x, y);
    const manager = getManager();
    if (!page || !manager) {
      return;
    }
    const rectangle = (page.div.querySelector('.canvasWrapper') || page.div)
      .getBoundingClientRect();
    const [pageX, pageY] = page.viewport.convertToPdfPoint(x - rectangle.left, y - rectangle.top);
    const distance = radius / page.viewport.scale;
    for (const editor of Array.from(manager.getEditors(page.id - 1))) {
      let shape = current.shapes.get(editor);
      if (shape === undefined) {
        shape = shapeOf(editor);
        current.shapes.set(editor, shape);
      }
      if (!shape) {
        continue;
      }
      const reach = distance + shape.width / 2;
      let replacement = null;
      if (shape.boxes) {
        const isHit = shape.boxes.some(([left, bottom, right, top]) =>
          pageX >= left - distance && pageX <= right + distance &&
          pageY >= bottom - distance && pageY <= top + distance) ||
          shape.strokes.some(stroke => isNear(stroke, pageX, pageY, reach));
        if (!isHit) {
          continue;
        }
      } else {
        const kept = [];
        shape.strokes.forEach((stroke, index) => {
          if (!isNear(stroke, pageX, pageY, reach)) {
            kept.push(index);
          }
        });
        if (kept.length === shape.strokes.length) {
          continue;
        }
        if (kept.length) {
          // The mark is made again without the strokes that were touched.
          const { lines, points } = shape.data.paths;
          const data = {
            ...shape.data,
            isCopy: false,
            paths: {
              lines: kept.map(index => lines[index]),
              points: kept.map(index => points[index])
            }
          };
          replacement = await editor.parent?.deserialize(data);
          if (!replacement) {
            continue;
          }
        }
      }
      editor.remove();
      if (!current.added.delete(editor)) {
        current.removed.add(editor);
      }
      if (replacement) {
        manager.rebuild(replacement);
        current.added.add(replacement);
      }
    }
  }

  function erase(current, x, y) {
    const [lastX, lastY] = current.last;
    current.last = [x, y];
    showCircle(x, y, current.radius);
    const steps = Math.max(1, Math.ceil(Math.hypot(x - lastX, y - lastY) / current.radius));
    for (let step = 1; step <= steps; step++) {
      const stepX = lastX + (x - lastX) * step / steps;
      const stepY = lastY + (y - lastY) * step / steps;
      current.work = current.work
        .then(() => eraseAt(current, stepX, stepY, current.radius))
        .catch(error => console.warn(String(error)));
    }
  }

  let finished = Promise.resolve();

  function begin(event) {
    const manager = getManager();
    if (!manager) {
      return;
    }
    // Strokes just drawn become a mark first.
    manager.unselectAll();
    manager.unselectAll();
    gesture = {
      id: event.pointerId,
      type: event.pointerType,
      radius: event.pointerType === 'touch' ? FINGER_RADIUS : PEN_RADIUS,
      last: [event.clientX, event.clientY],
      shapes: new Map(),
      removed: new Set(),
      added: new Set(),
      work: finished
    };
    erase(gesture, event.clientX, event.clientY);
  }

  function end() {
    const current = gesture;
    if (!current) {
      return;
    }
    gesture = null;
    circle.hidden = true;
    finished = current.work.then(() => {
      const removed = Array.from(current.removed);
      const added = Array.from(current.added);
      const manager = getManager();
      if (!manager || (!removed.length && !added.length)) {
        return;
      }
      // Everything that was erased in one movement comes back with one undo.
      manager.addCommands({
        cmd: () => {
          removed.forEach(editor => editor.remove());
          added.forEach(editor => manager.rebuild(editor));
        },
        undo: () => {
          added.forEach(editor => editor.remove());
          removed.forEach(editor => manager.rebuild(editor));
        },
        mustExec: false
      });
      onChanged();
    });
  }

  function consume(event) {
    event.preventDefault();
    event.stopImmediatePropagation();
  }

  // These come before everything of PDF.js, which is added later or further inside.
  addEventListener('pointerdown', event => {
    const isPen = event.pointerType === 'pen';
    if (isPen) {
      pens.add(event.pointerId);
      seePen();
      onPenDown();
    }
    if (!isDrawing() || !container.contains(event.target)) {
      return;
    }
    if (event.pointerType === 'touch') {
      if (gesture?.type === 'touch') {
        // A second finger: the pages are being zoomed.
        end();
      }
      if (!fingerDraws || isPenNear()) {
        // Left to the web view, which moves the pages.
        event.stopImmediatePropagation();
        return;
      }
    }
    if (!gesture && (isEraser || (isPen && isEraserButton(event)))) {
      begin(event);
      consume(event);
      return;
    }
    if (viewer.annotationEditorMode === types.INK && drawingType !== event.pointerType) {
      // Without this PDF.js ignores a pen once a finger has drawn, and the other way round.
      if (drawingType) {
        getManager()?.unselectAll();
        getManager()?.forgetPointerType();
      }
      drawingType = event.pointerType;
    }
  }, true);

  addEventListener('pointermove', event => {
    if (event.pointerType === 'pen') {
      hoverTime = performance.now();
      seePen();
    }
    if (gesture && event.pointerId === gesture.id) {
      consume(event);
      erase(gesture, event.clientX, event.clientY);
    }
  }, true);

  const release = event => {
    pens.delete(event.pointerId);
    if (gesture && event.pointerId === gesture.id) {
      end();
    }
  };
  addEventListener('pointerup', release, true);
  addEventListener('pointercancel', release, true);

  // Keeps the web view from moving the pages under the pen, under a resting hand and under a
  // finger that erases.
  const keepStill = event => {
    // The highlighter lets text be selected with a long press, which a prevented start would stop.
    const isPenDrawing = isPenNear() && (viewer.annotationEditorMode === types.INK ||
      (viewer.annotationEditorMode === types.HIGHLIGHT && event.type === 'touchmove'));
    if (event.cancelable && (gesture || isPenDrawing) && container.contains(event.target)) {
      event.preventDefault();
    }
  };
  addEventListener('touchstart', keepStill, { capture: true, passive: false });
  addEventListener('touchmove', keepStill, { capture: true, passive: false });

  addEventListener('contextmenu', event => {
    if (isDrawing()) {
      event.preventDefault();
    }
  }, true);

  return {
    setFingerDraws(value) {
      fingerDraws = value;
      document.body.classList.toggle('penOnly', !value);
    },
    setEraser(value) {
      isEraser = value;
      if (!value) {
        end();
      }
    },
    get isEraser() {
      return isEraser;
    },
    // Whether two touches may be taken for zooming.
    mayZoom: () => !isPenNear(),
    // Resolves once erasing has been done.
    settle: () => finished
  };
}
