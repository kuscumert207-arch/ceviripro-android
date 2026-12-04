/**
 * ÇeviriPro Android WebView Tam Sayfa DOM Çeviri Motoru (v1.1.4 React-Güvenli Mimari)
 * Android Kotlin TranslationEngine ile window.CeviriAndroidBridge üzerinden doğrudan haberleşir.
 */
(function () {
  if (window.__CeviriMobileDOM) return;

  // Stil enjekte et
  if (!document.getElementById('cp-mobile-style')) {
    const st = document.createElement('style');
    st.id = 'cp-mobile-style';
    st.textContent = `
      .cp-orig-hidden { display: none !important; }
      .cp-tr-view { display: inline !important; font: inherit !important; color: inherit !important; line-height: inherit !important; white-space: inherit !important; }
      .cp-bilingual-block {
        display: block !important;
        margin-top: 6px !important;
        padding: 5px 10px !important;
        border-left: 3px solid #2563eb !important;
        background: rgba(37, 99, 235, 0.10) !important;
        border-radius: 0 6px 6px 0 !important;
        font-size: 0.94em !important;
        line-height: 1.5 !important;
        white-space: pre-line !important;
      }
      .cp-bilingual-inline { display: inline !important; margin-left: 5px !important; color: #38bdf8 !important; font-weight: 500 !important; }
    `;
    document.head.appendChild(st);
  }

  // Native bridge callback yöneticisi
  let nextReqId = 1;
  const pendingCalls = new Map();

  window.__CeviriNativeCallback = function (reqId, ok, payloadJson, errMsg) {
    const entry = pendingCalls.get(reqId);
    if (!entry) return;
    pendingCalls.delete(reqId);
    if (ok) {
      try {
        entry.resolve(JSON.parse(payloadJson));
      } catch (e) {
        entry.reject(e);
      }
    } else {
      entry.reject(new Error(errMsg || 'Çeviri hatası'));
    }
  };

  function callNativeTranslate(items) {
    return new Promise((resolve, reject) => {
      const reqId = nextReqId++;
      pendingCalls.set(reqId, { resolve, reject });
      try {
        window.CeviriAndroidBridge.translateBatch(reqId, JSON.stringify(items));
      } catch (e) {
        pendingCalls.delete(reqId);
        reject(e);
      }
    });
  }

  const SKIP_TAGS = new Set([
    'SCRIPT', 'STYLE', 'NOSCRIPT', 'IFRAME', 'OBJECT', 'EMBED', 'APPLET',
    'SVG', 'MATH', 'CANVAS', 'VIDEO', 'AUDIO', 'SOURCE', 'TRACK',
    'CODE', 'PRE', 'KBD', 'SAMP', 'VAR', 'TEXTAREA', 'SELECT', 'OPTION',
    'HEAD', 'META', 'LINK', 'TITLE', 'BASE', 'TEMPLATE', 'SLOT', 'IMG', 'BR', 'HR', 'WBR', 'TIME'
  ]);
  const INLINE_TAGS = new Set([
    'A', 'ABBR', 'B', 'BDI', 'BDO', 'BIG', 'CITE', 'DATA', 'DEL', 'DFN',
    'EM', 'FONT', 'I', 'INS', 'MARK', 'Q', 'S', 'SMALL', 'SPAN', 'STRIKE', 'STRONG', 'SUB', 'SUP', 'U'
  ]);
  const BLOCK_TAGS = new Set([
    'P', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'LI', 'TD', 'TH', 'BLOCKQUOTE',
    'FIGCAPTION', 'DT', 'DD', 'CAPTION', 'LEGEND', 'SUMMARY', 'LABEL', 'BUTTON', 'A', 'DIV', 'SPAN', 'ARTICLE', 'SECTION'
  ]);
  const NO_TRANSLATE_INLINE = new Set(['CODE', 'KBD', 'SAMP', 'VAR', 'TIME']);
  const EXCLUDED_SELECTOR = '.cp-bilingual-tr, .cp-tr-view, [translate="no"], .notranslate, [data-testid="User-Name"], [data-testid="UserName"], [data-testid="User-Names"], .username, .author-name';
  const TR_STOPS = new Set(['ve', 'bir', 'bu', 'da', 'de', 'için', 'ile', 'ama', 'olarak', 'gibi', 'daha', 'çok', 'her', 'kadar', 'sonra', 'önce', 'var', 'yok', 'olan', 'değil', 'nasıl', 'neden', 'tüm', 'çünkü', 'sadece']);

  function isLikelyTr(text) {
    if (!text || text.length < 4) return false;
    if (/[\u0400-\u04FF\u0600-\u06FF\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF\u0370-\u03FF]/.test(text)) return false;
    const words = text.toLocaleLowerCase('tr-TR').replace(/[^a-zçğıöşü\s]/g, ' ').split(/\s+/).filter(w => w.length >= 2);
    if (!words.length) return false;
    const uniq = (text.match(/[ğĞşŞıİ]/g) || []).length;
    let stops = 0;
    for (const w of words) if (TR_STOPS.has(w)) stops++;
    if (words.length <= 4) return uniq >= 1 && !/\b(the|and|for|with|from|this|that|your|are)\b/i.test(text);
    return (uniq >= 2 && stops >= 1) || stops / words.length >= 0.22;
  }

  function escapeHtml(s) {
    return String(s || '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }

  function isHandleOrMetric(str) {
    const t = String(str || '').trim();
    if (!t) return true;
    if (/^(@|#)[A-Za-z0-9_.-]+$/.test(t)) return true;
    if (/^https?:\/\/\S+$/i.test(t)) return true;
    if (/^\d+(?:[.,]\d+)?\s*(s|sn|m|dk|h|sa|d|g|w|wk|mo|y|yr|k|m|b|pt|pts|px|ms)?$/i.test(t)) return true;
    return false;
  }

  function hasMeaningfulText(s) {
    const t = String(s || '').trim();
    if (t.length < 2 || isHandleOrMetric(t)) return false;
    return /\p{L}/u.test(t);
  }

  function isExcluded(el) {
    if (!el || el.nodeType !== 1) return true;
    if (SKIP_TAGS.has(el.tagName)) return true;
    if (el.closest(EXCLUDED_SELECTOR)) return true;
    if (el.isContentEditable) return true;
    return false;
  }

  class MobileDOMTranslator {
    constructor() {
      this.active = false;
      this.displayMode = 'replace';
      this.records = new Map();
      this.queued = new WeakSet();
      this.inFlight = new WeakSet();
      this.highQ = [];
      this.lowQ = [];
      this.activeReqs = 0;
      this.isMutating = false;
      this.io = null;
      this.mo = null;
      this.moTimer = null;
      this.dirtyBlocks = new Set();
      this.addedRoots = new Set();
    }

    flushSelf() {
      try { this.mo?.takeRecords(); } catch {}
    }

    extractOrig(node) {
      if (!node) return '';
      if (node.nodeType === 3) return (node.nodeValue || '').trim();
      let s = '';
      for (const c of node.childNodes) {
        if (c.nodeType === 3) s += c.nodeValue || '';
        else if (c.nodeType === 1 && !c.classList?.contains('cp-tr-view') && !c.classList?.contains('cp-bilingual-tr')) {
          s += c.textContent || '';
        }
      }
      return s.replace(/\s+/g, ' ').trim();
    }

    start(mode) {
      this.displayMode = mode || 'replace';
      if (this.active) {
        this.restore();
        return false;
      }
      this.active = true;
      this.setupObservers();
      this.scanRoot(document.body);
      this.drain();
      return true;
    }

    restore() {
      this.active = false;
      if (this.io) { this.io.disconnect(); this.io = null; }
      if (this.mo) { this.mo.disconnect(); this.mo = null; }
      clearTimeout(this.moTimer);
      this.highQ = [];
      this.lowQ = [];
      this.queued = new WeakSet();
      this.inFlight = new WeakSet();
      for (const [el, rec] of this.records.entries()) this.restoreEl(el, rec);
      this.records.clear();
      return false;
    }

    setMode(mode) {
      this.displayMode = mode === 'bilingual' ? 'bilingual' : 'replace';
      if (!this.active) return;
      for (const [el, rec] of this.records.entries()) {
        this.restoreEl(el, rec);
        this.applyEl(el, rec);
      }
    }

    setupObservers() {
      this.io = new IntersectionObserver((entries) => {
        if (!this.active) return;
        let added = false;
        for (const e of entries) {
          if (e.isIntersecting) {
            const el = e.target;
            this.io.unobserve(el);
            if (!this.records.has(el) && !this.inFlight.has(el) && !this.highQ.includes(el)) {
              this.highQ.push(el);
              added = true;
            }
          }
        }
        if (added) this.drain();
      }, { rootMargin: '300px 0px 400px 0px' });

      this.mo = new MutationObserver((muts) => {
        if (!this.active || this.isMutating) return;
        for (const m of muts) {
          const t = m.target.nodeType === 1 ? m.target : m.target.parentElement;
          if (!t || t.closest?.('.cp-tr-view, .cp-bilingual-tr')) continue;
          const host = t.closest?.('[data-cp-translated="1"]');
          if (host && this.records.has(host)) {
            const rec = this.records.get(host);
            const cur = this.extractOrig(host);
            if (rec && cur && cur !== rec.origSig) this.dirtyBlocks.add(host);
            continue;
          }
          if (m.type === 'childList') {
            for (const n of m.addedNodes) {
              if (n.nodeType === 1 && !isExcluded(n)) this.addedRoots.add(n);
            }
          }
        }
        if ((this.dirtyBlocks.size || this.addedRoots.size) && !this.moTimer) {
          this.moTimer = setTimeout(() => {
            this.moTimer = null;
            if (!this.active) return;
            for (const el of this.dirtyBlocks) {
              if (!document.contains(el)) continue;
              const rec = this.records.get(el);
              if (rec && this.extractOrig(el) === rec.origSig) continue;
              this.resetBlock(el);
              this.scanRoot(el);
            }
            this.dirtyBlocks.clear();
            for (const r of this.addedRoots) {
              if (document.contains(r)) this.scanRoot(r);
            }
            this.addedRoots.clear();
            this.drain();
          }, 260);
        }
      });
      this.mo.observe(document.body, { childList: true, subtree: true, characterData: true });
    }

    resetBlock(el) {
      const rec = this.records.get(el);
      this.isMutating = true;
      try {
        rec?.mirrorEl?.remove();
        rec?.bilingualEl?.remove();
        el.querySelectorAll?.('.cp-orig-hidden').forEach(c => c.classList.remove('cp-orig-hidden'));
        delete el.dataset.cpTranslated;
        this.records.delete(el);
        this.queued.delete(el);
      } finally {
        this.flushSelf();
        this.isMutating = false;
      }
    }

    isAtomic(el) {
      if (!BLOCK_TAGS.has(el.tagName)) return false;
      const isTweet = el.getAttribute?.('data-testid') === 'tweetText';
      let hasText = false;
      let count = 0;
      const walk = (p, d) => {
        if (d > 5) return false;
        for (const c of p.childNodes) {
          if (c.nodeType === 3) {
            if (c.nodeValue && c.nodeValue.trim()) hasText = true;
          } else if (c.nodeType === 1) {
            if (c.classList?.contains('cp-tr-view') || c.classList?.contains('cp-bilingual-tr')) continue;
            const tag = c.tagName;
            if (tag === 'BR' || tag === 'WBR') continue;
            if (SKIP_TAGS.has(tag)) {
              if (NO_TRANSLATE_INLINE.has(tag) || tag === 'IMG') { count++; continue; }
              return false;
            }
            if (!INLINE_TAGS.has(tag) && !(isTweet && tag === 'DIV')) return false;
            if (++count > 60) return false;
            if (!walk(c, d + 1)) return false;
          }
        }
        return true;
      };
      if (!walk(el, 0) || !hasText) return false;
      const len = (el.textContent || '').trim().length;
      return len >= 2 && len <= 25000;
    }

    scanRoot(root) {
      if (!root || isExcluded(root)) return;
      const found = [];
      const collect = (node) => {
        if (!node || node.nodeType !== 1 || isExcluded(node)) return;
        if (this.isAtomic(node)) { found.push(node); return; }
        for (const c of node.childNodes) {
          if (c.nodeType === 1) collect(c);
          else if (c.nodeType === 3 && hasMeaningfulText(c.nodeValue)) found.push(c);
        }
      };
      collect(root);

      const vh = window.innerHeight || 850;
      const pri = [], sec = [];
      for (const el of found) {
        if (this.records.has(el) || this.queued.has(el)) continue;
        const txt = this.extractOrig(el);
        if (!hasMeaningfulText(txt) || isLikelyTr(txt)) continue;
        this.queued.add(el);
        const r = el.nodeType === 1 ? el.getBoundingClientRect() : el.parentElement?.getBoundingClientRect();
        if (r && r.width > 0 && r.height > 0 && r.bottom >= -100 && r.top <= vh + 250) {
          const isMain = el.nodeType === 1 && (el.getAttribute?.('data-testid') === 'tweetText' || Boolean(el.closest?.('article, main')) || ['P', 'H1', 'H2', 'H3'].includes(el.tagName));
          (isMain ? pri : sec).push(el);
        } else if (this.io && el.nodeType === 1) {
          this.io.observe(el);
          this.lowQ.push(el);
        } else {
          this.lowQ.push(el);
        }
      }
      if (pri.length) this.highQ.push(...pri);
      if (sec.length) this.highQ.push(...sec);
    }

    isTransparentSpan(el) {
      if (!el || el.tagName !== 'SPAN') return false;
      if (el.getAttribute('role') || el.getAttribute('onclick') || el.getAttribute('translate') === 'no') return false;
      if (isHandleOrMetric(el.textContent)) return false;
      for (const c of el.children) {
        if (c.tagName !== 'SPAN' && c.tagName !== 'BR' && c.tagName !== 'WBR') return false;
        if (c.tagName === 'SPAN' && !this.isTransparentSpan(c)) return false;
      }
      return true;
    }

    serialize(node) {
      if (node.nodeType === 3) {
        const raw = node.nodeValue || '';
        const hasNl = raw.includes('\n');
        return { isHtml: hasNl, preWrap: true, payload: hasNl ? escapeHtml(raw).replace(/\r?\n/g, '<br>') : raw, inlineMap: new Map(), origText: raw };
      }
      const inlineMap = new Map();
      let nid = 0, hasHtml = false;
      const origChildren = [...node.childNodes].filter(c => c.nodeType !== 1 || (!c.classList?.contains('cp-tr-view') && !c.classList?.contains('cp-bilingual-tr')));
      let preWrap = false;
      try { preWrap = (getComputedStyle(node).whiteSpace || '').includes('pre'); } catch {}

      const enc = (t) => {
        if (!t) return '';
        if (t.includes('\n')) { hasHtml = true; return escapeHtml(t).replace(/\r?\n/g, '<br>'); }
        return escapeHtml(t);
      };

      const walk = (p) => {
        let html = '';
        for (const c of p.childNodes) {
          if (c.nodeType === 3) html += enc(c.nodeValue || '');
          else if (c.nodeType === 1) {
            if (c.classList?.contains('cp-tr-view') || c.classList?.contains('cp-bilingual-tr')) continue;
            const tag = c.tagName;
            if (tag === 'BR') { html += '<br>'; hasHtml = true; }
            else if (tag === 'WBR') continue;
            else if (tag === 'IMG' || NO_TRANSLATE_INLINE.has(tag) || isHandleOrMetric(c.textContent) || !hasMeaningfulText(c.textContent)) {
              const id = `ct${nid++}`;
              const prev = (c.textContent || '').trim();
              inlineMap.set(id, { el: c, keepAsIs: true });
              html += `<span id="${id}" class="notranslate">${prev && prev.length <= 40 ? escapeHtml(prev) : 'CPK' + nid}</span>`;
              hasHtml = true;
            } else if (this.isTransparentSpan(c)) {
              html += walk(c);
            } else {
              const id = `ct${nid++}`;
              inlineMap.set(id, { el: c, keepAsIs: false, origText: c.textContent, origChildren: [...c.childNodes] });
              html += `<span id="${id}">${enc(c.textContent || '')}</span>`;
              hasHtml = true;
            }
          }
        }
        return html;
      };
      const html = walk(node);
      return { isHtml: hasHtml, preWrap, payload: hasHtml ? html : this.extractOrig(node), inlineMap, origChildren, origText: this.extractOrig(node) };
    }

    drain() {
      if (!this.active) return;
      while (this.active && this.activeReqs < 4 && (this.highQ.length || this.lowQ.length)) {
        const hasHigh = this.highQ.length > 0;
        const batch = this.popBatch(hasHigh ? 8 : 16, hasHigh ? 2400 : 3600);
        if (!batch.length) break;
        this.runBatch(batch);
      }
    }

    popBatch(maxN, maxChars) {
      const out = [];
      let chars = 0;
      const pull = (q) => {
        while (q.length && out.length < maxN) {
          const n = q.shift();
          if (!n || !document.contains(n) || this.records.has(n) || this.inFlight.has(n)) continue;
          const len = this.extractOrig(n).length;
          if (out.length && chars + len > maxChars) { q.unshift(n); return false; }
          this.inFlight.add(n);
          out.push(n);
          chars += len;
        }
        return true;
      };
      if (pull(this.highQ) && out.length < maxN) pull(this.lowQ);
      return out;
    }

    async runBatch(nodes) {
      this.activeReqs++;
      try {
        const list = nodes.map(n => ({ node: n, ser: this.serialize(n), origSig: this.extractOrig(n) }));
        const results = await callNativeTranslate(list.map(x => ({ text: x.ser.payload, isHtml: x.ser.isHtml })));
        if (!this.active || !Array.isArray(results)) return;
        for (let i = 0; i < list.length; i++) {
          const { node, ser, origSig } = list[i];
          const res = results[i];
          if (!res || res.skipped || !res.translated || !document.contains(node)) continue;
          const latest = this.extractOrig(node);
          if (origSig && latest && latest !== origSig) {
            this.queued.delete(node);
            this.highQ.unshift(node);
            continue;
          }
          const rec = { ser, origSig, translated: res.translated };
          this.records.set(node, rec);
          this.applyEl(node, rec);
        }
      } catch (e) {
        console.error('[CeviriPro Mobile]', e);
      } finally {
        for (const n of nodes) this.inFlight.delete(n);
        this.activeReqs--;
        if (this.active) this.drain();
      }
    }

    htmlToPlain(html) {
      const d = new DOMParser().parseFromString(`<div>${String(html || '').replace(/<br\s*\/?>/gi, '\n')}</div>`, 'text/html');
      return (d.body.textContent || '').replace(/\n[ \t]+/g, '\n').trim();
    }

    applyEl(node, rec) {
      this.isMutating = true;
      try {
        const { ser, translated } = rec;
        if (this.displayMode === 'bilingual') {
          const plain = ser.isHtml ? this.htmlToPlain(translated) : translated;
          if (node.nodeType === 3) {
            const sp = document.createElement('span');
            sp.className = 'cp-bilingual-tr cp-bilingual-inline';
            sp.textContent = ` (${plain})`;
            node.parentNode?.insertBefore(sp, node.nextSibling);
            rec.bilingualEl = sp;
            return;
          }
          for (const ex of [...node.children]) if (ex.classList?.contains('cp-bilingual-tr') || ex.classList?.contains('cp-tr-view')) ex.remove();
          const compact = ['A', 'BUTTON', 'SPAN', 'LABEL', 'TH', 'TD'].includes(node.tagName);
          const wrap = document.createElement(compact ? 'span' : 'div');
          wrap.className = compact ? 'cp-bilingual-tr cp-bilingual-inline' : 'cp-bilingual-tr cp-bilingual-block';
          wrap.textContent = plain;
          node.appendChild(wrap);
          node.dataset.cpTranslated = '1';
          rec.bilingualEl = wrap;
          return;
        }

        if (node.nodeType === 3) {
          node.nodeValue = ser.isHtml ? this.htmlToPlain(translated) : translated;
          return;
        }

        const direct = [...node.childNodes];
        const canMirror = ['DIV', 'P', 'LI', 'BLOCKQUOTE', 'ARTICLE', 'SECTION'].includes(node.tagName) &&
          direct.length > 0 && direct.every(c => c.nodeType === 1 || (c.nodeType === 3 && !c.nodeValue?.trim()));

        if (!ser.isHtml) {
          if (canMirror) this.mountMirror(node, rec, direct, document.createTextNode(translated));
          else if (node.childNodes.length === 1 && node.firstChild.nodeType === 3) {
            node.firstChild.nodeValue = translated;
            rec.origSig = this.extractOrig(node);
          } else {
            node.textContent = translated;
            rec.origSig = this.extractOrig(node);
          }
          node.dataset.cpTranslated = '1';
          return;
        }

        const doc = new DOMParser().parseFromString(`<div>${translated}</div>`, 'text/html');
        const box = doc.body.firstElementChild;
        const frag = document.createDocumentFragment();
        const used = new Set();
        let lastBr = false, lastChar = '', lastInline = false;

        const build = (p) => {
          for (const c of p.childNodes) {
            if (c.nodeType === 3) {
              let t = c.nodeValue || '';
              if (lastBr) { t = t.replace(/^[ \t]+/, ''); lastBr = false; }
              if (!t) continue;
              if (lastInline && /^[\p{L}\p{N}]/u.test(t) && lastChar && !/\s/.test(lastChar)) t = ' ' + t;
              frag.appendChild(document.createTextNode(t));
              lastChar = t[t.length - 1] || '';
              lastInline = false;
            } else if (c.nodeType === 1) {
              if (c.tagName === 'BR') {
                frag.appendChild(ser.preWrap ? document.createTextNode('\n') : document.createElement('br'));
                lastBr = true; lastChar = '\n'; lastInline = false;
                continue;
              }
              const id = c.getAttribute('id');
              if (id && ser.inlineMap.has(id) && !used.has(id)) {
                used.add(id);
                const m = ser.inlineMap.get(id);
                const txt = m.keepAsIs ? (m.el.textContent || '') : (c.textContent || '');
                if (!lastBr && lastChar && !/[\s([{'"/]/.test(lastChar) && /^[@#\p{L}\p{N}]/u.test(txt)) {
                  frag.appendChild(document.createTextNode(' '));
                }
                if (canMirror) {
                  const cl = m.el.cloneNode(true);
                  cl.classList?.remove('cp-orig-hidden');
                  if (!m.keepAsIs) cl.textContent = c.textContent || '';
                  frag.appendChild(cl);
                } else {
                  if (!m.keepAsIs) m.el.textContent = c.textContent || '';
                  frag.appendChild(m.el);
                }
                lastBr = false; lastChar = txt ? txt[txt.length - 1] : ''; lastInline = true;
              } else build(c);
            }
          }
        };

        if (box) build(box);
        if (canMirror) this.mountMirror(node, rec, direct, frag);
        else {
          node.textContent = '';
          node.appendChild(frag);
          rec.origSig = this.extractOrig(node);
        }
        node.dataset.cpTranslated = '1';
      } finally {
        this.flushSelf();
        this.isMutating = false;
      }
    }

    mountMirror(node, rec, direct, frag) {
      for (const ex of [...node.children]) {
        if (ex.classList?.contains('cp-tr-view') || ex.classList?.contains('cp-bilingual-tr')) ex.remove();
      }
      const hidden = [];
      for (const c of direct) {
        if (c.nodeType === 1 && c.parentNode === node && !c.classList.contains('cp-tr-view')) {
          c.classList.add('cp-orig-hidden');
          hidden.push(c);
        }
      }
      const v = document.createElement('span');
      v.className = 'cp-tr-view';
      v.appendChild(frag);
      node.appendChild(v);
      rec.mirrorEl = v;
      rec.hiddenOrigs = hidden;
    }

    restoreEl(node, rec) {
      this.isMutating = true;
      try {
        rec.bilingualEl?.remove();
        if (rec.mirrorEl) {
          rec.mirrorEl.remove();
          for (const c of rec.hiddenOrigs || []) c.classList?.remove('cp-orig-hidden');
          delete node.dataset.cpTranslated;
          return;
        }
        if (node.nodeType === 3) { node.nodeValue = rec.ser.origText; return; }
        for (const m of rec.ser.inlineMap.values()) {
          if (!m.keepAsIs && m.origText !== undefined) m.el.textContent = m.origText;
        }
        if (rec.ser.origChildren) {
          node.textContent = '';
          for (const c of rec.ser.origChildren) node.appendChild(c);
        } else node.textContent = rec.ser.origText;
        delete node.dataset.cpTranslated;
      } finally {
        this.flushSelf();
        this.isMutating = false;
      }
    }
  }

  window.__CeviriMobileDOM = new MobileDOMTranslator();
})();
