// Opens an EPUB file: the chapters in reading order, the table of contents, and the parts that
// the chapters use (pictures). Only the structure is read here; what a chapter holds is made
// safe by the page.

export class EpubError extends Error {
  constructor(code, message = code) {
    super(message);
    this.code = code;
  }
}

const MAX_PART = 100 * 1024 * 1024;

function entriesOf(bytes) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let end = bytes.length - 22;
  while (end >= 0 && view.getUint32(end, true) !== 0x06054b50) {
    end--;
  }
  if (end < 0) {
    throw new EpubError('damaged');
  }
  const count = view.getUint16(end + 10, true);
  let at = view.getUint32(end + 16, true);
  const entries = new Map();
  const decoder = new TextDecoder();
  for (let index = 0; index < count; index++) {
    if (at + 46 > bytes.length || view.getUint32(at, true) !== 0x02014b50) {
      throw new EpubError('damaged');
    }
    const method = view.getUint16(at + 10, true);
    const size = view.getUint32(at + 20, true);
    const fullSize = view.getUint32(at + 24, true);
    const nameLength = view.getUint16(at + 28, true);
    const skipped = view.getUint16(at + 30, true) + view.getUint16(at + 32, true);
    const local = view.getUint32(at + 42, true);
    const name = decoder.decode(bytes.subarray(at + 46, at + 46 + nameLength));
    entries.set(name.replace(/\\/g, '/'), { method, size, fullSize, local });
    at += 46 + nameLength + skipped;
  }
  return entries;
}

/** Joins a link with the folder of the file it is in, and takes away ./ and ../ */
export function resolve(from, link) {
  let target = link;
  try {
    target = decodeURIComponent(link);
  } catch (e) {
    // It stays as it is.
  }
  const parts = target.startsWith('/') ? [] : from.split('/').slice(0, -1);
  for (const part of target.replace(/^\//, '').split('/')) {
    if (part === '..') {
      parts.pop();
    } else if (part !== '.' && part !== '') {
      parts.push(part);
    }
  }
  return parts.join('/');
}

const xml = text => new DOMParser().parseFromString(text, 'application/xml');
const named = (parent, name) =>
  [...parent.getElementsByTagName('*')].filter(item => item.localName === name);

export async function openEpub(bytes) {
  const entries = entriesOf(bytes);
  const lower = new Map([...entries].map(([name, entry]) => [name.toLowerCase(), name]));
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

  async function read(path) {
    const name = entries.has(path) ? path : lower.get(path.toLowerCase());
    const entry = name && entries.get(name);
    if (!entry) {
      return null;
    }
    if (entry.fullSize > MAX_PART) {
      throw new EpubError('big');
    }
    const start = entry.local + 30 + view.getUint16(entry.local + 26, true) +
      view.getUint16(entry.local + 28, true);
    const data = bytes.subarray(start, start + entry.size);
    if (entry.method === 0) {
      return data;
    }
    if (entry.method !== 8) {
      throw new EpubError('damaged');
    }
    const stream = new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
    return new Uint8Array(await new Response(stream).arrayBuffer());
  }

  const text = async path => {
    const data = await read(path);
    return data ? new TextDecoder().decode(data) : null;
  };

  // Where the book is described.
  const container = await text('META-INF/container.xml');
  if (!container) {
    throw new EpubError('unsupported');
  }
  const rootFile = named(xml(container), 'rootfile')[0]?.getAttribute('full-path');
  const opfText = rootFile && await text(rootFile);
  if (!opfText) {
    throw new EpubError('damaged');
  }
  const opf = xml(opfText);
  if (opf.getElementsByTagName('parsererror').length) {
    throw new EpubError('damaged');
  }
  const title = named(opf, 'title')[0]?.textContent.trim() ?? '';
  const items = new Map();
  for (const item of named(opf, 'item')) {
    items.set(item.getAttribute('id'), {
      path: resolve(rootFile, item.getAttribute('href') ?? ''),
      type: item.getAttribute('media-type') ?? '',
      properties: item.getAttribute('properties') ?? ''
    });
  }
  const spineElement = named(opf, 'spine')[0];
  const spine = named(opf, 'itemref')
    .map(ref => items.get(ref.getAttribute('idref')))
    .filter(item => item && /x?html|xml/.test(item.type));
  if (!spine.length) {
    throw new EpubError('empty');
  }

  // The table of contents: the navigation page of EPUB 3, or the NCX file of EPUB 2.
  const toc = [];
  const navItem = [...items.values()].find(item => item.properties.split(/\s+/).includes('nav'));
  const ncxItem = items.get(spineElement?.getAttribute('toc')) ??
    [...items.values()].find(item => item.type === 'application/x-dtbncx+xml');
  try {
    if (navItem) {
      const page = new DOMParser().parseFromString((await text(navItem.path)) ?? '', 'text/html');
      const nav = [...page.querySelectorAll('nav')].find(item =>
        (item.getAttribute('epub:type') ?? item.getAttribute('type') ?? '').includes('toc')) ??
        page.querySelector('nav');
      const walk = (list, level) => {
        for (const li of list.children) {
          const link = li.querySelector(':scope > a, :scope > span');
          if (link) {
            toc.push({
              title: link.textContent.trim().replace(/\s+/g, ' '),
              href: link.localName === 'a' ? resolve(navItem.path, link.getAttribute('href') ?? '')
                : null,
              fragment: (link.getAttribute('href') ?? '').split('#')[1] ?? '',
              level
            });
          }
          const inner = li.querySelector(':scope > ol, :scope > ul');
          if (inner) {
            walk(inner, level + 1);
          }
        }
      };
      const list = nav?.querySelector('ol, ul');
      if (list) {
        walk(list, 0);
      }
    }
    if (!toc.length && ncxItem) {
      const ncx = xml((await text(ncxItem.path)) ?? '');
      const walk = (parent, level) => {
        for (const point of parent.children) {
          if (point.localName !== 'navPoint') {
            continue;
          }
          const label = named(point, 'text')[0]?.textContent.trim().replace(/\s+/g, ' ') ?? '';
          const source = named(point, 'content')[0]?.getAttribute('src') ?? '';
          toc.push({
            title: label, href: resolve(ncxItem.path, source.split('#')[0]),
            fragment: source.split('#')[1] ?? '', level
          });
          walk(point, level + 1);
        }
      };
      const map = named(ncx, 'navMap')[0];
      if (map) {
        walk(map, 0);
      }
    }
  } catch (e) {
    // A book without a usable table of contents is read by its chapters.
    console.warn(e);
  }
  return { title, spine, toc, read, text };
}
