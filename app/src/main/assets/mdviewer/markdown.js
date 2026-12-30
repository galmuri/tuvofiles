// A small reader of Markdown: the parts of CommonMark and GitHub's tables and task lists that
// notes and READMEs use. Everything that comes from the file is escaped.

const escapes = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' };

export function escapeHtml(text) {
  return text.replace(/[&<>"]/g, c => escapes[c]);
}

function safeUrl(url) {
  const trimmed = url.trim();
  return /^(https?:|mailto:|#|[^:]*$)/i.test(trimmed) ? escapeHtml(trimmed) : '';
}

function slug(text) {
  return text.toLowerCase().replace(/<[^>]*>/g, '').replace(/[^\p{L}\p{N}\s-]/gu, '').trim().replace(/\s+/g, '-');
}

/** The parts of a line of text: spans of code are kept apart so that nothing is changed in them. */
export function inline(text) {
  const codes = [];
  let out = text.replace(/(`+)([\s\S]*?[^`])\1(?!`)/g, (_, ticks, code) => {
    codes.push(`<code>${escapeHtml(code.replace(/^ (.*) $/, '$1'))}</code>`);
    return `\u0000${codes.length - 1}\u0000`;
  });
  // Backslash escapes are put aside as well.
  const literals = [];
  out = out.replace(/\\([\\`*_{}\[\]()#+\-.!|~>])/g, (_, c) => {
    literals.push(escapeHtml(c));
    return `\u0001${literals.length - 1}\u0001`;
  });
  out = escapeHtml(out);
  out = out.replace(/!\[([^\]]*)\]\(([^)\s]*)(?:\s+&quot;[^)]*&quot;)?\)/g, (_, alt) =>
    `<span class="alt">[${alt || 'image'}]</span>`);
  out = out.replace(/\[([^\]]+)\]\(([^)\s]*)(?:\s+&quot;[^)]*&quot;)?\)/g, (_, label, url) => {
    const safe = safeUrl(url.replace(/&amp;/g, '&'));
    return safe ? `<a href="${safe}">${label}</a>` : label;
  });
  out = out.replace(/&lt;(https?:\/\/[^\s&]+)&gt;/g, '<a href="$1">$1</a>');
  out = out.replace(/(^|[\s(])(https?:\/\/[^\s<)]+[^\s<).,;:!?])/g, '$1<a href="$2">$2</a>');
  out = out.replace(/(\*\*|__)(?=\S)([\s\S]*?\S)\1/g, '<strong>$2</strong>');
  out = out.replace(/(\*|_)(?=\S)([\s\S]*?\S)\1/g, (m, mark, body, offset, whole) =>
    mark === '_' && /\w/.test(whole[offset - 1] ?? '') ? m : `<em>${body}</em>`);
  out = out.replace(/~~(?=\S)([\s\S]*?\S)~~/g, '<del>$1</del>');
  out = out.replace(/ {2,}\n/g, '<br>').replace(/\\\n/g, '<br>');
  out = out.replace(/\u0001(\d+)\u0001/g, (_, i) => literals[i]);
  return out.replace(/\u0000(\d+)\u0000/g, (_, i) => codes[i]);
}

const isBlank = line => /^\s*$/.test(line);
const fence = /^ {0,3}(`{3,}|~{3,})\s*([^`\s]*)/;
const heading = /^ {0,3}(#{1,6})\s+(.*?)(?:\s+#+)?\s*$/;
const rule = /^ {0,3}([-*_])(?:\s*\1){2,}\s*$/;
const item = /^(\s*)([-*+]|\d{1,9}[.)])\s+(.*)$/;
const quote = /^ {0,3}>\s?(.*)$/;

function cells(line) {
  let text = line.trim();
  if (text.startsWith('|')) text = text.slice(1);
  if (text.endsWith('|') && !text.endsWith('\\|')) text = text.slice(0, -1);
  return text.split(/(?<!\\)\|/).map(c => c.trim().replace(/\\\|/g, '|'));
}

const isTableRule = line => /^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$/.test(line) && line.includes('-');

function startsBlock(line) {
  return fence.test(line) || heading.test(line) || rule.test(line) || quote.test(line) || item.test(line);
}

export function render(source) {
  const lines = source.replace(/\r\n?/g, '\n').replace(/^﻿/, '').split('\n');
  const headings = [];
  const html = blocks(lines, headings);
  return html;
}

function blocks(lines, headings) {
  let out = '';
  let i = 0;
  const used = new Map();
  const unique = text => {
    const base = slug(text) || 'section';
    const count = used.get(base) ?? 0;
    used.set(base, count + 1);
    return count ? `${base}-${count}` : base;
  };
  while (i < lines.length) {
    const line = lines[i];
    if (isBlank(line)) { i++; continue; }
    let m = line.match(fence);
    if (m) {
      const mark = m[1];
      const body = [];
      i++;
      while (i < lines.length && !new RegExp(`^ {0,3}${mark[0]}{${mark.length},}\\s*$`).test(lines[i])) body.push(lines[i++]);
      i++;
      out += `<pre><code>${escapeHtml(body.join('\n'))}</code></pre>`;
      continue;
    }
    if (/^( {4}|\t)/.test(line)) {
      const body = [];
      while (i < lines.length && (/^( {4}|\t)/.test(lines[i]) || (isBlank(lines[i]) && /^( {4}|\t)/.test(lines[i + 1] ?? '')))) {
        body.push(lines[i++].replace(/^( {4}|\t)/, ''));
      }
      out += `<pre><code>${escapeHtml(body.join('\n'))}</code></pre>`;
      continue;
    }
    m = line.match(heading);
    if (m) {
      const text = inline(m[2]);
      out += `<h${m[1].length} id="${unique(m[2])}">${text}</h${m[1].length}>`;
      i++;
      continue;
    }
    if (rule.test(line)) { out += '<hr>'; i++; continue; }
    // A heading drawn with a line under it.
    if (!isBlank(lines[i + 1] ?? '') && /^ {0,3}(=+|-+)\s*$/.test(lines[i + 1] ?? '') && !item.test(line) && !quote.test(line)) {
      const level = lines[i + 1].trim()[0] === '=' ? 1 : 2;
      out += `<h${level} id="${unique(line)}">${inline(line.trim())}</h${level}>`;
      i += 2;
      continue;
    }
    if (quote.test(line)) {
      const body = [];
      while (i < lines.length && !isBlank(lines[i]) && (quote.test(lines[i]) || !startsBlock(lines[i]))) {
        body.push(lines[i].replace(/^ {0,3}>\s?/, ''));
        i++;
      }
      out += `<blockquote>${blocks(body, headings)}</blockquote>`;
      continue;
    }
    if (line.includes('|') && isTableRule(lines[i + 1] ?? '') && cells(line).length === cells(lines[i + 1]).length) {
      const head = cells(line);
      const align = cells(lines[i + 1]).map(c => c.startsWith(':') && c.endsWith(':') ? 'center' : c.endsWith(':') ? 'right' : c.startsWith(':') ? 'left' : '');
      i += 2;
      const rows = [];
      while (i < lines.length && !isBlank(lines[i]) && lines[i].includes('|')) rows.push(cells(lines[i++]));
      const cell = (tag, text, n) => `<${tag}${align[n] ? ` style="text-align:${align[n]}"` : ''}>${inline(text ?? '')}</${tag}>`;
      out += `<div class="wide"><table><thead><tr>${head.map((c, n) => cell('th', c, n)).join('')}</tr></thead><tbody>${rows.map(r => `<tr>${head.map((_, n) => cell('td', r[n], n)).join('')}</tr>`).join('')}</tbody></table></div>`;
      continue;
    }
    if (item.test(line)) {
      const [html, next] = list(lines, i, headings);
      out += html;
      i = next;
      continue;
    }
    const body = [];
    while (i < lines.length && !isBlank(lines[i]) && (body.length === 0 || !startsBlock(lines[i]))) body.push(lines[i++].replace(/^\s+/, ''));
    out += `<p>${inline(body.join('\n')).replace(/\n/g, ' ')}</p>`;
  }
  return out;
}

function list(lines, start, headings) {
  const first = lines[start].match(item);
  const base = first[1].length;
  const ordered = /\d/.test(first[2]);
  const number = ordered ? parseInt(first[2], 10) : 1;
  const items = [];
  let i = start;
  while (i < lines.length) {
    const m = lines[i].match(item);
    if (!m || m[1].length !== base || /\d/.test(m[2]) !== ordered) break;
    const body = [m[3]];
    i++;
    // Lines that belong to the item: indented more, or text that goes on.
    while (i < lines.length) {
      const next = lines[i];
      if (isBlank(next)) {
        const after = lines.slice(i + 1).find(l => !isBlank(l));
        if (after !== undefined && /^\s+\S/.test(after) && after.search(/\S/) > base) { body.push(''); i++; continue; }
        break;
      }
      const indent = next.search(/\S/);
      if (indent > base) { body.push(next.slice(Math.min(indent, base + 2))); i++; continue; }
      if (item.test(next) || startsBlock(next)) break;
      body.push(next.trim());
      i++;
    }
    items.push(body);
    while (i < lines.length && isBlank(lines[i]) && item.test(lines[i + 1] ?? '') && (lines[i + 1].match(item)[1].length === base)) i++;
  }
  const tag = ordered ? 'ol' : 'ul';
  const html = items.map(body => {
    let text = body[0];
    let task = '';
    const t = text.match(/^\[([ xX])\]\s+(.*)$/);
    if (t) {
      task = `<input type="checkbox" disabled${t[1] === ' ' ? '' : ' checked'}>`;
      text = t[2];
    }
    const rest = body.slice(1);
    const inner = rest.length ? blocks([text, ...rest], headings) : null;
    // A single paragraph needs no paragraph around it.
    const content = inner === null ? inline(text) : inner.replace(/^<p>([\s\S]*?)<\/p>/, '$1');
    return `<li${t ? ' class="task"' : ''}>${task}${content}</li>`;
  }).join('');
  return [`<${tag}${ordered && number !== 1 ? ` start="${number}"` : ''}>${html}</${tag}>`, i];
}
