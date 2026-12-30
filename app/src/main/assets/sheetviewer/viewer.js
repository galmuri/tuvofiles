// Shows the sheets of a workbook as a grid that only holds the cells on screen.

import { SheetError, columnName, readFile } from './read.js';
import { closeGraph, graphSnapshot, isGraphOpen, openGraph } from './graph.js';

const parameters = new URLSearchParams(location.search);
const grid = document.getElementById('grid');
const info = document.getElementById('info');
const tabs = document.getElementById('tabs');

const MAX_MATCHES = 5000;
const MIN_ZOOM = 0.5;
const MAX_ZOOM = 3;
// How much beyond the screen is made ready.
const AROUND = 300;

let bytes;
let book;
let sheetIndex = 0;
let zoom = clampZoom(Number(parameters.get('zoom')) || 1.2);
// What the one who looks wants held; null leaves it to the file.
let wantsRow = null;
let wantsColumn = null;
let isShowingHidden = false;
// The picked cell as { row, column }.
let picked = null;
let search = null;
// Where each sheet was looked at.
const places = new Map();

function clampZoom(value) {
  return Math.min(Math.max(value, MIN_ZOOM), MAX_ZOOM);
}

const sheet = () => book.sheets[sheetIndex];

// Where rows and columns begin, at the present size of things.
let layout = null;

const measure = document.createElement('canvas').getContext('2d');

function fontOf(style) {
  const size = (style?.size || 11) * 4 / 3 * zoom;
  return {
    size,
    css: `${style?.italic ? 'italic ' : ''}${style?.bold ? 'bold ' : ''}${size}px sans-serif`
  };
}

function textWidth(text, style) {
  measure.font = fontOf(style).css;
  return measure.measureText(text).width;
}

// Widths of the columns of a CSV file, from what stands in the first rows and from the longest
// text further down.
function fitColumns(value) {
  const widths = new Map();
  measure.font = `${44 / 3}px sans-serif`;
  const consider = (cell, column) => {
    const longest = cell.text.slice(0, 200).split('\n')
      .reduce((most, line) => Math.max(most, measure.measureText(line).width), 0);
    widths.set(column, Math.max(widths.get(column) ?? 40, Math.min(Math.ceil(longest) + 10, 320)));
  };
  const longest = [];
  value.rows.forEach((cells, row) => {
    cells.forEach((cell, column) => {
      if (row < 500) {
        consider(cell, column);
      } else if (cell.text.length > (longest[column]?.text.length ?? 0)) {
        longest[column] = cell;
      }
    });
  });
  longest.forEach(consider);
  value.widths = widths;
}

const isWrapped = (cell, style) =>
  cell && (style?.wrap || (book.kind === 'csv' && cell.text.includes('\n')));

function linesOf(cell, style, width) {
  let lines = 0;
  for (const line of cell.text.split('\n')) {
    lines += Math.max(1, Math.ceil(textWidth(line, style) / Math.max(width - 7, 4)));
  }
  return lines;
}

function lay() {
  const value = sheet();
  const mergeStarts = new Map();
  const covered = new Map();
  for (const merge of value.merges) {
    merge.bottom = Math.min(merge.bottom, merge.top + 100000);
    merge.right = Math.min(merge.right, merge.left + 1000);
    mergeStarts.set(`${merge.top} ${merge.left}`, merge);
    for (let row = merge.top; row <= Math.min(merge.bottom, merge.top + 2000); row++) {
      let set = covered.get(row);
      if (!set) {
        covered.set(row, set = new Map());
      }
      for (let column = merge.left; column <= merge.right; column++) {
        set.set(column, merge);
      }
    }
  }
  // A few empty rows and columns beyond the last, as a sheet doesn't stop at its text.
  const rowCount = Math.max(value.rowCount + (book.kind === 'csv' ? 0 : 3), 1);
  const columnCount = Math.max(value.columnCount + (book.kind === 'csv' ? 0 : 2), 1);
  const x = new Float64Array(columnCount + 1);
  for (let column = 0; column < columnCount; column++) {
    const isHidden = !isShowingHidden && value.hiddenColumns.has(column);
    const width = isHidden ? 0 : (value.widths.get(column) || value.defaultWidth);
    x[column + 1] = x[column] + Math.round(width * zoom);
  }
  const y = new Float64Array(rowCount + 1);
  const usual = Math.max(value.defaultHeight, 20);
  for (let row = 0; row < rowCount; row++) {
    let height = value.heights.get(row);
    if (!isShowingHidden && value.hiddenRows.has(row)) {
      height = 0;
    } else if (height !== undefined) {
      height = Math.round(height * zoom);
    } else {
      height = Math.round(usual * zoom);
      value.rows[row]?.forEach((cell, column) => {
        const style = value.styles[cell.style];
        if (isWrapped(cell, style) && !covered.get(row)?.has(column) && x[column + 1] > x[column]) {
          const lines = Math.min(linesOf(cell, style, x[column + 1] - x[column]), 15);
          if (lines > 1) {
            height = Math.max(height, Math.ceil(lines * fontOf(style).size * 1.25 + 3));
          }
        }
      });
    }
    y[row + 1] = y[row] + height;
  }
  const headFont = Math.round(13 * zoom);
  const headHeight = Math.round(22 * zoom);
  const headWidth = Math.round((String(rowCount).length * 8 + 16) * zoom);
  let frozenRows = value.frozenRows;
  let frozenColumns = value.frozenColumns;
  if (wantsRow !== null) {
    frozenRows = wantsRow ? Math.max(frozenRows, 1) : 0;
  }
  if (wantsColumn !== null) {
    frozenColumns = wantsColumn ? Math.max(frozenColumns, 1) : 0;
  }
  frozenRows = Math.min(frozenRows, rowCount);
  frozenColumns = Math.min(frozenColumns, columnCount);
  // What is held must leave room for the rest.
  const view = { width: grid.clientWidth, height: grid.clientHeight };
  while (frozenRows && headHeight + y[frozenRows] > view.height * 0.6) {
    frozenRows--;
  }
  while (frozenColumns && headWidth + x[frozenColumns] > view.width * 0.7) {
    frozenColumns--;
  }
  layout = {
    x, y, rowCount, columnCount, headWidth, headHeight, headFont, frozenRows, frozenColumns,
    covered, mergeStarts
  };
}

// The index of the row or column that holds a position.
function indexAt(starts, position) {
  let low = 0;
  let high = starts.length - 2;
  while (low < high) {
    const middle = (low + high + 1) >> 1;
    if (starts[middle] <= position) {
      low = middle;
    } else {
      high = middle - 1;
    }
  }
  return low;
}

let content;
let panes;
let drawn = null;

function element(name, className, left, top, width, height) {
  const result = document.createElement(name);
  if (className) {
    result.className = className;
  }
  Object.assign(result.style, {
    left: `${left}px`, top: `${top}px`, width: `${width}px`, height: `${height}px`
  });
  return result;
}

function build() {
  lay();
  const { x, y, headWidth, headHeight, frozenRows, frozenColumns } = layout;
  content = document.createElement('div');
  content.id = 'content';
  content.style.width = `${headWidth + x[x.length - 1]}px`;
  content.style.height = `${headHeight + y[y.length - 1]}px`;
  panes = {};
  // The parts that stay come first, so that they stay from the very top.
  for (const name of ['corner', 'top', 'left']) {
    const holder = document.createElement('div');
    holder.id = name;
    holder.className = 'fixed';
    if (name === 'left') {
      holder.style.height = content.style.height;
    }
    const back = element('div', 'back', 0, name === 'left' ? headHeight + y[frozenRows] : 0,
      name === 'top' ? headWidth + x[x.length - 1] : headWidth + x[frozenColumns],
      name === 'left' ? y[y.length - 1] - y[frozenRows] : headHeight + y[frozenRows]);
    const pane = document.createElement('div');
    pane.className = 'pane';
    holder.append(back, pane);
    panes[name] = pane;
    content.append(holder);
  }
  panes.body = document.createElement('div');
  panes.body.className = 'pane';
  content.append(panes.body);
  grid.replaceChildren(content);
  drawn = null;
}

function cellElement(row, column, left, top, width, height) {
  const value = sheet();
  const cell = value.rows[row]?.[column];
  const style = cell ? value.styles[cell.style] : null;
  const wraps = isWrapped(cell, style);
  const result = element('div', 'c', left, top, width, height);
  result.dataset.row = row;
  result.dataset.column = column;
  const font = fontOf(style);
  result.style.font = font.css;
  result.style.lineHeight = '1.25';
  if (!cell) {
    return result;
  }
  const span = document.createElement('span');
  span.textContent = cell.text.length > 2000 ? cell.text.slice(0, 2000) + '…' : cell.text;
  result.append(span);
  if (wraps) {
    result.classList.add('wrap');
  } else {
    result.classList.add('cut');
  }
  let align = style?.horizontal;
  if (!align || align === 'general') {
    align = cell.kind === 'number' ? 'right' : cell.kind === 'other' ? 'center' : 'left';
  }
  span.style.textAlign = align === 'centerContinuous' || align === 'distributed' ? 'center'
    : align === 'fill' ? 'left' : align;
  // Numbers that don't fit would say something else if their end were cut off. They are made a
  // little smaller, or else not shown at all.
  if (cell.kind === 'number' && !wraps) {
    const ratio = (width - 7) / textWidth(cell.text, style);
    if (ratio < 0.7) {
      span.textContent = '#'.repeat(Math.max(1, Math.floor((width - 8) / textWidth('#', style))));
    } else if (ratio < 1) {
      span.style.fontSize = `${font.size * ratio}px`;
    }
  }
  const vertical = style?.vertical;
  result.style.justifyContent =
    vertical === 'top' ? 'flex-start' : vertical === 'center' ? 'center' : 'flex-end';
  if (style?.indent) {
    span.style.paddingLeft = `${style.indent * 9 * zoom}px`;
  }
  const color = cell.color ?? style?.color;
  if (color && !(color === '#ffffff' && !style?.fill)) {
    result.style.color = color;
  }
  if (style?.fill) {
    result.style.backgroundColor = style.fill;
  }
  const lines = [style?.underline && 'underline', style?.strike && 'line-through'].filter(Boolean);
  if (lines.length) {
    span.style.textDecoration = lines.join(' ');
  }
  const border = style?.border;
  if (border) {
    for (const side of ['left', 'right', 'top', 'bottom']) {
      if (border[side]) {
        const name = 'border' + side[0].toUpperCase() + side.slice(1);
        result.style[name] = `${border[side]}px solid #333`;
      }
    }
  }
  return result;
}

// Text that is too long for its cell runs on over empty ones, as in Excel.
function spillWidth(row, column, width) {
  const value = sheet();
  const cell = value.rows[row]?.[column];
  if (!cell || cell.kind !== 'text' || book.kind === 'csv') {
    return [width, column];
  }
  const style = value.styles[cell.style];
  const align = style?.horizontal;
  if (style?.wrap || (align && align !== 'general' && align !== 'left')) {
    return [width, column];
  }
  const needed = textWidth(cell.text.slice(0, 300), style) + 8;
  const { x, columnCount, frozenColumns, covered } = layout;
  let last = column;
  // Over the edge of what is held only while the sheet hasn't been moved sideways.
  while (width < needed && last + 1 < columnCount &&
      (last + 1 !== frozenColumns || grid.scrollLeft < 1) &&
      !value.rows[row][last + 1]?.text && !covered.get(row)?.has(last + 1)) {
    last++;
    width += x[last + 1] - x[last];
  }
  return [width, last];
}

function range(starts, from, to, first) {
  const list = [];
  const count = starts.length - 1;
  if (first >= count) {
    return list;
  }
  for (let index = Math.max(first, indexAt(starts, from)); index < count && starts[index] < to;
    index++) {
    if (starts[index + 1] > starts[index]) {
      list.push(index);
    }
  }
  return list;
}

function draw(isForced) {
  if (!layout) {
    return;
  }
  const { x, y, headWidth, headHeight, frozenRows, frozenColumns, covered, mergeStarts } = layout;
  const left = grid.scrollLeft;
  const top = grid.scrollTop;
  const right = left + grid.clientWidth;
  const bottom = top + grid.clientHeight;
  const isAtStart = left < 1;
  if (!isForced && drawn && isAtStart === drawn.isAtStart && left >= drawn.left && right <= drawn.right && top >= drawn.top &&
      bottom <= drawn.bottom) {
    return;
  }
  drawn = {
    isAtStart,
    left: left ? left - AROUND / 2 : -1e9, right: right + AROUND / 2,
    top: top ? top - AROUND / 2 : -1e9, bottom: bottom + AROUND / 2
  };
  const rows = range(y, Math.max(top - headHeight - AROUND, 0), bottom + AROUND, frozenRows);
  const columns =
    range(x, Math.max(left - headWidth - AROUND, 0), right + AROUND, frozenColumns);
  const heldRows = range(y, 0, y[frozenRows], 0);
  const heldColumns = range(x, 0, x[frozenColumns], 0);

  const fill = (pane, someRows, someColumns) => {
    const made = document.createDocumentFragment();
    const merges = new Set();
    for (const row of someRows) {
      const merged = covered.get(row);
      // Text from cells further left may run into what is seen.
      let from = someColumns[0];
      if (from !== undefined && !sheet().rows[row]?.[from]) {
        for (let back = from - 1; back >= Math.max(0, from - 15); back--) {
          if (sheet().rows[row]?.[back]?.text) {
            if (spillWidth(row, back, x[back + 1] - x[back])[1] >= from) {
              from = back;
            }
            break;
          }
        }
      }
      const list = from < someColumns[0] ? [from, ...someColumns] : someColumns;
      let skipTo = -1;
      for (const column of list) {
        const merge = merged?.get(column);
        if (merge) {
          merges.add(merge);
          continue;
        }
        if (column <= skipTo) {
          continue;
        }
        const [width, last] = spillWidth(row, column, x[column + 1] - x[column]);
        skipTo = last;
        const cell = cellElement(row, column, headWidth + x[column], headHeight + y[row], width,
          y[row + 1] - y[row]);
        if (column + 1 === frozenColumns) {
          cell.classList.add('edge-x');
        }
        if (row + 1 === frozenRows) {
          cell.classList.add('edge-y');
        }
        made.append(cell);
      }
    }
    for (const merge of merges) {
      const lastRow = Math.min(merge.bottom + 1, layout.rowCount);
      const lastColumn = Math.min(merge.right + 1, layout.columnCount);
      made.append(cellElement(merge.top, merge.left, headWidth + x[merge.left],
        headHeight + y[merge.top], x[lastColumn] - x[merge.left], y[lastRow] - y[merge.top]));
    }
    pane.replaceChildren(made);
  };
  fill(panes.body, rows, columns);
  fill(panes.top, heldRows, columns);
  fill(panes.left, rows, heldColumns);
  fill(panes.corner, heldRows, heldColumns);

  const head = (pane, className, text, left, top, width, height, key, number) => {
    const result = element('div', className, left, top, width, height);
    result.style.fontSize = `${layout.headFont}px`;
    result.textContent = text;
    if (key) {
      result.dataset[key] = number;
    }
    pane.append(result);
  };
  const columnHead = (pane, column) => head(pane,
    column + 1 === frozenColumns ? 'h edge-x' : 'h', columnName(column), headWidth + x[column],
    0, x[column + 1] - x[column], headHeight, 'headColumn', column);
  const rowHead = (pane, row) => head(pane, row + 1 === frozenRows ? 'h edge-y' : 'h',
    String(row + 1), 0, headHeight + y[row], headWidth, y[row + 1] - y[row], 'headRow', row);
  columns.forEach(column => columnHead(panes.top, column));
  heldColumns.forEach(column => columnHead(panes.corner, column));
  rows.forEach(row => rowHead(panes.left, row));
  heldRows.forEach(row => rowHead(panes.corner, row));
  head(panes.corner, 'h', '', 0, 0, headWidth, headHeight);
  mark();
}

// Shows which cell is picked and which hold what is searched for.
function mark() {
  const found = new Set();
  let current = '';
  if (search) {
    for (const match of search.matches) {
      if (match.sheet === sheetIndex) {
        found.add(`${match.row} ${match.column}`);
      }
    }
    const match = search.matches[search.current];
    if (match?.sheet === sheetIndex) {
      current = `${match.row} ${match.column}`;
    }
  }
  for (const cell of content.querySelectorAll('.c')) {
    const key = `${cell.dataset.row} ${cell.dataset.column}`;
    cell.classList.toggle('match', found.has(key));
    cell.classList.toggle('current', key === current);
    cell.classList.toggle('picked',
      picked !== null && key === `${picked.row} ${picked.column}`);
  }
  for (const head of content.querySelectorAll('.h')) {
    const { headRow, headColumn } = head.dataset;
    head.classList.toggle('on', picked !== null &&
      (Number(headRow ?? -1) === picked.row || Number(headColumn ?? -1) === picked.column));
  }
}

function showInfo() {
  const cell = picked && sheet().rows[picked.row]?.[picked.column];
  info.hidden = !picked;
  if (!picked) {
    return;
  }
  document.getElementById('where').textContent = columnName(picked.column) + (picked.row + 1);
  const text = cell?.text ?? '';
  document.getElementById('value').textContent =
    cell?.value !== undefined && cell.value !== text.trim() ? `${text}  (${cell.value})` : text;
  document.getElementById('formula').textContent =
    cell?.formula ? '=' + cell.formula : cell?.isCalculated ? 'fx' : '';
  document.getElementById('detail').scrollTop = 0;
}

function pick(row, column) {
  picked = row === null ? null : { row, column };
  const before = grid.clientHeight;
  showInfo();
  draw(grid.clientHeight !== before);
  mark();
}

let isAsked = false;
grid.addEventListener('scroll', () => {
  if (!isAsked) {
    isAsked = true;
    requestAnimationFrame(() => {
      isAsked = false;
      draw(false);
    });
  }
}, { passive: true });

grid.addEventListener('click', event => {
  const cell = event.target.closest?.('.c');
  if (cell) {
    pick(Number(cell.dataset.row), Number(cell.dataset.column));
  } else if (event.target.closest?.('.h')) {
    pick(null);
  }
});

document.getElementById('copy').addEventListener('click', () => {
  const cell = picked && sheet().rows[picked.row]?.[picked.column];
  Native.onCopy(cell?.text ?? '');
});

// Changes how large things are, with the point at (x, y) of the grid staying where it is.
function setZoom(value, x = grid.clientWidth / 2, y = grid.clientHeight / 2) {
  value = clampZoom(value);
  if (!layout || Math.abs(value - zoom) < 0.005) {
    return;
  }
  const across = (grid.scrollLeft + x) / zoom;
  const down = (grid.scrollTop + y) / zoom;
  zoom = value;
  build();
  grid.scrollLeft = across * zoom - x;
  grid.scrollTop = down * zoom - y;
  draw(true);
  Native.onZoom(zoom);
}

// Two fingers apart or together. While they are down, the grid is only stretched as it is, because
// cells that are taken away under a finger would take its movements with them.
let pinch = null;
const spread = touches => Math.hypot(touches[0].clientX - touches[1].clientX,
  touches[0].clientY - touches[1].clientY);
const middleOf = touches => {
  const box = grid.getBoundingClientRect();
  return {
    x: (touches[0].clientX + touches[1].clientX) / 2 - box.left,
    y: (touches[0].clientY + touches[1].clientY) / 2 - box.top
  };
};

grid.addEventListener('touchstart', event => {
  if (event.touches.length === 2 && layout) {
    const middle = middleOf(event.touches);
    pinch = { distance: Math.max(spread(event.touches), 1), next: zoom, ...middle };
    content.style.transformOrigin = `${grid.scrollLeft + middle.x}px ${grid.scrollTop + middle.y}px`;
  }
}, { passive: true });
grid.addEventListener('touchmove', event => {
  if (!pinch || event.touches.length !== 2) {
    return;
  }
  event.preventDefault();
  pinch.next = clampZoom(zoom * spread(event.touches) / pinch.distance);
  content.style.transform = `scale(${pinch.next / zoom})`;
}, { passive: false });
for (const name of ['touchend', 'touchcancel']) {
  grid.addEventListener(name, event => {
    if (pinch && event.touches.length < 2) {
      const { next, x, y } = pinch;
      pinch = null;
      content.style.transform = '';
      setZoom(next, x, y);
    }
  }, { passive: true });
}

function shownSheets() {
  return book.sheets.map((value, index) => ({ value, index }))
    .filter(({ value }) => isShowingHidden || !value.isHidden);
}

function showTabs() {
  const list = shownSheets();
  tabs.hidden = list.length < 2;
  tabs.replaceChildren(...list.map(({ value, index }) => {
    const button = document.createElement('button');
    button.textContent = value.name;
    button.className = index === sheetIndex ? 'on' : '';
    button.addEventListener('click', () => showSheet(index));
    return button;
  }));
  tabs.querySelector('.on')?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
}

function showSheet(index) {
  if (layout) {
    places.set(sheetIndex, [grid.scrollLeft / zoom, grid.scrollTop / zoom]);
  }
  sheetIndex = index;
  picked = null;
  showInfo();
  showTabs();
  build();
  const [left, top] = places.get(index) ?? [0, 0];
  grid.scrollLeft = left * zoom;
  grid.scrollTop = top * zoom;
  draw(true);
  Native.onSheet(index);
  report();
}

function report() {
  const hasHidden = book.sheets.some(value => value.isHidden || value.hiddenRows.size ||
    value.hiddenColumns.size);
  Native.onState(layout.frozenRows > 0, layout.frozenColumns > 0, hasHidden);
}

// Lays everything out again, with the same cell in the upper left corner.
function again() {
  const row = indexAt(layout.y, grid.scrollTop);
  const column = indexAt(layout.x, grid.scrollLeft);
  const top = grid.scrollTop;
  const left = grid.scrollLeft;
  build();
  grid.scrollTop = top ? layout.y[Math.min(row, layout.rowCount - 1)] : 0;
  grid.scrollLeft = left ? layout.x[Math.min(column, layout.columnCount - 1)] : 0;
  draw(true);
  report();
}

let lastSize = '';
new ResizeObserver(() => {
  if (!layout) {
    return;
  }
  const size = String(grid.clientWidth);
  // Turning the phone changes how much can be held; the bar below only changes what is seen.
  if (size !== lastSize) {
    lastSize = size;
    again();
  } else {
    draw(true);
  }
}).observe(grid);

// Searching goes through all sheets that are shown, from the present one on.
function find(query, isCaseSensitive) {
  search = null;
  if (!query || !book) {
    mark();
    return;
  }
  const fold = text => isCaseSensitive ? text : text.toLowerCase();
  const wanted = fold(query);
  const matches = [];
  const list = shownSheets();
  const start = Math.max(0, list.findIndex(item => item.index === sheetIndex));
  for (const { value, index } of [...list.slice(start), ...list.slice(0, start)]) {
    for (const key in value.rows) {
      const row = Number(key);
      if (!isShowingHidden && value.hiddenRows.has(row)) {
        continue;
      }
      for (const name in value.rows[row]) {
        const column = Number(name);
        if (matches.length < MAX_MATCHES && (isShowingHidden || !value.hiddenColumns.has(column)) &&
            fold(value.rows[row][column].text).includes(wanted)) {
          matches.push({ sheet: index, row, column });
        }
      }
    }
  }
  search = { matches, current: 0 };
  if (matches.length) {
    select(0);
  } else {
    mark();
    Native.onFind(0, 0, false);
  }
}

function reveal(row, column) {
  const { x, y, headWidth, headHeight, frozenRows, frozenColumns } = layout;
  if (row >= frozenRows) {
    const held = headHeight + y[frozenRows];
    const at = headHeight + y[row];
    if (at < grid.scrollTop + held || at + (y[row + 1] - y[row]) >
        grid.scrollTop + grid.clientHeight) {
      grid.scrollTop = at - held - (grid.clientHeight - held) / 3;
    }
  }
  if (column >= frozenColumns) {
    const held = headWidth + x[frozenColumns];
    const at = headWidth + x[column];
    if (at < grid.scrollLeft + held || at + (x[column + 1] - x[column]) >
        grid.scrollLeft + grid.clientWidth) {
      grid.scrollLeft = at - held - 8;
    }
  }
}

function select(number) {
  const count = search.matches.length;
  search.current = (number % count + count) % count;
  const match = search.matches[search.current];
  if (match.sheet !== sheetIndex) {
    showSheet(match.sheet);
  }
  picked = { row: match.row, column: match.column };
  showInfo();
  reveal(match.row, match.column);
  draw(true);
  Native.onFind(search.current + 1, count, count >= MAX_MATCHES);
}

function codeOf(error) {
  return error instanceof SheetError ? error.code
    : error instanceof RangeError ? 'big' : 'failed';
}

async function open(encoding) {
  const value = await readFile(bytes, encoding);
  if (value.kind === 'csv') {
    fitColumns(value.sheets[0]);
    // The first row of such a file mostly names the columns.
    value.sheets[0].frozenRows = value.sheets[0].rowCount > 1 ? 1 : 0;
  }
  book = value;
  search = null;
  picked = null;
  places.clear();
  layout = null;
  let index = Number(parameters.get('sheet') ?? value.first);
  if (!value.sheets[index] || value.sheets[index].isHidden) {
    index = value.sheets[value.first].isHidden
      ? value.sheets.findIndex(item => !item.isHidden) : value.first;
  }
  if (index < 0) {
    isShowingHidden = true;
    index = 0;
  }
  lastSize = String(grid.clientWidth);
  showSheet(index);
  Native.onLoaded(value.kind, value.encoding ?? '');
}

// Printing: the used part of the sheet as an ordinary table, which Android breaks into pages.
const PRINT_ROWS = 5000;

function prepareGraphPrint() {
  const shot = graphSnapshot();
  if (!shot) {
    return false;
  }
  const area = document.getElementById('printArea');
  const title = document.createElement('h3');
  title.textContent = book ? sheet().name : '';
  const image = document.createElement('img');
  image.className = 'graphImage';
  image.src = shot.image;
  const list = document.createElement('div');
  list.className = 'graphLines';
  for (const item of shot.lines) {
    const line = document.createElement('p');
    if (item.color) {
      const swatch = document.createElement('span');
      swatch.className = 'swatch';
      swatch.style.background = item.color;
      line.append(swatch);
    }
    line.append(item.text);
    list.append(line);
  }
  area.replaceChildren(title, image, list);
  const isLandscape = shot.ratio > 1.2;
  image.addEventListener('load', () => Native.onPrintReady(isLandscape), { once: true });
  return true;
}

function preparePrint() {
  if (isGraphOpen() && prepareGraphPrint()) {
    return;
  }
  if (!book) {
    return;
  }
  const value = sheet();
  const rowCount = Math.min(value.rowCount, PRINT_ROWS);
  const isShownColumn = column => isShowingHidden || !value.hiddenColumns.has(column);
  const isShownRow = row => isShowingHidden || !value.hiddenRows.has(row);
  const columns = [];
  for (let column = 0; column < value.columnCount; column++) {
    if (isShownColumn(column)) {
      columns.push(column);
    }
  }
  const starts = new Map();
  const covered = new Set();
  for (const merge of value.merges) {
    const bottom = Math.min(merge.bottom, rowCount - 1);
    const right = Math.min(merge.right, value.columnCount - 1);
    let rows = 0;
    let across = 0;
    for (let row = merge.top; row <= bottom; row++) {
      for (let column = merge.left; column <= right; column++) {
        if (row !== merge.top || column !== merge.left) {
          covered.add(`${row} ${column}`);
        }
      }
      if (isShownRow(row)) {
        rows++;
      }
    }
    for (let column = merge.left; column <= right; column++) {
      if (isShownColumn(column)) {
        across++;
      }
    }
    starts.set(`${merge.top} ${merge.left}`, { rows: Math.max(rows, 1), across: Math.max(across, 1) });
  }
  const widthOf = column => value.widths.get(column) || value.defaultWidth;
  const total = columns.reduce((sum, column) => sum + widthOf(column), 0) || 1;
  const isLandscape = total > 700;
  const scale = Math.max(0.4, Math.min(1, (isLandscape ? 1030 : 700) / total));
  const table = document.createElement('table');
  table.style.width = `${total}px`;
  table.style.zoom = String(scale);
  const colgroup = document.createElement('colgroup');
  for (const column of columns) {
    const col = document.createElement('col');
    col.style.width = `${widthOf(column)}px`;
    colgroup.append(col);
  }
  table.append(colgroup);
  const head = document.createElement('thead');
  const body = document.createElement('tbody');
  const repeated = value.frozenRows > 0 && value.frozenRows <= 3 ? value.frozenRows : 0;
  for (let row = 0; row < rowCount; row++) {
    if (!isShownRow(row)) {
      continue;
    }
    const tr = document.createElement('tr');
    const height = value.heights.get(row);
    if (height) {
      tr.style.height = `${height}px`;
    }
    for (const column of columns) {
      if (covered.has(`${row} ${column}`)) {
        continue;
      }
      const td = document.createElement('td');
      const merge = starts.get(`${row} ${column}`);
      if (merge) {
        td.rowSpan = merge.rows;
        td.colSpan = merge.across;
      }
      const cell = value.rows[row]?.[column];
      // Text that is too long for its cell runs on over the empty cells next to it, as on screen.
      if (!merge && cell && cell.kind === 'text' && book.kind !== 'csv' &&
          !isWrapped(cell, value.styles[cell.style]) && !cell.text.includes('\n')) {
        const style = value.styles[cell.style];
        measure.font = `${style?.italic ? 'italic ' : ''}${style?.bold ? 'bold ' : ''}${(style?.size || 11) * 4 / 3}px sans-serif`;
        const wanted = measure.measureText(cell.text).width + 8;
        let have = widthOf(column);
        let span = 1;
        const at = columns.indexOf(column);
        while (have < wanted && at + span < columns.length) {
          const next = columns[at + span];
          const other = value.rows[row]?.[next];
          if ((other && other.text) || covered.has(`${row} ${next}`) || starts.has(`${row} ${next}`)) {
            break;
          }
          covered.add(`${row} ${next}`);
          have += widthOf(next);
          span++;
        }
        if (span > 1) {
          td.colSpan = span;
          td.style.whiteSpace = 'nowrap';
        }
      }
      if (cell) {
        const style = value.styles[cell.style];
        td.textContent = cell.text.length > 2000 ? cell.text.slice(0, 2000) + '…' : cell.text;
        td.style.fontSize = `${(style?.size || 11) * 4 / 3}px`;
        if (style?.bold) {
          td.style.fontWeight = 'bold';
        }
        if (style?.italic) {
          td.style.fontStyle = 'italic';
        }
        let align = style?.horizontal;
        if (!align || align === 'general') {
          align = cell.kind === 'number' ? 'right' : cell.kind === 'other' ? 'center' : 'left';
        }
        td.style.textAlign = align === 'centerContinuous' || align === 'distributed' ? 'center'
          : align === 'fill' ? 'left' : align;
        td.style.verticalAlign = style?.vertical === 'top' ? 'top' : style?.vertical === 'center' ? 'middle'
          : 'bottom';
        const color = cell.color ?? style?.color;
        if (color && color !== '#ffffff') {
          td.style.color = color;
        }
        if (style?.fill) {
          td.style.backgroundColor = style.fill;
          td.style.printColorAdjust = 'exact';
          td.style.webkitPrintColorAdjust = 'exact';
        }
        const lines = [style?.underline && 'underline', style?.strike && 'line-through'].filter(Boolean);
        if (lines.length) {
          td.style.textDecoration = lines.join(' ');
        }
        if (style?.indent) {
          td.style.paddingLeft = `${style.indent * 9}px`;
        }
        const border = style?.border;
        if (border) {
          for (const side of ['left', 'right', 'top', 'bottom']) {
            if (border[side]) {
              td.style['border' + side[0].toUpperCase() + side.slice(1)] = `${border[side]}px solid #333`;
            }
          }
        }
      }
      tr.append(td);
    }
    (row < repeated ? head : body).append(tr);
  }
  if (head.children.length) {
    table.append(head);
  }
  table.append(body);
  const area = document.getElementById('printArea');
  const title = document.createElement('h3');
  title.textContent = value.name;
  area.replaceChildren(title, table);
  if (value.rowCount > PRINT_ROWS) {
    const note = document.createElement('p');
    note.textContent = `… ${PRINT_ROWS} / ${value.rowCount}`;
    area.append(note);
  }
  Native.onPrintReady(isLandscape);
}

window.sheetViewerPage = {
  find,
  preparePrint,
  findAgain(isPrevious) {
    if (search?.matches.length) {
      select(search.current + (isPrevious ? -1 : 1));
    }
  },
  closeFind() {
    search = null;
    if (layout) {
      mark();
    }
  },
  holdRow(wanted) {
    wantsRow = wanted;
    if (layout) {
      again();
    }
  },
  holdColumn(wanted) {
    wantsColumn = wanted;
    if (layout) {
      again();
    }
  },
  showHidden(wanted) {
    isShowingHidden = wanted;
    if (!layout) {
      return;
    }
    search = null;
    if (!wanted && sheet().isHidden) {
      showSheet(book.sheets.findIndex(item => !item.isHidden));
    } else {
      showTabs();
      again();
    }
  },
  zoomBy(factor) {
    setZoom(zoom * factor);
  },
  graph() {
    if (layout) {
      isGraphOpen() ? closeGraph() : openGraph(sheet());
    }
  },
  night(enabled) {
    document.body.classList.toggle('night', enabled);
  },
  encoding(name) {
    parameters.delete('sheet');
    open(name || undefined).catch(error => Native.onFailed(codeOf(error), String(error)));
  }
};

async function start() {
  window.sheetViewerPage.night(parameters.get('night') === '1');
  document.documentElement.classList.toggle('wood', parameters.get('wood') === '1');
  document.getElementById('copy').textContent = parameters.get('copy') || 'Copy';
  Native.onReady();
  try {
    const response = await fetch('document');
    if (!response.ok) {
      throw new Error(`${response.status} ${response.statusText}`);
    }
    bytes = new Uint8Array(await response.arrayBuffer());
    await open();
  } catch (error) {
    console.warn(error);
    Native.onFailed(codeOf(error), error?.message ?? String(error));
  }
}

start();
