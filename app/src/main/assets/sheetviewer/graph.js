// A line graph of the columns of a sheet: for the values of a sensor or the current of a
// measurement kept in a CSV file. It is drawn on a canvas; one finger moves it, two zoom it, a
// tap puts a mark, and two marks make a range whose average and peaks are shown.

import {
  ABSOLUTE, analyze, isRising, lowerBound, niceTicks, series, statistics, thin, timeText,
  timeTicks
} from './graphdata.js';

const COLORS = ['#0072B2', '#D55E00', '#009E73', '#CC79A7', '#B58100', '#56B4E9'];
const MAX_SERIES = COLORS.length;

const TEXTS = {
  ko: {
    title: '그래프', close: '닫기', x: 'X축', row: '행 번호', all: '전체', normal: '정규화',
    zero: '구간 평균을 0으로', unzero: '0점 해제', none: '그래프로 그릴 숫자 열이 없습니다.',
    range: '구간', min: '최소', max: '최대', mean: '평균', points: '점', help:
      '한 손가락: 이동 · 두 손가락: 확대 · 터치: 표시(두 곳이면 구간)', value: '값', limit:
      '선은 최대 6개까지 그립니다.'
  },
  en: {
    title: 'Graph', close: 'Close', x: 'X axis', row: 'Row number', all: 'All', normal: 'Normalize',
    zero: 'Set range mean to 0', unzero: 'Clear zero', none: 'No numeric column to draw.',
    range: 'Range', min: 'Min', max: 'Max', mean: 'Mean', points: 'pts', help:
      'One finger: move · two fingers: zoom · tap: mark (two marks make a range)', value: 'Value',
    limit: 'Up to 6 lines are drawn.'
  }
};

let root = null;
let snapshotter = null;

function texts() {
  const language = new URLSearchParams(location.search).get('lang') || navigator.language || '';
  return language.startsWith('ko') ? TEXTS.ko : TEXTS.en;
}

function element(name, className, text) {
  const result = document.createElement(name);
  if (className) {
    result.className = className;
  }
  if (text !== undefined) {
    result.textContent = text;
  }
  return result;
}

function number(value) {
  if (!Number.isFinite(value)) {
    return '-';
  }
  if (Math.abs(value) < 1e-12) {
    return '0';
  }
  const text = Math.abs(value) >= 1e6 || (value !== 0 && Math.abs(value) < 1e-3)
    ? value.toExponential(3) : String(Number(value.toPrecision(6)));
  return text;
}

export function closeGraph() {
  if (root) {
    root.remove();
    root = null;
    snapshotter = null;
    window.Native?.onGraph?.(false);
  }
}

/** The graph as shown now: { image (data URL), lines (text lines) }, or null when it is closed. */
export function graphSnapshot() {
  return snapshotter ? snapshotter() : null;
}

export function isGraphOpen() {
  return root !== null;
}

/** Opens the graph of a sheet ({ rows, rowCount, columnCount }). */
export function openGraph(sheet) {
  closeGraph();
  const t = texts();
  const { first, columns } = analyze(sheet.rows, sheet.rowCount, sheet.columnCount);
  const timeColumns = columns.filter(column => column.isTime);
  const numberColumns = columns.filter(column => column.isNumber && !column.isTime);

  root = element('div');
  root.id = 'graph';
  window.Native?.onGraph?.(true);
  const bar = element('div', 'g-bar');
  const closeButton = element('button', 'g-close', t.close);
  closeButton.addEventListener('click', closeGraph);
  bar.append(closeButton, element('b', 'g-title', t.title));
  root.append(bar);
  if (!numberColumns.length) {
    root.append(element('div', 'g-empty', t.none));
    document.body.append(root);
    return;
  }

  // The choices.
  let xColumn = timeColumns.length ? timeColumns[0].index : -1;
  const selected = new Set();
  const firstChoice = numberColumns.find(column => column.index !== xColumn);
  if (firstChoice) {
    selected.add(firstChoice.index);
  }
  let isNormal = false;
  const offsets = new Map();
  let marks = [];
  let view = null;
  let data = new Map();
  let extent = [0, 1];
  let hasDate = false;

  const picker = element('select', 'g-x');
  const choices = [{ index: -1, name: t.row }, ...timeColumns,
    ...numberColumns.filter(column => !column.isTime)];
  for (const choice of choices) {
    const option = element('option', '', choice.name);
    option.value = String(choice.index);
    picker.append(option);
  }
  picker.value = String(xColumn);
  const xLabel = element('label', 'g-xlabel', t.x + ' ');
  xLabel.append(picker);
  const chips = element('div', 'g-chips');
  const buttons = element('div', 'g-buttons');
  const allButton = element('button', '', t.all);
  const normalButton = element('button', '', t.normal);
  const zeroButton = element('button', '', t.zero);
  buttons.append(allButton, normalButton, zeroButton);
  const canvas = element('canvas', 'g-canvas');
  const info = element('div', 'g-info');
  root.append(xLabel, chips, buttons, canvas, info);
  document.body.append(root);

  const context = canvas.getContext('2d');
  const MARGIN = { left: 70, right: 12, top: 10, bottom: 36 };

  function load() {
    data = new Map();
    let low = Infinity;
    let high = -Infinity;
    const isTime = xColumn >= 0 && columns[xColumn].isTime;
    for (const index of selected) {
      const points = series(sheet.rows, first, sheet.rowCount, xColumn, index, isTime);
      if (!points.n) {
        continue;
      }
      points.isOrdered = isRising(points.xs, points.n);
      data.set(index, points);
      for (let i = 0; i < points.n; i++) {
        low = Math.min(low, points.xs[i]);
        high = Math.max(high, points.xs[i]);
      }
    }
    if (!(high > low)) {
      low = Number.isFinite(low) ? low : 0;
      high = low + 1;
    }
    extent = [low, high];
    hasDate = isTime && low >= ABSOLUTE;
  }

  function clampView() {
    const whole = extent[1] - extent[0];
    const minimum = whole / 1e6;
    let [from, to] = view;
    if (to - from < minimum) {
      const middle = (from + to) / 2;
      from = middle - minimum / 2;
      to = middle + minimum / 2;
    }
    if (to - from > whole) {
      from = extent[0];
      to = extent[1];
    }
    if (from < extent[0]) {
      to += extent[0] - from;
      from = extent[0];
    }
    if (to > extent[1]) {
      from -= to - extent[1];
      to = extent[1];
    }
    view = [Math.max(from, extent[0]), Math.min(to, extent[1])];
  }

  const colorOf = index => COLORS[[...selected].indexOf(index) % MAX_SERIES];
  const rangeOf = (points, from, to) => {
    if (!points.isOrdered) {
      return [0, points.n];
    }
    return [lowerBound(points.xs, points.n, from), lowerBound(points.xs, points.n, to + 1e-12)];
  };

  function draw() {
    const ratio = window.devicePixelRatio || 1;
    const width = canvas.clientWidth;
    const height = canvas.clientHeight;
    if (!width || !height) {
      return;
    }
    canvas.width = Math.round(width * ratio);
    canvas.height = Math.round(height * ratio);
    context.setTransform(ratio, 0, 0, ratio, 0, 0);
    context.clearRect(0, 0, width, height);
    context.font = '15px sans-serif';
    const plot = {
      left: MARGIN.left, top: MARGIN.top, width: width - MARGIN.left - MARGIN.right,
      height: height - MARGIN.top - MARGIN.bottom
    };
    // The height range, from what is in view.
    let low = Infinity;
    let high = -Infinity;
    const ranges = new Map();
    for (const [index, points] of data) {
      const [from, to] = rangeOf(points, view[0], view[1]);
      ranges.set(index, [from, to]);
      const offset = offsets.get(index) ?? 0;
      const found = statistics(points.ys, from, to, offset);
      if (found) {
        if (isNormal) {
          continue;
        }
        low = Math.min(low, found.min);
        high = Math.max(high, found.max);
      }
    }
    if (isNormal) {
      low = 0;
      high = 1;
    } else if (!(high >= low)) {
      low = 0;
      high = 1;
    }
    if (high === low) {
      high = low + 1;
      low -= 1;
    }
    const pad = (high - low) * 0.06;
    const yLow = isNormal ? -0.03 : low - pad;
    const yHigh = isNormal ? 1.03 : high + pad;
    const px = x => plot.left + (x - view[0]) / (view[1] - view[0]) * plot.width;
    const py = y => plot.top + (1 - (y - yLow) / (yHigh - yLow)) * plot.height;
    graph.px = px;
    graph.plot = plot;

    // The grid and the numbers by it.
    context.strokeStyle = '#d9d4ca';
    context.fillStyle = '#4d463c';
    context.lineWidth = 1;
    context.textBaseline = 'middle';
    context.textAlign = 'right';
    if (!isNormal) {
      for (const tick of niceTicks(yLow, yHigh, Math.max(2, Math.floor(plot.height / 56)))) {
        const y = Math.round(py(tick)) + 0.5;
        context.beginPath();
        context.moveTo(plot.left, y);
        context.lineTo(plot.left + plot.width, y);
        context.stroke();
        context.fillText(number(tick), plot.left - 6, y);
      }
    }
    context.textAlign = 'center';
    context.textBaseline = 'top';
    const isTime = xColumn >= 0 && columns[xColumn].isTime;
    let ticks;
    let step = 0;
    const wanted = Math.max(2, Math.floor(plot.width / 96));
    if (isTime) {
      const made = timeTicks(view[0], view[1], wanted);
      ticks = made.ticks;
      step = made.step;
    } else {
      ticks = niceTicks(view[0], view[1], wanted);
    }
    for (const tick of ticks) {
      const x = Math.round(px(tick)) + 0.5;
      context.beginPath();
      context.moveTo(x, plot.top);
      context.lineTo(x, plot.top + plot.height);
      context.stroke();
      context.fillText(isTime ? timeText(tick, step, hasDate) : number(tick), x,
        plot.top + plot.height + 6);
    }
    context.strokeStyle = '#8a7c62';
    context.strokeRect(plot.left + 0.5, plot.top + 0.5, plot.width, plot.height);

    // The lines.
    context.save();
    context.beginPath();
    context.rect(plot.left, plot.top, plot.width, plot.height);
    context.clip();
    context.lineJoin = 'round';
    context.lineWidth = 2;
    for (const [index, points] of data) {
      const [from, to] = ranges.get(index);
      const offset = offsets.get(index) ?? 0;
      const found = statistics(points.ys, from, to, offset);
      if (!found) {
        continue;
      }
      const scale = isNormal && found.max > found.min ? 1 / (found.max - found.min) : 1;
      const shift = isNormal ? found.min : 0;
      const value = i => (points.ys[i] - offset - shift) * scale;
      // Points just outside are drawn too, so that the line reaches the edge.
      const start = Math.max(0, from - 1);
      const end = Math.min(points.n, to + 1);
      const drawn = thin(points.ys, start, end, Math.max(1, Math.floor(plot.width)));
      context.strokeStyle = colorOf(index);
      context.fillStyle = colorOf(index);
      context.beginPath();
      drawn.forEach((i, position) => {
        const x = px(points.xs[i]);
        const y = py(value(i));
        if (position === 0) {
          context.moveTo(x, y);
        } else {
          context.lineTo(x, y);
        }
      });
      context.stroke();
      if (drawn.length < plot.width / 6) {
        for (const i of drawn) {
          context.beginPath();
          context.arc(px(points.xs[i]), py(value(i)), 3, 0, Math.PI * 2);
          context.fill();
        }
      }
    }
    // The marks.
    context.strokeStyle = '#222';
    context.setLineDash([6, 4]);
    for (const mark of marks) {
      const x = Math.round(px(mark)) + 0.5;
      context.beginPath();
      context.moveTo(x, plot.top);
      context.lineTo(x, plot.top + plot.height);
      context.stroke();
    }
    context.setLineDash([]);
    if (marks.length === 2) {
      context.fillStyle = 'rgba(10, 99, 201, 0.10)';
      const a = px(marks[0]);
      context.fillRect(a, plot.top, px(marks[1]) - a, plot.height);
    }
    context.restore();
    showInfo(ranges, isTime, step);
  }

  function labelOf(x, isTime) {
    if (!isTime) {
      return number(x);
    }
    return timeText(x, x % 1000 ? 1 : 1000, hasDate);
  }

  function showInfo(ranges, isTime) {
    info.replaceChildren();
    const sorted = [...marks].sort((a, b) => a - b);
    const heading = element('div', 'g-range');
    if (sorted.length === 2) {
      heading.textContent = `${t.range}: ${labelOf(sorted[0], isTime)} ~ ${labelOf(sorted[1], isTime)}`;
    } else if (sorted.length === 1) {
      heading.textContent = `${t.x}: ${labelOf(sorted[0], isTime)}`;
    } else {
      heading.textContent = t.help;
    }
    info.append(heading);
    for (const [index, points] of data) {
      const offset = offsets.get(index) ?? 0;
      let from;
      let to;
      if (sorted.length === 2 && points.isOrdered) {
        [from, to] = rangeOf(points, sorted[0], sorted[1]);
      } else if (sorted.length === 1 && points.isOrdered) {
        // The point nearest to the mark.
        let near = Math.min(points.n - 1, lowerBound(points.xs, points.n, sorted[0]));
        if (near > 0 && sorted[0] - points.xs[near - 1] < points.xs[near] - sorted[0]) {
          near--;
        }
        from = near;
        to = near + 1;
      } else {
        [from, to] = ranges.get(index);
      }
      const found = statistics(points.ys, from, to, offset);
      const line = element('div', 'g-line');
      const swatch = element('span', 'g-swatch');
      swatch.style.background = colorOf(index);
      line.append(swatch);
      const name = columns[index].name;
      line.append(found
        ? (found.count === 1
          ? `${name}: ${t.value} ${number(found.min)}`
          : `${name}: ${t.min} ${number(found.min)} · ${t.max} ${number(found.max)} · ` +
            `${t.mean} ${number(found.mean)} (${found.count}${t.points})`)
        : name);
      info.append(line);
    }
  }

  function rebuildChips() {
    chips.replaceChildren();
    for (const column of numberColumns) {
      if (column.index === xColumn) {
        continue;
      }
      const chip = element('button', 'g-chip', column.name);
      if (selected.has(column.index)) {
        chip.classList.add('on');
        chip.style.borderColor = colorOf(column.index);
        chip.style.background = colorOf(column.index);
      }
      chip.addEventListener('click', () => {
        if (selected.has(column.index)) {
          selected.delete(column.index);
        } else if (selected.size < MAX_SERIES) {
          selected.add(column.index);
        } else {
          info.textContent = t.limit;
          return;
        }
        refresh(true);
      });
      chips.append(chip);
    }
  }

  function refresh(keepView) {
    const old = view;
    const oldMarks = marks;
    load();
    if (keepView && old) {
      view = old;
      marks = oldMarks;
      clampView();
    } else {
      view = [...extent];
      marks = [];
    }
    rebuildChips();
    normalButton.classList.toggle('on', isNormal);
    zeroButton.textContent = offsets.size ? t.unzero : t.zero;
    zeroButton.disabled = !offsets.size && marks.length !== 2;
    draw();
  }

  picker.addEventListener('change', () => {
    xColumn = Number(picker.value);
    selected.delete(xColumn);
    offsets.clear();
    refresh(false);
  });
  allButton.addEventListener('click', () => {
    view = [...extent];
    draw();
  });
  normalButton.addEventListener('click', () => {
    isNormal = !isNormal;
    normalButton.classList.toggle('on', isNormal);
    draw();
  });
  zeroButton.addEventListener('click', () => {
    if (offsets.size) {
      offsets.clear();
    } else if (marks.length === 2) {
      const sorted = [...marks].sort((a, b) => a - b);
      for (const [index, points] of data) {
        const [from, to] = rangeOf(points, sorted[0], sorted[1]);
        const found = statistics(points.ys, from, to);
        if (found) {
          offsets.set(index, found.mean);
        }
      }
    }
    zeroButton.textContent = offsets.size ? t.unzero : t.zero;
    zeroButton.disabled = !offsets.size && marks.length !== 2;
    draw();
  });

  // Fingers.
  const graph = { px: null, plot: null };
  const fingers = new Map();
  let moved = 0;
  let pinch = null;
  const xAt = clientX => {
    const box = canvas.getBoundingClientRect();
    return view[0] + (clientX - box.left - graph.plot.left) / graph.plot.width *
      (view[1] - view[0]);
  };
  canvas.addEventListener('pointerdown', event => {
    canvas.setPointerCapture(event.pointerId);
    fingers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    moved = 0;
    pinch = null;
  });
  canvas.addEventListener('pointermove', event => {
    const finger = fingers.get(event.pointerId);
    if (!finger || !graph.plot) {
      return;
    }
    if (fingers.size === 1) {
      const delta = event.clientX - finger.x;
      moved += Math.abs(delta) + Math.abs(event.clientY - finger.y);
      const shift = delta / graph.plot.width * (view[1] - view[0]);
      view = [view[0] - shift, view[1] - shift];
      finger.x = event.clientX;
      finger.y = event.clientY;
      clampView();
      draw();
    } else if (fingers.size === 2) {
      finger.x = event.clientX;
      finger.y = event.clientY;
      const [a, b] = [...fingers.values()];
      const distance = Math.max(10, Math.abs(a.x - b.x));
      const center = xAt((a.x + b.x) / 2);
      moved += 100;
      if (pinch) {
        const factor = pinch.distance / distance;
        view = [center - (center - view[0]) * factor, center + (view[1] - center) * factor];
        clampView();
        draw();
      }
      pinch = { distance };
    }
  });
  const lift = event => {
    const wasTap = fingers.size === 1 && moved < 8 && event.type === 'pointerup';
    fingers.delete(event.pointerId);
    pinch = null;
    if (wasTap && graph.plot) {
      const x = xAt(event.clientX);
      marks = marks.length >= 2 ? [x] : [...marks, x];
      zeroButton.disabled = !offsets.size && marks.length !== 2;
      draw();
    }
  };
  canvas.addEventListener('pointerup', lift);
  canvas.addEventListener('pointercancel', lift);
  canvas.addEventListener('wheel', event => {
    event.preventDefault();
    if (!graph.plot) {
      return;
    }
    const center = xAt(event.clientX);
    const factor = event.deltaY > 0 ? 1.25 : 0.8;
    view = [center - (center - view[0]) * factor, center + (view[1] - center) * factor];
    clampView();
    draw();
  }, { passive: false });
  window.addEventListener('resize', () => root && draw());

  snapshotter = () => {
    if (!canvas.width || !canvas.height) {
      return null;
    }
    // White behind the lines, so the print does not depend on the screen colours.
    const flat = document.createElement('canvas');
    flat.width = canvas.width;
    flat.height = canvas.height;
    const flatContext = flat.getContext('2d');
    flatContext.fillStyle = '#fff';
    flatContext.fillRect(0, 0, flat.width, flat.height);
    flatContext.drawImage(canvas, 0, 0);
    const lines = [{ text: `${t.x}: ${picker.options[picker.selectedIndex]?.textContent ?? ''}` }];
    for (const line of info.children) {
      if (line.textContent !== t.help) {
        lines.push({ text: line.textContent, color: line.querySelector('.g-swatch')?.style.background });
      }
    }
    return { image: flat.toDataURL('image/png'), lines, ratio: canvas.width / canvas.height };
  };

  refresh(false);
  // The size of the canvas is known once it is in the page.
  requestAnimationFrame(draw);
}
