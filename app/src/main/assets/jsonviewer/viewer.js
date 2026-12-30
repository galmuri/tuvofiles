// Looks at a JSON file as a tree and changes it as text, telling what is wrong where.

import { JsonError, format, lineColumn, parseJson } from './json.js';

const parameters = new URLSearchParams(location.search);
const MAX_BYTES = 8 * 1024 * 1024;
const CHUNK = 300;
const AUTO_EXPAND_LIMIT = 6000;

const tree = document.getElementById('tree');
const editPane = document.getElementById('edit');
const textArea = document.getElementById('text');
const status = document.getElementById('status');
const menu = document.getElementById('menu');
const buttons = {
  tree: document.getElementById('tabTree'), edit: document.getElementById('tabEdit'),
  tidy: document.getElementById('tidy'), pack: document.getElementById('pack'),
  save: document.getElementById('save'), revert: document.getElementById('revert')
};

const korean = (parameters.get('lang') || navigator.language || '').startsWith('ko');
const T = korean ? {
  tree: '트리 보기', edit: '편집', tidy: '정리', pack: '압축', save: '저장', revert: '원본으로',
  ok: '올바른 JSON입니다', bad: '오류', at: '줄', col: '칸', more: n => `더 보기 (남은 ${n}개)`,
  copyValue: '값 복사', copyPath: '경로 복사', copyKey: '키 복사', close: '닫기',
  broken: 'JSON에 오류가 있어 트리로 볼 수 없습니다. 편집에서 고쳐 주세요.', empty: '(비어 있음)',
  invalidSave: '오류가 있는 JSON은 저장하지 않습니다. 먼저 오류를 고쳐 주세요.',
  saved: '저장했습니다', items: n => `${n}개`,
  editValue: '값 편집', renameKey: '키 이름 변경', addChild: '항목 추가', duplicate: '복제', remove: '삭제',
  moveUp: '위로 이동', moveDown: '아래로 이동', key: '키', ok: '확인', cancel: '취소', undo: '되돌리기',
  modified: '수정됨', types: { string: '문자열', number: '숫자', true: '참 true', false: '거짓 false',
    null: '없음 null', object: '객체 { }', array: '배열 [ ]' }, editTitle: '값 편집', addTitle: '항목 추가',
  renameTitle: '키 이름 변경', keyTaken: '이미 있는 키입니다', badNumber: '올바른 숫자가 아닙니다 (예: 12, -3.5, 1e3)'
} : {
  tree: 'Tree', edit: 'Edit', tidy: 'Tidy', pack: 'Pack', save: 'Save', revert: 'Revert',
  ok: 'Valid JSON', bad: 'Error', at: 'line', col: 'col', more: n => `Show more (${n} left)`,
  copyValue: 'Copy value', copyPath: 'Copy path', copyKey: 'Copy key', close: 'Close',
  broken: 'The JSON has an error, so it can\'t be shown as a tree. Fix it in Edit.', empty: '(empty)',
  invalidSave: 'JSON with an error is not saved. Fix the error first.',
  saved: 'Saved', items: n => `${n}`,
  editValue: 'Edit value', renameKey: 'Rename key', addChild: 'Add item', duplicate: 'Duplicate', remove: 'Delete',
  moveUp: 'Move up', moveDown: 'Move down', key: 'Key', ok: 'OK', cancel: 'Cancel', undo: 'Undo',
  modified: 'Modified', types: { string: 'String', number: 'Number', true: 'true', false: 'false',
    null: 'null', object: 'Object { }', array: 'Array [ ]' }, editTitle: 'Edit value', addTitle: 'Add item',
  renameTitle: 'Rename key', keyTaken: 'That key already exists', badNumber: 'Not a valid number (e.g. 12, -3.5, 1e3)'
};

let size = Number(parameters.get('size')) || 18;
let original = '';
let hadBom = false;
let root = null;
let error = null;
let mode = 'tree';
let isDirty = false;
let treeIsStale = true;
let validateTimer = 0;
let menuOpenedAt = 0;
let keeping = false;
const openPaths = new Set();
const shownTo = new Map();
const undoStack = [];

function setSize() {
  document.documentElement.style.setProperty('--size', `${size}px`);
}

// Two fingers on the page make the letters larger or smaller.
let pinch = null;
const distanceOf = touches => Math.hypot(touches[0].clientX - touches[1].clientX,
  touches[0].clientY - touches[1].clientY);
const scroller = () => (mode === 'edit' ? textArea : tree);
document.addEventListener('touchstart', event => {
  if (event.touches.length === 2) {
    pinch = { distance: distanceOf(event.touches) || 1, size };
  } else {
    pinch = null;
  }
}, { passive: true });
document.addEventListener('touchmove', event => {
  if (!pinch || event.touches.length !== 2) {
    return;
  }
  event.preventDefault();
  const next = Math.min(48, Math.max(10, Math.round(pinch.size * distanceOf(event.touches) / pinch.distance)));
  if (next !== size) {
    const area = scroller();
    const ratio = next / size;
    size = next;
    setSize();
    area.scrollTop *= ratio;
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

// The tree.

function el(tag, className, text) {
  const result = document.createElement(tag);
  if (className) {
    result.className = className;
  }
  if (text !== undefined) {
    result.textContent = text;
  }
  return result;
}

const isContainer = node => node.type === 'object' || node.type === 'array';

function pathOf(parent, key, isIndex) {
  if (parent === null) {
    return '$';
  }
  return isIndex ? `${parent}[${key}]` : /^[A-Za-z_]\w*$/.test(key) ? `${parent}.${key}` :
    `${parent}[${JSON.stringify(key)}]`;
}

function describe(node) {
  if (node.type === 'object') {
    return `{ } ${T.items(node.children.length)}`;
  }
  if (node.type === 'array') {
    return `[ ] ${T.items(node.children.length)}`;
  }
  return null;
}

function valueSpan(node) {
  if (node.type === 'string') {
    let text;
    try {
      text = JSON.parse(node.raw);
    } catch (e) {
      text = node.raw;
    }
    return el('span', 'string', `"${text.length > 400 ? text.slice(0, 400) + '…' : text}"`);
  }
  return el('span', node.type === 'number' ? 'number' : 'literal', node.raw);
}

function renderNode(parentElement, label, node, path, level, autoExpand, parent = null, index = 0) {
  const row = el('div', 'row');
  const arrow = el('span', 'arrow', isContainer(node) && node.children.length ? '▸' : '');
  row.append(arrow);
  if (label !== null) {
    row.append(el('span', 'key', label), document.createTextNode(': '));
  }
  const holder = el('div', 'children');
  holder.hidden = true;
  if (isContainer(node)) {
    row.append(el('span', 'count', describe(node)));
    if (node.children.length) {
      row.classList.add('parent');
      let built = false;
      const toggle = open => {
        if (open) {
          openPaths.add(path);
        } else {
          openPaths.delete(path);
        }
        if (open && !built) {
          built = true;
          renderChildren(holder, node, path, level + 1, 0);
        }
        holder.hidden = !open;
        arrow.textContent = open ? '▾' : '▸';
      };
      row.addEventListener('click', () => {
        if (Date.now() - menuOpenedAt > 700) {
          toggle(holder.hidden);
        }
      });
      row.toggle = toggle;
      if (keeping ? openPaths.has(path) : autoExpand) {
        toggle(true);
      }
    }
  } else {
    row.append(valueSpan(node));
    row.classList.add('leaf');
    row.addEventListener('click', () => {
      if (Date.now() - menuOpenedAt > 700) {
        editValue({ parent, index, path, node });
      }
    });
  }
  attachMenu(row, label, node, path, parent, index);
  parentElement.append(row, holder);
  return row;
}

function renderChildren(holder, node, path, level, from) {
  const isObject = node.type === 'object';
  const wanted = from === 0 && keeping ? Math.max(CHUNK, shownTo.get(path) || 0) : CHUNK;
  const end = Math.min(node.children.length, from + wanted);
  shownTo.set(path, end);
  for (let i = from; i < end; i++) {
    const child = node.children[i];
    if (isObject) {
      renderNode(holder, child.key, child.node, pathOf(path, child.key, false), level, level <= 1, node, i);
    } else {
      renderNode(holder, `${i}`, child, pathOf(path, i, true), level, level <= 1, node, i);
    }
  }
  if (end < node.children.length) {
    const more = el('button', 'more', T.more(node.children.length - end));
    more.addEventListener('click', () => {
      more.remove();
      renderChildren(holder, node, path, level, end);
    });
    holder.append(more);
  }
}

function showTree(keep = false) {
  const top = tree.scrollTop;
  keeping = keep;
  if (!keep) {
    openPaths.clear();
    shownTo.clear();
  }
  tree.replaceChildren();
  if (!root) {
    keeping = false;
    tree.append(el('div', 'message', T.broken));
    return;
  }
  renderNode(tree, null, root, '$', 0, true);
  keeping = false;
  treeIsStale = false;
  if (keep) {
    tree.scrollTop = top;
  }
  updateBar();
}

// The menu of a long press: copying.

function textOf(node) {
  if (node.type === 'string') {
    try {
      return JSON.parse(node.raw);
    } catch (e) {
      return node.raw;
    }
  }
  return node.raw ?? format(node, 2);
}

function attachMenu(row, label, node, path, parent, index) {
  row.addEventListener('contextmenu', event => {
    event.preventDefault();
    menuOpenedAt = Date.now();
    menu.replaceChildren(el('div', 'name', path));
    const context = { parent, index, path, node, label };
    const act = (name, action) => {
      const button = el('button', '', name);
      button.addEventListener('click', () => {
        menu.hidden = true;
        action(context);
      });
      menu.append(button);
    };
    if (!isContainer(node)) {
      act(T.editValue, editValue);
    }
    if (isContainer(node)) {
      act(T.addChild, addChild);
    }
    if (parent && parent.type === 'object') {
      act(T.renameKey, renameKey);
    }
    if (parent) {
      act(T.duplicate, duplicate);
      if (index > 0) {
        act(T.moveUp, ctx => move(ctx, -1));
      }
      if (index < parent.children.length - 1) {
        act(T.moveDown, ctx => move(ctx, 1));
      }
      act(T.remove, remove);
    }
    const add = (name, text) => {
      const button = el('button', '', name);
      button.addEventListener('click', () => {
        Native.onCopy(text);
        menu.hidden = true;
      });
      menu.append(button);
    };
    add(T.copyValue, textOf(node));
    add(T.copyPath, path);
    if (label !== null) {
      add(T.copyKey, label);
    }
    const close = el('button', '', T.close);
    close.addEventListener('click', () => { menu.hidden = true; });
    menu.append(close);
    menu.hidden = false;
  });
}

function setAll(open) {
  const rows = [...tree.querySelectorAll('.row.parent')];
  if (open && rows.length > AUTO_EXPAND_LIMIT) {
    return;
  }
  if (!open) {
    showTree();
    // Only the top is left open.
    const first = tree.querySelector('.row.parent');
    first?.toggle?.(true);
    return;
  }
  // Opening one level builds the next, so walk until nothing new appears.
  let guard = 0;
  let count = 0;
  while (guard++ < 60) {
    const closed = [...tree.querySelectorAll('.row.parent')].filter(row => row.toggle &&
      row.nextElementSibling.hidden);
    if (!closed.length || count > AUTO_EXPAND_LIMIT) {
      break;
    }
    count += closed.length;
    closed.forEach(row => row.toggle(true));
  }
}

// Changing the tree. The tree is changed in memory and written back as text, so the edit tab and the
// saving go on working on the text alone.

const NUMBER_TEXT = /^-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][-+]?\d+)?$/;
const dlg = {
  box: document.getElementById('dialog'), title: document.getElementById('dlgTitle'),
  keyRow: document.getElementById('keyRow'), keyLabel: document.getElementById('keyLabel'),
  key: document.getElementById('dlgKey'), types: document.getElementById('typeRow'),
  value: document.getElementById('dlgValue'), error: document.getElementById('dlgError'),
  ok: document.getElementById('dlgOk'), cancel: document.getElementById('dlgCancel')
};
let dialogDone = null;

function stringValue(node) {
  try {
    return JSON.parse(node.raw);
  } catch (e) {
    return node.raw;
  }
}

function closeDialog() {
  if (dlg.box.hidden) {
    return;
  }
  dlg.box.hidden = true;
  dialogDone = null;
  Native.onDialog(false);
}

/** Asks for a key and/or a value. done(key, node) is called with what was entered. */
function openDialog({ title, withKey, key = '', keyTaken, withValue, node, done }) {
  let type = node && !isContainer(node) ? node.type : 'string';
  dlg.title.textContent = title;
  dlg.keyLabel.textContent = T.key;
  dlg.keyRow.hidden = !withKey;
  dlg.key.value = key;
  dlg.error.textContent = '';
  dlg.value.value = node && node.type === 'string' ? stringValue(node) : node && node.raw && !isContainer(node) ?
    node.raw : '';
  dlg.types.replaceChildren();
  dlg.types.hidden = !withValue;
  const showType = () => {
    dlg.value.hidden = !withValue || !(type === 'string' || type === 'number');
    for (const button of dlg.types.children) {
      button.classList.toggle('on', button.dataset.type === type);
    }
  };
  if (withValue) {
    for (const name of ['string', 'number', 'true', 'false', 'null', 'object', 'array']) {
      const button = el('button', '', T.types[name]);
      button.dataset.type = name;
      button.addEventListener('click', () => {
        type = name;
        if (type === 'number' && !dlg.value.value.trim()) {
          dlg.value.value = '0';
        }
        dlg.error.textContent = '';
        showType();
        if (!dlg.value.hidden) {
          dlg.value.focus();
        }
      });
      dlg.types.append(button);
    }
  }
  showType();
  dialogDone = () => {
    let newKey = null;
    if (withKey) {
      newKey = dlg.key.value;
      if (keyTaken && keyTaken(newKey)) {
        dlg.error.textContent = T.keyTaken;
        return;
      }
    }
    let newNode = null;
    if (withValue) {
      if (type === 'string') {
        const text = dlg.value.value;
        newNode = node && node.type === 'string' && stringValue(node) === text ? node :
          { type: 'string', raw: JSON.stringify(text) };
      } else if (type === 'number') {
        const text = dlg.value.value.trim();
        if (!NUMBER_TEXT.test(text)) {
          dlg.error.textContent = T.badNumber;
          return;
        }
        newNode = node && node.type === 'number' && node.raw === text ? node : { type: 'number', raw: text };
      } else if (type === 'object' || type === 'array') {
        newNode = node && node.type === type ? node : { type, children: [] };
      } else {
        newNode = { type, raw: type };
      }
    }
    closeDialog();
    done(newKey, newNode);
  };
  dlg.box.hidden = false;
  Native.onDialog(true);
  (withKey ? dlg.key : dlg.value).focus();
  if (withKey) {
    dlg.key.select();
  }
}

dlg.ok.addEventListener('click', () => dialogDone?.());
dlg.cancel.addEventListener('click', closeDialog);
dlg.key.addEventListener('keydown', event => {
  if (event.key === 'Enter') {
    event.preventDefault();
    dialogDone?.();
  }
});

function indentOf(text) {
  if (!text.includes('\n')) {
    return 0;
  }
  const found = /\n( +)\S/.exec(text);
  return found ? Math.min(8, found[1].length) : 2;
}

/** Writes the changed tree back as text and shows it again where it was. */
function commit() {
  const before = textArea.value;
  const text = format(root, indentOf(before)) + (before.endsWith('\n') ? '\n' : '');
  undoStack.push(before);
  if (undoStack.length > 50) {
    undoStack.shift();
  }
  textArea.value = text;
  changed();
  clearTimeout(validateTimer);
  check();
  showTree(true);
}

function undo() {
  const before = undoStack.pop();
  if (before === undefined) {
    return;
  }
  textArea.value = before;
  changed();
  clearTimeout(validateTimer);
  check();
  showTree(true);
}

function updateBar() {
  const show = mode === 'tree' && Boolean(root) && (isDirty || undoStack.length > 0);
  document.getElementById('treeBar').hidden = !show;
  document.getElementById('barUndo').disabled = !undoStack.length;
  document.getElementById('barSave').disabled = !isDirty;
}

function setSlot(parent, index, node) {
  if (!parent) {
    root = node;
  } else if (parent.type === 'object') {
    parent.children[index].node = node;
  } else {
    parent.children[index] = node;
  }
}

function editValue({ parent, index, path, node }) {
  openDialog({
    title: path, withValue: true, node,
    done: (_, newNode) => {
      if (newNode !== node) {
        setSlot(parent, index, newNode);
        commit();
      }
    }
  });
}

function renameKey({ parent, index, path }) {
  const entry = parent.children[index];
  openDialog({
    title: `${path} — ${T.renameTitle}`, withKey: true, key: entry.key,
    keyTaken: key => parent.children.some((child, i) => i !== index && child.key === key),
    done: key => {
      if (key !== entry.key) {
        entry.key = key;
        entry.keyRaw = JSON.stringify(key);
        commit();
      }
    }
  });
}

function addChild({ node, path }) {
  const isObject = node.type === 'object';
  openDialog({
    title: `${path} — ${T.addTitle}`, withKey: isObject, withValue: true, node: { type: 'string', raw: '""' },
    keyTaken: key => isObject && node.children.some(child => child.key === key),
    done: (key, newNode) => {
      if (isObject) {
        node.children.push({ key, keyRaw: JSON.stringify(key), node: newNode });
      } else {
        node.children.push(newNode);
      }
      openPaths.add(path);
      commit();
    }
  });
}

function duplicate({ parent, index }) {
  if (parent.type === 'object') {
    const entry = parent.children[index];
    const copy = structuredClone(entry);
    let key = `${entry.key}_copy`;
    for (let n = 2; parent.children.some(child => child.key === key); n++) {
      key = `${entry.key}_copy${n}`;
    }
    copy.key = key;
    copy.keyRaw = JSON.stringify(key);
    parent.children.splice(index + 1, 0, copy);
  } else {
    parent.children.splice(index + 1, 0, structuredClone(parent.children[index]));
  }
  commit();
}

function move({ parent, index }, delta) {
  const other = index + delta;
  [parent.children[index], parent.children[other]] = [parent.children[other], parent.children[index]];
  commit();
}

function remove({ parent, index }) {
  parent.children.splice(index, 1);
  commit();
}

document.getElementById('barUndo').addEventListener('click', undo);
document.getElementById('barSave').addEventListener('click', () => buttons.save.click());

// Editing.

function check() {
  const text = textArea.value;
  try {
    root = parseJson(text);
    error = null;
  } catch (e) {
    if (!(e instanceof JsonError)) {
      throw e;
    }
    root = null;
    error = e;
  }
  treeIsStale = true;
  if (error) {
    const place = lineColumn(text, error.offset);
    status.className = 'bad';
    status.textContent = `⚠ ${T.bad}: ${place.line}${T.at} ${place.column}${T.col} — ${error.message}`;
    status.onclick = () => goTo(error.offset);
  } else {
    status.className = 'ok';
    status.textContent = `✓ ${T.ok}`;
    status.onclick = null;
  }
  buttons.tidy.disabled = buttons.pack.disabled = Boolean(error);
}

function goTo(offset) {
  textArea.focus();
  textArea.setSelectionRange(offset, Math.min(textArea.value.length, offset + 1));
  const { line } = lineColumn(textArea.value, offset);
  const lineHeight = parseFloat(getComputedStyle(textArea).lineHeight) || size * 1.45;
  textArea.scrollTop = Math.max(0, (line - 4) * lineHeight);
}

function changed() {
  const now = textArea.value !== original;
  if (now !== isDirty) {
    isDirty = now;
    Native.onDirty(isDirty);
  }
  buttons.save.disabled = !isDirty;
  buttons.revert.disabled = !isDirty;
  updateBar();
  clearTimeout(validateTimer);
  validateTimer = setTimeout(check, textArea.value.length > 1_000_000 ? 900 : 250);
}

function setMode(next) {
  if (next === 'tree' && textArea.value) {
    clearTimeout(validateTimer);
    check();
  }
  mode = next;
  tree.hidden = mode !== 'tree';
  editPane.hidden = mode !== 'edit';
  buttons.tree.classList.toggle('on', mode === 'tree');
  buttons.edit.classList.toggle('on', mode === 'edit');
  if (mode === 'tree' && treeIsStale) {
    showTree();
  }
  updateBar();
  Native.onMode(mode);
}

function apply(indent) {
  clearTimeout(validateTimer);
  check();
  if (!root) {
    return;
  }
  textArea.value = format(root, indent) + (indent ? '\n' : '');
  changed();
}

buttons.tree.addEventListener('click', () => setMode('tree'));
buttons.edit.addEventListener('click', () => setMode('edit'));
buttons.tidy.addEventListener('click', () => apply(2));
buttons.pack.addEventListener('click', () => apply(0));
buttons.revert.addEventListener('click', () => {
  undoStack.length = 0;
  textArea.value = original;
  changed();
});
buttons.save.addEventListener('click', () => {
  clearTimeout(validateTimer);
  check();
  if (error) {
    status.textContent = `⚠ ${T.invalidSave}`;
    goTo(error.offset);
    return;
  }
  Native.onSave((hadBom ? '﻿' : '') + textArea.value);
});
textArea.addEventListener('input', changed);
document.addEventListener('click', event => {
  if (!menu.hidden && !menu.contains(event.target)) {
    menu.hidden = true;
  }
}, true);

// Printing: the text of the file, as it stands now, tidied up when it is correct.
const PRINT_LIMIT = 1_500_000;

function preparePrint() {
  clearTimeout(validateTimer);
  if (textArea.value) {
    check();
  }
  let text = root ? format(root, 2) : textArea.value;
  if (text.length > PRINT_LIMIT) {
    text = text.slice(0, PRINT_LIMIT) + '\n…';
  }
  document.getElementById('printArea').textContent = text;
  Native.onPrintReady(false);
}

window.jsonViewerPage = {
  closeDialog,
  preparePrint,
  expandAll() { if (mode === 'tree' && root) { setAll(true); } },
  collapseAll() { if (mode === 'tree' && root) { setAll(false); } },
  showEdit() { setMode('edit'); },
  showTree() { setMode('tree'); },
  sizeBy(delta) {
    size = Math.min(40, Math.max(12, size + delta));
    setSize();
    Native.onSize(size);
  },
  night(enabled) { document.body.classList.toggle('night', enabled); },
  saved(isOk, message) {
    if (isOk) {
      original = textArea.value;
      changed();
      status.className = 'ok';
      status.textContent = `✓ ${T.saved}`;
    } else {
      status.className = 'bad';
      status.textContent = `⚠ ${message}`;
    }
  }
};

function decode(bytes) {
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch (e) {
    // Old files made on Korean systems.
    return new TextDecoder('euc-kr').decode(bytes);
  }
}

async function start() {
  window.jsonViewerPage.night(parameters.get('night') === '1');
  setSize();
  buttons.tree.textContent = T.tree;
  buttons.edit.textContent = T.edit;
  buttons.tidy.textContent = T.tidy;
  buttons.pack.textContent = T.pack;
  buttons.save.textContent = T.save;
  buttons.revert.textContent = T.revert;
  document.getElementById('barUndo').textContent = T.undo;
  document.getElementById('barSave').textContent = T.save;
  document.getElementById('barText').textContent = T.modified;
  dlg.ok.textContent = T.ok;
  dlg.cancel.textContent = T.cancel;
  buttons.save.disabled = buttons.revert.disabled = true;
  Native.onReady();
  try {
    const response = await fetch('document');
    if (!response.ok) {
      throw new Error(`${response.status} ${response.statusText}`);
    }
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (bytes.length > MAX_BYTES) {
      Native.onFailed('big', '');
      return;
    }
    let text = decode(bytes);
    if (text.charCodeAt(0) === 0xFEFF) {
      hadBom = true;
      text = text.slice(1);
    }
    original = text;
    textArea.value = text;
    check();
    setMode(error || parameters.get('mode') === 'edit' ? 'edit' : 'tree');
    Native.onLoaded(error ? 'broken' : 'ok');
  } catch (e) {
    console.warn(e);
    Native.onFailed('error', e?.message ?? String(e));
  }
}

start();
