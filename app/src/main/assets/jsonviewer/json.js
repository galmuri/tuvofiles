// A JSON reader that keeps the text of every number and string as it is written, so that a file
// can be tidied up or packed without a number such as 1.0 or 12345678901234567890 changing.

export class JsonError extends Error {
  constructor(message, offset) {
    super(message);
    this.offset = offset;
  }
}

const WHITE = new Set([' ', '\t', '\n', '\r']);
const NUMBER = /-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][-+]?\d+)?/y;
const MAX_DEPTH = 400;

/**
 * Reads text into { type, raw, start, end, children }:
 * type is object, array, string, number, true, false or null. Children of an object are
 * { key, keyRaw, node }, those of an array are plain nodes.
 */
export function parseJson(text) {
  let at = 0;
  if (text.charCodeAt(0) === 0xFEFF) {
    at = 1;
  }
  const skip = () => {
    while (at < text.length && WHITE.has(text[at])) {
      at++;
    }
  };
  const fail = (message, offset = at) => {
    throw new JsonError(message, offset);
  };
  const readString = () => {
    const start = at;
    at++;
    for (;;) {
      if (at >= text.length) {
        fail('문자열이 닫히지 않았습니다', start);
      }
      const char = text[at];
      if (char === '"') {
        at++;
        break;
      }
      if (char === '\\') {
        const next = text[at + 1];
        if (next === 'u') {
          if (!/^[0-9a-fA-F]{4}$/.test(text.slice(at + 2, at + 6))) {
            fail('\\u 뒤에는 16진수 4자리가 와야 합니다', at);
          }
          at += 6;
        } else if (next !== undefined && '"\\/bfnrt'.includes(next)) {
          at += 2;
        } else {
          fail('알 수 없는 이스케이프 문자입니다', at);
        }
      } else if (char < ' ') {
        fail('문자열 안에 줄바꿈이나 제어 문자를 그대로 쓸 수 없습니다', at);
      } else {
        at++;
      }
    }
    return { start, end: at, raw: text.slice(start, at) };
  };
  const value = depth => {
    if (depth > MAX_DEPTH) {
      fail('너무 깊게 들어 있습니다');
    }
    skip();
    const start = at;
    const char = text[at];
    if (char === '{') {
      at++;
      const children = [];
      skip();
      if (text[at] === '}') {
        at++;
        return { type: 'object', start, end: at, children };
      }
      for (;;) {
        skip();
        if (text[at] !== '"') {
          fail(text[at] === '}' ? '마지막 항목 뒤에 쉼표가 있습니다' : '키는 큰따옴표 문자열이어야 합니다');
        }
        const key = readString();
        skip();
        if (text[at] !== ':') {
          fail(`키 뒤에 ':' 가 필요합니다`);
        }
        at++;
        const node = value(depth + 1);
        children.push({ key: JSON.parse(key.raw), keyRaw: key.raw, node });
        skip();
        if (text[at] === ',') {
          at++;
          continue;
        }
        if (text[at] === '}') {
          at++;
          return { type: 'object', start, end: at, children };
        }
        fail(at >= text.length ? '객체가 닫히지 않았습니다' : `쉼표 또는 '}' 가 필요합니다`);
      }
    }
    if (char === '[') {
      at++;
      const children = [];
      skip();
      if (text[at] === ']') {
        at++;
        return { type: 'array', start, end: at, children };
      }
      for (;;) {
        skip();
        if (text[at] === ']') {
          fail('마지막 항목 뒤에 쉼표가 있습니다');
        }
        children.push(value(depth + 1));
        skip();
        if (text[at] === ',') {
          at++;
          continue;
        }
        if (text[at] === ']') {
          at++;
          return { type: 'array', start, end: at, children };
        }
        fail(at >= text.length ? '배열이 닫히지 않았습니다' : `쉼표 또는 ']' 가 필요합니다`);
      }
    }
    if (char === '"') {
      const string = readString();
      return { type: 'string', start, end: at, raw: string.raw };
    }
    for (const word of ['true', 'false', 'null']) {
      if (text.startsWith(word, at)) {
        at += word.length;
        return { type: word, start, end: at, raw: word };
      }
    }
    NUMBER.lastIndex = at;
    const found = NUMBER.exec(text);
    if (found) {
      at += found[0].length;
      return { type: 'number', start, end: at, raw: found[0] };
    }
    if (at >= text.length) {
      fail('내용이 중간에 끝났습니다');
    }
    if (char === "'") {
      fail("문자열은 작은따옴표가 아니라 큰따옴표(\")로 써야 합니다");
    }
    if (char === '/' || char === '#') {
      fail('JSON에는 주석을 쓸 수 없습니다');
    }
    fail('올바른 값이 아닙니다');
  };
  const root = value(0);
  skip();
  if (at < text.length) {
    fail('값 뒤에 남은 내용이 있습니다');
  }
  return root;
}

/** Line and column (from 1) of an offset in the text. */
export function lineColumn(text, offset) {
  let line = 1;
  let last = -1;
  for (let i = 0; i < offset && i < text.length; i++) {
    if (text[i] === '\n') {
      line++;
      last = i;
    }
  }
  return { line, column: offset - last };
}

/** Writes a tree as text; indent 0 packs it into one line. Numbers and strings stay as read. */
export function format(root, indent) {
  const out = [];
  const pad = level => (indent ? '\n' + ' '.repeat(indent * level) : '');
  const write = (node, level) => {
    if (node.type === 'object' || node.type === 'array') {
      const isObject = node.type === 'object';
      if (!node.children.length) {
        out.push(isObject ? '{}' : '[]');
        return;
      }
      out.push(isObject ? '{' : '[');
      node.children.forEach((child, index) => {
        if (index) {
          out.push(',');
        }
        out.push(pad(level + 1));
        if (isObject) {
          out.push(child.keyRaw, indent ? ': ' : ':');
          write(child.node, level + 1);
        } else {
          write(child, level + 1);
        }
      });
      out.push(pad(level), isObject ? '}' : ']');
    } else {
      out.push(node.raw);
    }
  };
  write(root, 0);
  return out.join('');
}
