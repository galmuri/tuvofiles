// Shows a number of a spreadsheet the way its number format says.

// The formats that files don't spell out, with the ones of Korean Excel.
export const BUILT_IN = {
  0: 'General', 1: '0', 2: '0.00', 3: '#,##0', 4: '#,##0.00',
  5: '"₩"#,##0;-"₩"#,##0', 6: '"₩"#,##0;[Red]-"₩"#,##0',
  7: '"₩"#,##0.00;-"₩"#,##0.00', 8: '"₩"#,##0.00;[Red]-"₩"#,##0.00',
  9: '0%', 10: '0.00%', 11: '0.00E+00', 12: '# ?/?', 13: '# ??/??',
  14: 'yyyy-mm-dd', 15: 'd-mmm-yy', 16: 'd-mmm', 17: 'mmm-yy', 18: 'h:mm AM/PM',
  19: 'h:mm:ss AM/PM', 20: 'h:mm', 21: 'h:mm:ss', 22: 'yyyy-mm-dd h:mm',
  27: 'yyyy"年" mm"月" dd"日"', 28: 'mm-dd', 29: 'mm-dd', 30: 'mm-dd-yy',
  31: 'yyyy"년" mm"월" dd"일"', 32: 'h"시" mm"분"', 33: 'h"시" mm"분" ss"초"',
  34: 'yyyy-mm-dd', 35: 'yyyy-mm-dd', 36: 'yyyy"年" mm"月" dd"日"',
  37: '#,##0;-#,##0', 38: '#,##0;[Red]-#,##0', 39: '#,##0.00;-#,##0.00',
  40: '#,##0.00;[Red]-#,##0.00',
  41: '_-* #,##0_-;-* #,##0_-;_-* "-"_-;_-@_-',
  42: '_-"₩"* #,##0_-;-"₩"* #,##0_-;_-"₩"* "-"_-;_-@_-',
  43: '_-* #,##0.00_-;-* #,##0.00_-;_-* "-"??_-;_-@_-',
  44: '_-"₩"* #,##0.00_-;-"₩"* #,##0.00_-;_-"₩"* "-"??_-;_-@_-',
  45: 'mm:ss', 46: '[h]:mm:ss', 47: 'mm:ss.0', 48: '##0.0E+0', 49: '@',
  50: 'yyyy"年" mm"月" dd"日"', 51: 'mm-dd', 52: 'yyyy-mm-dd', 53: 'yyyy-mm-dd', 54: 'mm-dd',
  55: 'yyyy-mm-dd', 56: 'yyyy-mm-dd', 57: 'yyyy"年" mm"月" dd"日"', 58: 'mm-dd'
};

const COLORS = {
  black: '#000000', blue: '#0000ff', cyan: '#00a0a0', green: '#008000', magenta: '#c000c0',
  red: '#d00000', white: '#ffffff', yellow: '#a08000'
};

export function general(value) {
  if (!Number.isFinite(value)) {
    return String(value);
  }
  // Long numbers such as order numbers are more use in full than as powers of ten.
  if (Number.isInteger(value) && Math.abs(value) < 1e15) {
    return String(value);
  }
  const rounded = Number(value.toPrecision(11));
  const text = String(rounded);
  return text.includes('e') ? text.replace('e', 'E') : text;
}

// A format as a list of what it is made of.
function tokensOf(section) {
  const tokens = [];
  let color = null;
  let condition = null;
  for (let i = 0; i < section.length; i++) {
    const letter = section[i];
    if (letter === '"') {
      const end = section.indexOf('"', i + 1);
      tokens.push({ text: section.slice(i + 1, end < 0 ? section.length : end) });
      i = end < 0 ? section.length : end;
    } else if (letter === '\\' || letter === '!') {
      tokens.push({ text: section[++i] ?? '' });
    } else if (letter === '_') {
      i++;
      tokens.push({ text: ' ' });
    } else if (letter === '*') {
      // Fills the width of the cell.
      i++;
      tokens.push({ text: ' ' });
    } else if (letter === '[') {
      const end = section.indexOf(']', i);
      const inside = section.slice(i + 1, end < 0 ? section.length : end);
      i = end < 0 ? section.length : end;
      const compared = /^(<=|>=|<>|=|<|>)(-?[\d.]+)$/.exec(inside);
      if (/^(h+|m+|s+)$/i.test(inside)) {
        tokens.push({ elapsed: inside[0].toLowerCase(), length: inside.length });
      } else if (inside.startsWith('$')) {
        const symbol = inside.slice(1).split('-')[0];
        if (symbol) {
          tokens.push({ text: symbol });
        }
      } else if (compared) {
        condition = [compared[1], Number(compared[2])];
      } else if (COLORS[inside.toLowerCase()]) {
        color = COLORS[inside.toLowerCase()];
      }
    } else if (/^general/i.test(section.slice(i, i + 7)) ||
        section.slice(i, i + 5) === 'G/표준') {
      tokens.push({ general: true });
      i += section.slice(i, i + 5) === 'G/표준' ? 4 : 6;
    } else if (/^(AM\/PM|A\/P|오전\/오후)/i.test(section.slice(i, i + 5))) {
      const found = /^(AM\/PM|A\/P|오전\/오후)/i.exec(section.slice(i, i + 5))[0];
      tokens.push({ half: true });
      i += found.length - 1;
    } else {
      tokens.push({ code: letter });
    }
  }
  return { tokens, color, condition };
}

function sectionsOf(format) {
  const sections = [''];
  for (let i = 0; i < format.length; i++) {
    const letter = format[i];
    if (letter === ';') {
      sections.push('');
      continue;
    }
    let end = i;
    if (letter === '"' || letter === '[') {
      const found = format.indexOf(letter === '"' ? '"' : ']', i + 1);
      end = found < 0 ? format.length - 1 : found;
    } else if (letter === '\\' || letter === '_' || letter === '*' || letter === '!') {
      end = i + 1;
    }
    sections[sections.length - 1] += format.slice(i, end + 1);
    i = end;
  }
  return sections;
}

const cache = new Map();

function parsed(format) {
  let value = cache.get(format);
  if (!value) {
    value = sectionsOf(format).map(tokensOf);
    cache.set(format, value);
  }
  return value;
}

function isDate(tokens) {
  return tokens.some(token => token.elapsed || token.half ||
    (token.code && /[ymdhs]/i.test(token.code)));
}

export function isDateFormat(format) {
  return format !== 'General' && isDate(parsed(format)[0].tokens);
}

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August',
  'September', 'October', 'November', 'December'];
const DAYS = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];
const KOREAN_DAYS = ['일', '월', '화', '수', '목', '금', '토'];

function formatDate(value, tokens, date1904) {
  if (value < 0 || value > 2958465) {
    return '########';
  }
  // Letters that follow each other make one part, such as "yyyy".
  const parts = [];
  for (const token of tokens) {
    const code = token.code?.toLowerCase();
    const last = parts[parts.length - 1];
    if (code && /[ymdhsa]/.test(code)) {
      if (last?.letter === code) {
        last.length++;
      } else {
        parts.push({ letter: code, length: 1 });
      }
    } else if (code === '.' && last?.letter === 's') {
      parts.push({ fraction: 0 });
    } else if (code === '0' && last && last.fraction !== undefined) {
      last.fraction++;
    } else {
      parts.push(token.code ? { text: token.code } : token);
    }
  }
  // "m" next to hours or seconds means minutes.
  const timed = parts.filter(part => part.letter || part.elapsed);
  timed.forEach((part, index) => {
    if (part.letter === 'm' && part.length <= 2) {
      const before = timed[index - 1];
      const after = timed[index + 1];
      if (before?.letter === 'h' || before?.elapsed === 'h' || after?.letter === 's') {
        part.letter = 'minute';
      }
    }
  });
  const digits = parts.find(part => part.fraction !== undefined)?.fraction ?? 0;
  const scale = 10 ** digits;
  const total = Math.round(value * 86400 * scale) / scale;
  const days = Math.floor(total / 86400);
  const seconds = total - days * 86400;
  const date = new Date(Date.UTC(1899, 11, 30) + (days + (date1904 ? 1462 : 0)) * 86400000);
  const hour = Math.floor(seconds / 3600);
  const minute = Math.floor(seconds / 60) % 60;
  const second = Math.floor(seconds) % 60;
  const isHalf = parts.some(part => part.half);
  const two = (number, length) => String(number).padStart(Math.min(length, 2), '0');
  return parts.map(part => {
    if (part.text !== undefined) {
      return part.text;
    }
    if (part.half) {
      return hour < 12 ? '오전' : '오후';
    }
    if (part.elapsed) {
      const unit = { h: 3600, m: 60, s: 1 }[part.elapsed];
      return String(Math.floor(total / unit)).padStart(part.length, '0');
    }
    if (part.fraction !== undefined) {
      return part.fraction ?
        '.' + String(Math.round((seconds % 1) * scale)).padStart(part.fraction, '0') : '.';
    }
    const length = part.length;
    switch (part.letter) {
      case 'y':
        return length > 2 ? String(date.getUTCFullYear()) :
          two(date.getUTCFullYear() % 100, 2);
      case 'm':
        if (length > 4) {
          return MONTHS[date.getUTCMonth()][0];
        }
        if (length > 2) {
          return length === 3 ? MONTHS[date.getUTCMonth()].slice(0, 3) :
            MONTHS[date.getUTCMonth()];
        }
        return two(date.getUTCMonth() + 1, length);
      case 'd':
        if (length > 2) {
          return length === 3 ? DAYS[date.getUTCDay()].slice(0, 3) : DAYS[date.getUTCDay()];
        }
        return two(date.getUTCDate(), length);
      case 'a':
        if (length < 3) {
          return 'a'.repeat(length);
        }
        return KOREAN_DAYS[date.getUTCDay()] + (length > 3 ? '요일' : '');
      case 'h':
        return two(isHalf ? (hour % 12 || 12) : hour, length);
      case 'minute':
        return two(minute, length);
      default:
        return two(second, length);
    }
  }).join('');
}

function round(value, digits) {
  // Rounds halves up as they are written, which toFixed alone doesn't do.
  const shifted = Math.round(Number(`${value}e${digits}`));
  const result = Number(`${shifted}e-${digits}`);
  return Number.isFinite(result) ? result : value;
}

function formatNumber(value, tokens) {
  const isHolder = token => token.code === '0' || token.code === '#' || token.code === '?';
  const first = tokens.findIndex(token => isHolder(token) ||
    (token.code === '.' && tokens.some(isHolder)));
  const literal = token => token.general ? general(value) : token.text ?? token.code ?? '';
  const percents = tokens.filter(token => token.code === '%').length;
  value *= 100 ** percents;
  if (first < 0) {
    return tokens.map(literal).join('');
  }
  let last = first;
  tokens.forEach((token, index) => {
    if (isHolder(token)) {
      last = index;
    }
  });
  const prefix = tokens.slice(0, first).map(literal).join('');
  let end = last + 1;
  while (tokens[end]?.code === ',') {
    value /= 1000;
    end++;
  }
  const suffix = tokens.slice(end).map(literal).join('');
  const body = tokens.slice(first, last + 1);

  const slash = body.findIndex(token => token.code === '/');
  if (slash >= 0) {
    // A fraction such as "# ?/?".
    const places = body.length - slash - 1;
    const limit = 10 ** places - 1;
    const hasWhole = body.slice(0, slash).some(token => token.text === ' ' || token.code === ' ');
    const whole = hasWhole ? Math.floor(value) : 0;
    const rest = value - whole;
    let best = [Math.round(rest), 1];
    for (let below = 2; below <= limit; below++) {
      const above = Math.round(rest * below);
      if (Math.abs(rest - above / below) < Math.abs(rest - best[0] / best[1]) - 1e-12) {
        best = [above, below];
      }
    }
    const text = best[0] === 0 ? '' : `${best[0]}/${best[1]}`;
    const shown = hasWhole ? [whole || (text ? '' : 0), text].filter(x => x !== '').join(' ')
      : text || '0';
    return prefix + shown + suffix;
  }

  const e = body.findIndex(token => token.code === 'E' || token.code === 'e');
  if (e >= 0) {
    const mantissa = body.slice(0, e);
    const point = mantissa.findIndex(token => token.code === '.');
    const decimals = point < 0 ? 0 : mantissa.slice(point).filter(isHolder).length;
    const whole = Math.max(1, (point < 0 ? mantissa : mantissa.slice(0, point))
      .filter(isHolder).length);
    let exponent = value === 0 ? 0 : Math.floor(Math.log10(value) / whole) * whole;
    let number = round(value / 10 ** exponent, decimals);
    if (number >= 10 ** whole) {
      exponent += whole;
      number = round(value / 10 ** exponent, decimals);
    }
    const width = body.slice(e).filter(isHolder).length;
    return prefix + number.toFixed(decimals) + 'E' + (exponent < 0 ? '-' : '+') +
      String(Math.abs(exponent)).padStart(width, '0') + suffix;
  }

  const point = body.findIndex(token => token.code === '.');
  const above = point < 0 ? body : body.slice(0, point);
  const below = point < 0 ? [] : body.slice(point + 1);
  const decimals = Math.min(below.filter(isHolder).length, 20);
  const needed = below.filter(token => token.code === '0').length;
  const rounded = round(value, decimals);
  let [integer, fraction = ''] = rounded < 1e21 ? rounded.toFixed(decimals).split('.')
    : [general(rounded)];
  while (fraction.length > needed && fraction.endsWith('0')) {
    fraction = fraction.slice(0, -1);
  }
  const grouped = above.some(token => token.code === ',');
  if (integer === '0' && !above.some(token => token.code === '0')) {
    integer = '';
  }
  // The digits go into the places from the right, between whatever else stands there.
  const places = above.filter(token => token.code !== ',');
  let left = places.filter(isHolder).length;
  let digits = integer;
  let written = '';
  let count = 0;
  const put = digit => {
    if (grouped && count && count % 3 === 0 && digit !== ' ') {
      written = ',' + written;
    }
    written = digit + written;
    count++;
  };
  for (let index = places.length - 1; index >= 0; index--) {
    const token = places[index];
    if (!isHolder(token)) {
      if (digits || places.slice(0, index).some(other => other.code === '0')) {
        written = literal(token) + written;
      }
      continue;
    }
    left--;
    if (digits) {
      put(digits.slice(-1));
      digits = digits.slice(0, -1);
    } else if (token.code === '0') {
      put('0');
    } else if (token.code === '?') {
      written = ' ' + written;
    }
    if (left === 0) {
      while (digits) {
        put(digits.slice(-1));
        digits = digits.slice(0, -1);
      }
    }
  }
  const tail = below.filter(token => !isHolder(token)).map(literal).join('');
  return prefix + written + (point >= 0 && (fraction || needed) ? '.' + fraction : '') + tail +
    suffix;
}

/** Returns the text, and the color if the format asks for one. */
export function formatValue(value, format, date1904 = false) {
  if (!format || format === 'General' || format === '@') {
    return { text: general(value), color: null };
  }
  const sections = parsed(format);
  let section = sections[0];
  let isSigned = true;
  if (sections.some(part => part.condition)) {
    const holds = ([how, limit]) => ({
      '<': value < limit, '>': value > limit, '=': value === limit, '<=': value <= limit,
      '>=': value >= limit, '<>': value !== limit
    })[how];
    section = sections.find(part => part.condition && holds(part.condition)) ??
      sections.find((part, index) => index < 3 && !part.condition) ?? sections[0];
  } else if (value < 0 && sections.length > 1) {
    section = sections[1];
    isSigned = false;
  } else if (value === 0 && sections.length > 2) {
    section = sections[2];
  }
  const { tokens, color } = section;
  if (isDate(tokens)) {
    return { text: formatDate(value, tokens, date1904), color };
  }
  if (tokens.some(token => token.general)) {
    const text = tokens.map(token => token.general ?
      general(isSigned ? value : Math.abs(value)) : token.text ?? token.code ?? '').join('');
    return { text, color };
  }
  const text = formatNumber(Math.abs(value), tokens);
  const needsSign = isSigned && value < 0 && /[1-9]/.test(text);
  return { text: needsSign ? '-' + text : text, color };
}
