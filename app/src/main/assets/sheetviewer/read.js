// Reads XLSX and CSV files into sheets of cells. Nothing here needs a page.

import { BUILT_IN, formatValue, general, isDateFormat } from './format.js';

// What is too big for a phone to hold.
const MAX_CELLS = 1500000;
const MAX_PART = 200 * 1024 * 1024;

export class SheetError extends Error {
  constructor(code, message = code) {
    super(message);
    this.code = code;
  }
}

// A ZIP file, from its list at the end.
function entriesOf(bytes) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let end = bytes.length - 22;
  while (end >= 0 && view.getUint32(end, true) !== 0x06054b50) {
    end--;
  }
  if (end < 0) {
    throw new SheetError('damaged');
  }
  const count = view.getUint16(end + 10, true);
  let at = view.getUint32(end + 16, true);
  const entries = new Map();
  const decoder = new TextDecoder();
  for (let index = 0; index < count; index++) {
    if (at + 46 > bytes.length || view.getUint32(at, true) !== 0x02014b50) {
      throw new SheetError('damaged');
    }
    const method = view.getUint16(at + 10, true);
    const size = view.getUint32(at + 20, true);
    const fullSize = view.getUint32(at + 24, true);
    const nameLength = view.getUint16(at + 28, true);
    const skipped = view.getUint16(at + 30, true) + view.getUint16(at + 32, true);
    const local = view.getUint32(at + 42, true);
    const name = decoder.decode(bytes.subarray(at + 46, at + 46 + nameLength));
    entries.set(name.replace(/\\/g, '/').toLowerCase(), { method, size, fullSize, local });
    at += 46 + nameLength + skipped;
  }
  return entries;
}

async function partOf(bytes, entries, name) {
  const entry = entries.get(name.toLowerCase());
  if (!entry) {
    return null;
  }
  if (entry.fullSize > MAX_PART) {
    throw new SheetError('big');
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const start = entry.local + 30 + view.getUint16(entry.local + 26, true) +
    view.getUint16(entry.local + 28, true);
  const data = bytes.subarray(start, start + entry.size);
  let full = data;
  if (entry.method === 8) {
    const stream = new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
    full = new Uint8Array(await new Response(stream).arrayBuffer());
  } else if (entry.method !== 0) {
    throw new SheetError('damaged');
  }
  return new TextDecoder().decode(full);
}

const ENTITIES = { lt: '<', gt: '>', amp: '&', quot: '"', apos: "'" };

function unescape(text) {
  if (!text.includes('&')) {
    return text;
  }
  return text.replace(/&(#x[0-9a-fA-F]+|#\d+|\w+);/g, (all, what) => {
    if (what[0] === '#') {
      const code = what[1] === 'x' ? parseInt(what.slice(2), 16) : parseInt(what.slice(1), 10);
      return code <= 0x10ffff ? String.fromCodePoint(code) : all;
    }
    return ENTITIES[what] ?? all;
  });
}

// Excel writes characters that XML can't hold as _x000D_.
const unmask = text => text.includes('_x') ?
  text.replace(/_x([0-9A-Fa-f]{4})_/g, (all, code) => String.fromCharCode(parseInt(code, 16))) :
  text;

/**
 * Goes through the elements of XML, without building a tree of them, which a large sheet would
 * need much memory for. Names come without their prefixes.
 */
export function walk(xml, open, close, text) {
  const length = xml.length;
  let at = 0;
  while (at < length) {
    const start = xml.indexOf('<', at);
    if (start < 0) {
      break;
    }
    if (start > at && text) {
      text(unescape(xml.slice(at, start)));
    }
    if (xml.startsWith('<!--', start)) {
      const end = xml.indexOf('-->', start + 4);
      at = end < 0 ? length : end + 3;
      continue;
    }
    if (xml.startsWith('<![CDATA[', start)) {
      const end = xml.indexOf(']]>', start + 9);
      text?.(xml.slice(start + 9, end < 0 ? length : end));
      at = end < 0 ? length : end + 3;
      continue;
    }
    // A ">" may stand inside the value of an attribute.
    let end = start + 1;
    for (; end < length; end++) {
      const letter = xml[end];
      if (letter === '>') {
        break;
      }
      if (letter === '"' || letter === "'") {
        const closing = xml.indexOf(letter, end + 1);
        end = closing < 0 ? length : closing;
      }
    }
    at = end + 1;
    const first = xml[start + 1];
    if (first === '?' || first === '!') {
      continue;
    }
    if (first === '/') {
      const name = xml.slice(start + 2, end).trim();
      close?.(name.slice(name.indexOf(':') + 1));
      continue;
    }
    const isEmpty = xml[end - 1] === '/';
    const inside = xml.slice(start + 1, isEmpty ? end - 1 : end);
    const space = inside.search(/\s/);
    const full = space < 0 ? inside : inside.slice(0, space);
    const name = full.slice(full.indexOf(':') + 1);
    const attributes = {};
    if (space >= 0) {
      const pattern = /([^\s=]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/g;
      pattern.lastIndex = space;
      for (let match; (match = pattern.exec(inside));) {
        attributes[match[1]] = unescape(match[2] ?? match[3]);
      }
    }
    open?.(name, attributes, isEmpty);
    if (isEmpty) {
      close?.(name);
    }
  }
}

const isOn = value => value !== undefined && value !== '0' && value !== 'false';

/** "AB12" as [row, column], counted from zero. */
export function placeOf(reference) {
  const match = /^\$?([A-Z]+)\$?(\d+)$/i.exec(reference);
  if (!match) {
    return null;
  }
  let column = 0;
  for (const letter of match[1].toUpperCase()) {
    column = column * 26 + letter.charCodeAt(0) - 64;
  }
  return [Number(match[2]) - 1, column - 1];
}

export function columnName(column) {
  let name = '';
  for (let number = column + 1; number > 0; number = Math.floor((number - 1) / 26)) {
    name = String.fromCharCode(65 + (number - 1) % 26) + name;
  }
  return name;
}

function relationsOf(xml, folder) {
  const relations = new Map();
  walk(xml ?? '', (name, a) => {
    if (name === 'Relationship' && a.TargetMode !== 'External') {
      const parts = (a.Target.startsWith('/') ? a.Target.slice(1) : folder + a.Target).split('/');
      const path = [];
      for (const part of parts) {
        if (part === '..') {
          path.pop();
        } else if (part && part !== '.') {
          path.push(part);
        }
      }
      relations.set(a.Id, { type: a.Type ?? '', path: path.join('/') });
    }
  });
  return relations;
}

// The strings of a workbook, which its cells refer to by number.
function stringsOf(xml) {
  const strings = [];
  let value = null;
  let isText = false;
  // The reading of Chinese characters, which isn't a part of the text.
  let isReading = false;
  walk(xml ?? '', name => {
    if (name === 'si') {
      value = '';
    } else if (name === 'rPh') {
      isReading = true;
    } else if (name === 't') {
      isText = !isReading;
    }
  }, name => {
    if (name === 'si') {
      strings.push(unmask(value ?? ''));
      value = null;
    } else if (name === 'rPh') {
      isReading = false;
    } else if (name === 't') {
      isText = false;
    }
  }, text => {
    if (isText && value !== null) {
      value += text;
    }
  });
  return strings;
}

// The colors that old files name by number.
const INDEXED = ('000000 FFFFFF FF0000 00FF00 0000FF FFFF00 FF00FF 00FFFF 000000 FFFFFF FF0000 ' +
  '00FF00 0000FF FFFF00 FF00FF 00FFFF 800000 008000 000080 808000 800080 008080 C0C0C0 808080 ' +
  '9999FF 993366 FFFFCC CCFFFF 660066 FF8080 0066CC CCCCFF 000080 FF00FF FFFF00 00FFFF 800080 ' +
  '800000 008080 0000FF 00CCFF CCFFFF CCFFCC FFFF99 99CCFF FF99CC CC99FF FFCC99 3366FF 33CCCC ' +
  '99CC00 FFCC00 FF9900 FF6600 666699 969696 003366 339966 003300 333300 993300 993366 333399 ' +
  '333333').split(' ');

function themeOf(xml) {
  const names = ['dk1', 'lt1', 'dk2', 'lt2', 'accent1', 'accent2', 'accent3', 'accent4',
    'accent5', 'accent6', 'hlink', 'folHlink'];
  const colors = {};
  let current = null;
  walk(xml ?? '', (name, a) => {
    if (names.includes(name)) {
      current = name;
    } else if (current && (name === 'srgbClr' || name === 'sysClr')) {
      colors[current] = name === 'srgbClr' ? a.val : a.lastClr;
    }
  });
  const standard = ['FFFFFF', '000000', 'EEECE1', '1F497D', '4F81BD', 'C0504D', '9BBB59',
    '8064A2', '4BACC6', 'F79646', '0000FF', '800080'];
  // Light and dark are numbered the other way round than they are listed.
  return ['lt1', 'dk1', 'lt2', 'dk2', ...names.slice(4)]
    .map((name, index) => colors[name] ?? standard[index]);
}

function tinted(hex, tint) {
  const channels = [0, 2, 4].map(at => parseInt(hex.slice(at, at + 2), 16));
  return channels.map(value => Math.round(tint < 0 ? value * (1 + tint)
    : value + (255 - value) * tint))
    .map(value => Math.min(255, Math.max(0, value)).toString(16).padStart(2, '0')).join('');
}

function colorOf(a, theme) {
  let hex = null;
  if (a.rgb) {
    hex = a.rgb.slice(-6);
  } else if (a.theme !== undefined) {
    hex = theme[Number(a.theme)];
  } else if (a.indexed !== undefined) {
    hex = INDEXED[Number(a.indexed)];
  }
  if (!hex || !/^[0-9a-f]{6}$/i.test(hex)) {
    return null;
  }
  return '#' + (a.tint ? tinted(hex, Number(a.tint)) : hex);
}

/** The looks of cells: what the number in a cell refers to. */
function stylesOf(xml, theme) {
  const formats = new Map();
  const fonts = [];
  const fills = [];
  const borders = [];
  const styles = [];
  let list = null;
  let item = null;
  walk(xml ?? '', (name, a) => {
    if (name === 'fonts' || name === 'fills' || name === 'borders' || name === 'cellXfs' ||
        name === 'cellStyleXfs' || name === 'dxfs') {
      list = name;
    } else if (name === 'numFmt' && list !== 'dxfs') {
      formats.set(Number(a.numFmtId), a.formatCode);
    } else if (list === 'fonts') {
      if (name === 'font') {
        fonts.push(item = {});
      } else if (name === 'b') {
        item.bold = a.val !== '0';
      } else if (name === 'i') {
        item.italic = a.val !== '0';
      } else if (name === 'u') {
        item.underline = a.val !== 'none';
      } else if (name === 'strike') {
        item.strike = a.val !== '0';
      } else if (name === 'sz') {
        item.size = Number(a.val);
      } else if (name === 'color') {
        item.color = colorOf(a, theme);
      }
    } else if (list === 'fills') {
      if (name === 'fill') {
        fills.push(item = {});
      } else if (name === 'patternFill') {
        item.pattern = a.patternType;
      } else if (name === 'fgColor') {
        item.color = colorOf(a, theme);
      } else if (name === 'stop') {
        // A gradient is shown in its first color.
        item.pattern ??= 'solid';
      } else if (name === 'color') {
        item.color ??= colorOf(a, theme);
      }
    } else if (list === 'borders') {
      if (name === 'border') {
        borders.push(item = {});
      } else if (['left', 'right', 'start', 'end', 'top', 'bottom'].includes(name)) {
        if (a.style && a.style !== 'none') {
          const side = { start: 'left', end: 'right' }[name] ?? name;
          item[side] = /medium|thick|double/i.test(a.style) ? 2 : 1;
        }
      }
    } else if (list === 'cellXfs') {
      if (name === 'xf') {
        styles.push(item = {
          format: Number(a.numFmtId ?? 0), font: Number(a.fontId ?? 0),
          fill: Number(a.fillId ?? 0), border: Number(a.borderId ?? 0)
        });
      } else if (name === 'alignment') {
        item.horizontal = a.horizontal;
        item.vertical = a.vertical;
        item.wrap = isOn(a.wrapText);
        item.indent = Number(a.indent ?? 0);
      }
    }
  }, name => {
    if (name === list) {
      list = null;
    }
  });
  return styles.map(style => {
    const font = fonts[style.font] ?? {};
    const fill = fills[style.fill];
    return {
      format: formats.get(style.format) ?? BUILT_IN[style.format] ?? 'General',
      bold: font.bold, italic: font.italic, underline: font.underline, strike: font.strike,
      size: font.size, color: font.color === '#000000' ? null : font.color,
      fill: fill && fill.pattern && fill.pattern !== 'none' && fill.pattern !== 'gray125'
        ? fill.color ?? null : null,
      border: borders[style.border] && Object.keys(borders[style.border]).length
        ? borders[style.border] : null,
      horizontal: style.horizontal, vertical: style.vertical, wrap: style.wrap,
      indent: style.indent
    };
  });
}

export function newSheet(name) {
  return {
    name, isHidden: false, rows: [], rowCount: 0, columnCount: 0,
    widths: new Map(), heights: new Map(), hiddenRows: new Set(), hiddenColumns: new Set(),
    defaultWidth: 72, defaultHeight: 20, merges: [], frozenRows: 0, frozenColumns: 0,
    styles: []
  };
}

function put(sheet, row, column, cell) {
  (sheet.rows[row] ??= [])[column] = cell;
  sheet.rowCount = Math.max(sheet.rowCount, row + 1);
  sheet.columnCount = Math.max(sheet.columnCount, column + 1);
}

// Widths are given in characters of the usual font, whose digits are narrower on Windows than the
// letters of a phone.
const pixelsOfWidth = width => Math.round(width * 8);
const pixelsOfHeight = points => Math.round(points * 4 / 3);

function sheetOf(xml, name, strings, styles, date1904, total) {
  const sheet = newSheet(name);
  sheet.styles = styles;
  let row = -1;
  let column = -1;
  let cell = null;
  let part = null;
  let isReading = false;
  walk(xml, (tag, a, isEmpty) => {
    switch (tag) {
      case 'c': {
        const place = a.r ? placeOf(a.r) : null;
        if (place) {
          [row, column] = place;
        } else {
          column++;
        }
        cell = { type: a.t ?? 'n', style: Number(a.s ?? 0), value: null, formula: null };
        break;
      }
      case 'v':
        if (cell && !isEmpty) {
          part = 'value';
          cell.value = '';
        }
        break;
      case 'f':
        if (cell) {
          if (a.t === 'shared' && isEmpty) {
            cell.isShared = true;
          } else if (!isEmpty) {
            part = 'formula';
            cell.formula = '';
          }
        }
        break;
      case 'rPh':
        isReading = true;
        break;
      case 't':
        if (cell && !isReading && !isEmpty) {
          part = 'value';
          cell.value ??= '';
        }
        break;
      case 'row':
        row = a.r ? Number(a.r) - 1 : row + 1;
        column = -1;
        // Set by hand, or as high as Excel has made it for what is in it.
        if (a.ht) {
          sheet.heights.set(row, pixelsOfHeight(Number(a.ht)));
        }
        if (isOn(a.hidden)) {
          sheet.hiddenRows.add(row);
        }
        break;
      case 'col': {
        const last = Math.min(Number(a.max), Number(a.min) + 1000);
        for (let index = Number(a.min) - 1; index < last; index++) {
          if (a.width) {
            sheet.widths.set(index, pixelsOfWidth(Number(a.width)));
          }
          if (isOn(a.hidden)) {
            sheet.hiddenColumns.add(index);
          }
        }
        break;
      }
      case 'sheetFormatPr':
        if (a.defaultColWidth) {
          sheet.defaultWidth = pixelsOfWidth(Number(a.defaultColWidth));
        } else if (a.baseColWidth) {
          sheet.defaultWidth = pixelsOfWidth(Number(a.baseColWidth) + 0.71);
        }
        if (a.defaultRowHeight) {
          sheet.defaultHeight = pixelsOfHeight(Number(a.defaultRowHeight));
        }
        break;
      case 'pane':
        if (a.state === 'frozen' || a.state === 'frozenSplit') {
          sheet.frozenRows = Math.round(Number(a.ySplit ?? 0));
          sheet.frozenColumns = Math.round(Number(a.xSplit ?? 0));
          // The frozen part begins where the sheet was scrolled to when it was frozen.
          const corner = placeOf(a.topLeftCell ?? '');
          if (corner) {
            sheet.frozenRows = Math.max(sheet.frozenRows, sheet.frozenRows ? corner[0] : 0);
            sheet.frozenColumns =
              Math.max(sheet.frozenColumns, sheet.frozenColumns ? corner[1] : 0);
          }
        }
        break;
      case 'mergeCell': {
        const [from, to] = (a.ref ?? '').split(':').map(placeOf);
        if (from && to) {
          sheet.merges.push({ top: from[0], left: from[1], bottom: to[0], right: to[1] });
        }
        break;
      }
    }
  }, tag => {
    if (tag === 'v' || tag === 'f' || tag === 't') {
      part = null;
    } else if (tag === 'rPh') {
      isReading = false;
    } else if (tag === 'c' && cell) {
      const finished = finish(cell, strings, styles, date1904);
      if (finished) {
        if (++total.count > MAX_CELLS) {
          throw new SheetError('big');
        }
        put(sheet, row, column, finished);
      }
      cell = null;
    }
  }, text => {
    if (part) {
      cell[part] += text;
    }
  });
  return sheet;
}

// A cell as it is shown: its text, what it holds, and how it lines up by itself.
function finish(cell, strings, styles, date1904) {
  const style = styles[cell.style];
  const result = { text: '', style: cell.style, kind: 'text' };
  if (cell.formula !== null) {
    result.formula = unmask(cell.formula);
  } else if (cell.isShared) {
    result.isCalculated = true;
  }
  const value = cell.value;
  if (value === null || value === '') {
    // A formula whose result hasn't been stored is better shown than nothing.
    if (result.formula) {
      result.text = '=' + result.formula;
      return result;
    }
    const isVisible = style && (style.fill || style.border);
    return isVisible ? result : null;
  }
  switch (cell.type) {
    case 's':
      result.text = strings[Number(value)] ?? '';
      break;
    case 'str':
    case 'inlineStr':
      result.text = unmask(value);
      break;
    case 'b':
      result.text = value === '1' ? 'TRUE' : 'FALSE';
      result.kind = 'other';
      break;
    case 'e':
      result.text = value;
      result.kind = 'other';
      break;
    case 'd':
      result.text = value.replace('T', ' ');
      result.kind = 'number';
      break;
    default: {
      const number = Number(value);
      const format = style?.format ?? 'General';
      if (!Number.isFinite(number)) {
        result.text = value;
        break;
      }
      const shown = formatValue(number, format, date1904);
      result.text = shown.text;
      result.kind = 'number';
      if (shown.color) {
        result.color = shown.color;
      }
      // What the cell holds, where the format shows something else.
      const plain = general(number);
      if (plain !== shown.text.trim() && !isDateFormat(format)) {
        result.value = plain;
      }
    }
  }
  return result;
}

async function readXlsx(bytes) {
  const entries = entriesOf(bytes);
  const part = name => partOf(bytes, entries, name);
  const roots = relationsOf(await part('_rels/.rels'), '');
  const main = [...roots.values()].find(r => r.type.endsWith('/officeDocument'))?.path ??
    'xl/workbook.xml';
  const workbook = await part(main);
  if (workbook === null || main.endsWith('.bin')) {
    throw new SheetError('unsupported');
  }
  const folder = main.slice(0, main.lastIndexOf('/') + 1);
  const file = main.slice(folder.length);
  const relations = relationsOf(await part(`${folder}_rels/${file}.rels`), folder);
  const related = type => [...relations.values()].find(r => r.type.endsWith(type))?.path;
  const listed = [];
  let date1904 = false;
  let active = 0;
  walk(workbook, (name, a) => {
    if (name === 'sheet') {
      const id = Object.keys(a).find(key => key.endsWith(':id'));
      listed.push({ name: a.name ?? '', state: a.state, id: a[id] });
    } else if (name === 'workbookPr') {
      date1904 = isOn(a.date1904);
    } else if (name === 'workbookView') {
      active = Number(a.activeTab ?? 0);
    }
  });
  const strings = stringsOf(await part(related('/sharedStrings') ?? `${folder}sharedStrings.xml`));
  const theme = themeOf(await part(related('/theme') ?? `${folder}theme/theme1.xml`));
  const styles = stylesOf(await part(related('/styles') ?? `${folder}styles.xml`), theme);
  const sheets = [];
  const total = { count: 0 };
  let first = 0;
  for (const [index, item] of listed.entries()) {
    const relation = relations.get(item.id);
    // Sheets of charts hold no cells.
    if (!relation || !relation.type.endsWith('/worksheet')) {
      continue;
    }
    const xml = await part(relation.path);
    if (xml === null) {
      continue;
    }
    const sheet = sheetOf(xml, item.name, strings, styles, date1904, total);
    sheet.isHidden = item.state === 'hidden' || item.state === 'veryHidden';
    if (index === active) {
      first = sheets.length;
    }
    sheets.push(sheet);
  }
  if (!sheets.length) {
    throw new SheetError('empty');
  }
  return { kind: 'xlsx', sheets, first };
}

/** Which characters a text file is written in, if nothing else is said. */
export function decodeText(bytes, encoding) {
  if (!encoding) {
    if (bytes[0] === 0xff && bytes[1] === 0xfe) {
      encoding = 'utf-16le';
    } else if (bytes[0] === 0xfe && bytes[1] === 0xff) {
      encoding = 'utf-16be';
    } else {
      try {
        return {
          text: new TextDecoder('utf-8', { fatal: true }).decode(bytes), encoding: 'utf-8'
        };
      } catch {
        // As Windows in Korean writes it, which is what "euc-kr" means to browsers.
        encoding = 'euc-kr';
      }
    }
  }
  return { text: new TextDecoder(encoding).decode(bytes), encoding };
}

function delimiterOf(text) {
  const counts = new Map([[',', 0], ['\t', 0], [';', 0], ['|', 0]]);
  let isQuoted = false;
  let lines = 0;
  for (let index = 0; index < text.length && index < 20000 && lines < 20; index++) {
    const letter = text[index];
    if (letter === '"') {
      isQuoted = !isQuoted;
    } else if (!isQuoted && letter === '\n') {
      lines++;
    } else if (!isQuoted && counts.has(letter)) {
      counts.set(letter, counts.get(letter) + 1);
    }
  }
  let best = ',';
  for (const [letter, count] of counts) {
    if (count > counts.get(best)) {
      best = letter;
    }
  }
  return best;
}

const NUMBER = /^\s*[-+]?(\d+|\d{1,3}(,\d{3})+)(\.\d*)?([eE][-+]?\d+)?\s*%?\s*$/;

export function readCsv(bytes, encoding) {
  const decoded = decodeText(bytes, encoding);
  let text = decoded.text.replace(/^﻿/, '');
  let delimiter = null;
  // Excel's own line that says what separates.
  const said = /^sep=(.)\r?\n/i.exec(text);
  if (said) {
    delimiter = said[1];
    text = text.slice(said[0].length);
  }
  delimiter ??= delimiterOf(text);
  const sheet = newSheet('CSV');
  let row = 0;
  let column = 0;
  let count = 0;
  let at = 0;
  const length = text.length;
  while (at < length) {
    let value;
    if (text[at] === '"') {
      value = '';
      at++;
      while (at < length) {
        const end = text.indexOf('"', at);
        if (end < 0) {
          value += text.slice(at);
          at = length;
        } else if (text[end + 1] === '"') {
          value += text.slice(at, end + 1);
          at = end + 2;
        } else {
          value += text.slice(at, end);
          at = end + 1;
          break;
        }
      }
    } else {
      value = '';
    }
    let end = at;
    while (end < length && text[end] !== delimiter && text[end] !== '\n' && text[end] !== '\r') {
      end++;
    }
    value += text.slice(at, end);
    at = end;
    if (value !== '') {
      if (++count > MAX_CELLS) {
        throw new SheetError('big');
      }
      put(sheet, row, column,
        { text: value, style: 0, kind: NUMBER.test(value) ? 'number' : 'text' });
    }
    if (text[at] === delimiter) {
      column++;
      at++;
      sheet.columnCount = Math.max(sheet.columnCount, column + 1);
    } else {
      if (text[at] === '\r' && text[at + 1] === '\n') {
        at++;
      }
      at++;
      row++;
      column = 0;
      if (at < length) {
        sheet.rowCount = Math.max(sheet.rowCount, row + 1);
      }
    }
  }
  return { kind: 'csv', sheets: [sheet], first: 0, encoding: decoded.encoding, delimiter };
}

export async function readFile(bytes, encoding) {
  if (bytes[0] === 0x50 && bytes[1] === 0x4b) {
    return readXlsx(bytes);
  }
  // The container of old Excel files, which locked new ones come in as well.
  if (bytes[0] === 0xd0 && bytes[1] === 0xcf && bytes[2] === 0x11 && bytes[3] === 0xe0) {
    throw new SheetError('old');
  }
  return readCsv(bytes, encoding);
}
