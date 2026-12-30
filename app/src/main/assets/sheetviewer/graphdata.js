// What a line graph of a sheet needs: which columns hold numbers or times, the points of a
// column, and how to thin out many points. Nothing here needs a page.

const NUMBER = /^[-+]?(\d+\.?\d*|\.\d+)([eE][-+]?\d+)?/;
const GROUPED = /^[-+]?\d{1,3}(,\d{3})+(\.\d+)?$/;
const DATE_TIME =
  /^(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})(?:[ T]+(\d{1,2}):(\d{2})(?::(\d{2})(?:[.,](\d{1,3}))?)?)?$/;
const CLOCK = /^(\d{1,2}):(\d{2})(?::(\d{2})(?:[.,](\d{1,3}))?)?$/;

export const DAY = 86400000;
// Times with a date are milliseconds since 1970, which is far above this; times of a day alone
// are below it.
export const ABSOLUTE = 1e11;

/** A number in a cell, with a unit after it allowed ("12.5 mA"). Null for anything else. */
export function parseNumber(text) {
  const value = String(text ?? '').trim();
  if (!value) {
    return null;
  }
  if (GROUPED.test(value)) {
    return Number(value.replace(/,/g, ''));
  }
  const found = NUMBER.exec(value);
  if (!found) {
    return null;
  }
  const rest = value.slice(found[0].length).trim();
  // "12:30" is a time, "2026-12-06" a date, "1.2.3" is neither a number.
  if (rest && (!/^[^\d\s:.\-/,]{1,5}$/.test(rest))) {
    return null;
  }
  const number = Number(found[0]);
  return Number.isFinite(number) ? number : null;
}

/** A time or date in a cell, as milliseconds. Null for anything else. */
export function parseTime(text) {
  const value = String(text ?? '').trim();
  let found = DATE_TIME.exec(value);
  if (found) {
    const [, year, month, day, hour = '0', minute = '0', second = '0', milli = '0'] = found;
    const time = Date.UTC(Number(year), Number(month) - 1, Number(day), Number(hour),
      Number(minute), Number(second), Number(milli.padEnd(3, '0')));
    return Number.isFinite(time) ? time : null;
  }
  found = CLOCK.exec(value);
  if (found) {
    const [, hour, minute, second = '0', milli = '0'] = found;
    if (Number(minute) > 59 || Number(second) > 59) {
      return null;
    }
    return ((Number(hour) * 60 + Number(minute)) * 60 + Number(second)) * 1000 +
      Number(milli.padEnd(3, '0'));
  }
  return null;
}

const textOf = cell => (cell ? String(cell.value ?? cell.text ?? '') : '');

/**
 * Tells where the numbers are. A first line of words above lines of numbers is the heading.
 * Returns { first, columns: [{ index, name, isNumber, isTime }] }.
 */
export function analyze(rows, rowCount, columnCount) {
  const ratio = row => {
    let numbers = 0;
    let filled = 0;
    for (let column = 0; column < columnCount; column++) {
      const text = textOf(row?.[column]).trim();
      if (text) {
        filled++;
        if (parseNumber(text) !== null || parseTime(text) !== null) {
          numbers++;
        }
      }
    }
    return filled ? numbers / filled : -1;
  };
  // The data begins at the first line that is mostly numbers; the line of words above it, if
  // there is one, is the heading, and lines of words further up (a logger's settings) are left.
  let first = 0;
  let header = -1;
  for (let row = 0; row < Math.min(rowCount, 60); row++) {
    const here = ratio(rows[row]);
    let next = row + 1;
    while (next < rowCount && ratio(rows[next]) < 0) {
      next++;
    }
    // Two lines in a row that look like data; a lone line of a word and a number is a setting.
    if (here >= 0.5 && (next >= rowCount || ratio(rows[next]) >= 0.5)) {
      first = row;
      for (let above = row - 1; above >= 0; above--) {
        const here = ratio(rows[above]);
        if (here >= 0) {
          header = here < 0.5 ? above : -1;
          break;
        }
      }
      break;
    }
  }
  const columns = [];
  for (let column = 0; column < columnCount; column++) {
    let filled = 0;
    let numbers = 0;
    let times = 0;
    const limit = Math.min(rowCount, first + 2000);
    for (let row = first; row < limit; row++) {
      const text = textOf(rows[row]?.[column]).trim();
      if (!text) {
        continue;
      }
      filled++;
      if (parseTime(text) !== null) {
        times++;
      } else if (parseNumber(text) !== null) {
        numbers++;
      }
    }
    const name = header >= 0 ? textOf(rows[header]?.[column]).trim() : '';
    columns.push({
      index: column,
      name: name || `#${column + 1}`,
      isNumber: filled >= 2 && numbers / filled >= 0.6,
      isTime: filled >= 2 && times / filled >= 0.6
    });
  }
  return { first, columns };
}

/**
 * The points of one column against another column, or against the line number where the other
 * is -1. A time with no date that goes back to a smaller number has passed midnight.
 * Returns { xs, ys, n } of typed arrays, with n points in the order of the file.
 */
export function series(rows, first, rowCount, xColumn, yColumn, isTime) {
  const xs = new Float64Array(Math.max(0, rowCount - first));
  const ys = new Float64Array(xs.length);
  let n = 0;
  let days = 0;
  let previous = -Infinity;
  for (let row = first; row < rowCount; row++) {
    const y = parseNumber(textOf(rows[row]?.[yColumn]));
    if (y === null) {
      continue;
    }
    let x = row - first;
    if (xColumn >= 0) {
      const text = textOf(rows[row]?.[xColumn]);
      const value = isTime ? parseTime(text) : parseNumber(text);
      if (value === null) {
        continue;
      }
      x = value;
      if (isTime && value < ABSOLUTE) {
        // Only a time of the day.
        if (x + days * DAY < previous - DAY / 2) {
          days++;
        }
        x += days * DAY;
        previous = x;
      }
    }
    xs[n] = x;
    ys[n] = y;
    n++;
  }
  return { xs, ys, n };
}

/** The first index that is not below x, in points that rise. */
export function lowerBound(xs, n, x) {
  let low = 0;
  let high = n;
  while (low < high) {
    const middle = (low + high) >>> 1;
    if (xs[middle] < x) {
      low = middle + 1;
    } else {
      high = middle;
    }
  }
  return low;
}

/** Whether the points rise (or stay), which the search and the thinning out rely on. */
export function isRising(xs, n) {
  for (let i = 1; i < n; i++) {
    if (xs[i] < xs[i - 1]) {
      return false;
    }
  }
  return true;
}

/**
 * Thins out points between index from and to to about `buckets` pieces, keeping the lowest and
 * the highest of each so that no peak is lost. Returns the indexes to draw, in order.
 */
export function thin(ys, from, to, buckets) {
  const count = to - from;
  if (count <= buckets * 2) {
    const all = new Int32Array(Math.max(0, count));
    for (let i = 0; i < count; i++) {
      all[i] = from + i;
    }
    return all;
  }
  const picked = [];
  for (let bucket = 0; bucket < buckets; bucket++) {
    const start = from + Math.floor(bucket * count / buckets);
    const end = from + Math.floor((bucket + 1) * count / buckets);
    if (end <= start) {
      continue;
    }
    let low = start;
    let high = start;
    for (let i = start + 1; i < end; i++) {
      if (ys[i] < ys[low]) {
        low = i;
      }
      if (ys[i] > ys[high]) {
        high = i;
      }
    }
    if (low === high) {
      picked.push(low);
    } else if (low < high) {
      picked.push(low, high);
    } else {
      picked.push(high, low);
    }
  }
  return Int32Array.from(picked);
}

/** Minimum, maximum, average and number of the points from index from to index to. */
export function statistics(ys, from, to, offset = 0) {
  let min = Infinity;
  let max = -Infinity;
  let sum = 0;
  let count = 0;
  for (let i = from; i < to; i++) {
    const y = ys[i] - offset;
    if (y < min) {
      min = y;
    }
    if (y > max) {
      max = y;
    }
    sum += y;
    count++;
  }
  return count ? { min, max, mean: sum / count, count } : null;
}

/** Round numbers between min and max, about `count` of them. */
export function niceTicks(min, max, count) {
  if (!(max > min)) {
    return [min];
  }
  const rough = (max - min) / Math.max(1, count);
  const power = Math.pow(10, Math.floor(Math.log10(rough)));
  const fraction = rough / power;
  const step = (fraction < 1.5 ? 1 : fraction < 3.5 ? 2 : fraction < 7.5 ? 5 : 10) * power;
  const ticks = [];
  for (let value = Math.ceil(min / step) * step; value <= max + step * 1e-9; value += step) {
    ticks.push(Math.abs(value) < step * 1e-9 ? 0 : Number(value.toPrecision(12)));
  }
  return ticks;
}

const TIME_STEPS = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 15000, 30000,
  60000, 120000, 300000, 600000, 900000, 1800000, 3600000, 7200000, 10800000, 21600000,
  43200000, DAY, 2 * DAY, 7 * DAY, 30 * DAY];

/** Ticks at round times; the step is the first that gives no more than `count` of them. */
export function timeTicks(min, max, count) {
  const step = TIME_STEPS.find(candidate => (max - min) / candidate <= count) ??
    TIME_STEPS[TIME_STEPS.length - 1];
  const ticks = [];
  for (let value = Math.ceil(min / step) * step; value <= max; value += step) {
    ticks.push(value);
  }
  return { ticks, step };
}

const two = value => String(value).padStart(2, '0');

/** A time as text: with the date where the values hold one, milliseconds where they matter. */
export function timeText(value, step, hasDate) {
  const day = Math.floor(value / DAY);
  const inDay = value - day * DAY;
  const hour = Math.floor(inDay / 3600000);
  const minute = Math.floor(inDay / 60000) % 60;
  const second = Math.floor(inDay / 1000) % 60;
  const milli = Math.round(inDay % 1000);
  let clock;
  if (step >= 60000) {
    clock = `${two(hour)}:${two(minute)}`;
  } else if (step >= 1000) {
    clock = `${two(hour)}:${two(minute)}:${two(second)}`;
  } else {
    clock = `${two(hour)}:${two(minute)}:${two(second)}.${String(milli).padStart(3, '0')}`;
  }
  if (!hasDate) {
    return day > 0 ? `+${day}d ${clock}` : clock;
  }
  const date = new Date(value);
  const md = `${two(date.getUTCMonth() + 1)}-${two(date.getUTCDate())}`;
  return step >= DAY ? `${date.getUTCFullYear()}-${md}` : `${md} ${clock}`;
}
