package com.canvalite.desktop.webview

import java.util.Locale

object DesktopScriptInjection {

    fun buildDocumentStartScript(
        desktopWidthPx: Int,
        fitScale: Float,
        chromeMajorVersion: String,
        isDocumentStart: Boolean = true,
        allowAllHosts: Boolean = false
    ): String {
        val safeWidth = desktopWidthPx.coerceIn(1024, 2560)
        val safeScale = String.format(Locale.US, "%.4f", fitScale.coerceIn(0.05f, 3.0f))
        val cleanMajor = chromeMajorVersion.trim().takeWhile { it.isDigit() }.ifEmpty { "131" }
        val docStartFlag = if (isDocumentStart) "true" else "false"
        val allowAllFlag = if (allowAllHosts) "true" else "false"

        return """
(function() {
  window.__canvaliteCfg = {
    widthPx: $safeWidth,
    fitScale: $safeScale,
    chromeMajor: '$cleanMajor',
    allowAllHosts: $allowAllFlag
  };
  if ($docStartFlag) {
    window.__canvaliteDocStartRan = true;
  }

  const hrefLower = (function() {
    try { return (location && location.href ? location.href : '').toLowerCase(); } catch (_) { return ''; }
  })();
  if (hrefLower === 'about:blank' || hrefLower === '' || hrefLower.indexOf('about:') === 0) {
    return;
  }

  function isExcludedAuthOrCaptchaHost() {
    try {
      const host = (location && location.hostname ? location.hostname : '').toLowerCase();
      if (!host) return false;
      const blocked = [
        'accounts.google.com',
        'challenges.cloudflare.com',
        'recaptcha.net',
        'hcaptcha.com',
        'appleid.apple.com',
        'login.microsoftonline.com',
        'auth.canva.com',
        'login.canva.com'
      ];
      for (let i = 0; i < blocked.length; i++) {
        const b = blocked[i];
        if (host === b || host.endsWith('.' + b)) return true;
      }
      return false;
    } catch (_) {
      return false;
    }
  }

  function isCanvaAppHost() {
    try {
      const host = (location && location.hostname ? location.hostname : '').toLowerCase();
      return host === 'canva.com' || host.endsWith('.canva.com') || host === 'canva.cn' || host.endsWith('.canva.cn');
    } catch (_) {
      return false;
    }
  }

  function isTargetDesktopSite() {
    try {
      const proto = (location && location.protocol ? location.protocol : '').toLowerCase();
      if (proto !== 'http:' && proto !== 'https:') return false;
      if (isExcludedAuthOrCaptchaHost()) return false;
      if (window.__canvaliteCfg && window.__canvaliteCfg.allowAllHosts) return true;
      return isCanvaAppHost();
    } catch (_) {
      return false;
    }
  }

  function isAuthPath() {
    try {
      if (isExcludedAuthOrCaptchaHost()) return true;
      const host = (location && location.hostname ? location.hostname : '').toLowerCase();
      const path = (location && location.pathname ? location.pathname : '').toLowerCase();
      if (host === 'www.google.com' && path.indexOf('/recaptcha') === 0) return true;
      return path.indexOf('/login') === 0 ||
        path.indexOf('/oauth') === 0;
    } catch (_) {
      return false;
    }
  }

  if (window.__canvaliteInitialized && (!isTargetDesktopSite() || window.__canvaliteDesktopHooksInstalled)) {
    if (typeof window.__canvaliteSetViewport === 'function') {
      window.__canvaliteSetViewport($safeWidth, $safeScale, false);
    }
    return;
  }
  const firstBridgeInit = !window.__canvaliteInitialized;
  window.__canvaliteInitialized = true;

  const isTopFrame = (function() {
    try { return window === window.top; } catch (_) { return false; }
  })();

  const origSetAttr = window.__canvaliteOrigSetAttr || Element.prototype.setAttribute;
  window.__canvaliteOrigSetAttr = origSetAttr;
  const contentDesc = Object.getOwnPropertyDescriptor(HTMLMetaElement.prototype, 'content');
  const nameDesc = Object.getOwnPropertyDescriptor(HTMLMetaElement.prototype, 'name');
  const owDesc = Object.getOwnPropertyDescriptor(window, 'outerWidth') ||
                 Object.getOwnPropertyDescriptor(Window.prototype, 'outerWidth');
  const ohDesc = Object.getOwnPropertyDescriptor(window, 'outerHeight') ||
                 Object.getOwnPropertyDescriptor(Window.prototype, 'outerHeight');

  const screenProto = (typeof Screen !== 'undefined' && Screen.prototype) ? Screen.prototype : null;
  const origScreenWDesc = window.__canvaliteOrigScreenWDesc ||
    (window.screen && Object.getOwnPropertyDescriptor(window.screen, 'width')) ||
    (screenProto && Object.getOwnPropertyDescriptor(screenProto, 'width'));
  const origScreenHDesc = window.__canvaliteOrigScreenHDesc ||
    (window.screen && Object.getOwnPropertyDescriptor(window.screen, 'height')) ||
    (screenProto && Object.getOwnPropertyDescriptor(screenProto, 'height'));
  const origAvailWDesc = window.__canvaliteOrigAvailWDesc ||
    (window.screen && Object.getOwnPropertyDescriptor(window.screen, 'availWidth')) ||
    (screenProto && Object.getOwnPropertyDescriptor(screenProto, 'availWidth'));
  const origAvailHDesc = window.__canvaliteOrigAvailHDesc ||
    (window.screen && Object.getOwnPropertyDescriptor(window.screen, 'availHeight')) ||
    (screenProto && Object.getOwnPropertyDescriptor(screenProto, 'availHeight'));
  window.__canvaliteOrigScreenWDesc = origScreenWDesc;
  window.__canvaliteOrigScreenHDesc = origScreenHDesc;
  window.__canvaliteOrigAvailWDesc = origAvailWDesc;
  window.__canvaliteOrigAvailHDesc = origAvailHDesc;

  const nativeScreenW = window.__canvaliteNativeScreenW || ((window.screen && window.screen.width) ? window.screen.width : 1366);
  const nativeScreenH = window.__canvaliteNativeScreenH || ((window.screen && window.screen.height) ? window.screen.height : 768);
  const nativeAvailW = window.__canvaliteNativeAvailW || ((window.screen && window.screen.availWidth) ? window.screen.availWidth : nativeScreenW);
  const nativeAvailH = window.__canvaliteNativeAvailH || ((window.screen && window.screen.availHeight) ? window.screen.availHeight : nativeScreenH);
  window.__canvaliteNativeScreenW = nativeScreenW;
  window.__canvaliteNativeScreenH = nativeScreenH;
  window.__canvaliteNativeAvailW = nativeAvailW;
  window.__canvaliteNativeAvailH = nativeAvailH;

  function readScreenProp(desc, fallback) {
    try {
      if (desc && typeof desc.get === 'function' && window.screen) {
        const v = desc.get.call(window.screen);
        if (v > 0) return v;
      }
    } catch (_) {}
    return fallback;
  }

  function getNativeScreenW() { return readScreenProp(origScreenWDesc, nativeScreenW); }
  function getNativeScreenH() { return readScreenProp(origScreenHDesc, nativeScreenH); }
  function getNativeAvailW() { return readScreenProp(origAvailWDesc, nativeAvailW); }
  function getNativeAvailH() { return readScreenProp(origAvailHDesc, nativeAvailH); }

  function nativeInnerWidth() {
    try { return window.innerWidth || 0; } catch (_) { return 0; }
  }
  function nativeInnerHeight() {
    try { return window.innerHeight || 0; } catch (_) { return 0; }
  }

  function computeDesktopHeightPx() {
    const w = (window.__canvaliteCfg && window.__canvaliteCfg.widthPx) || 1366;
    const iw = nativeInnerWidth();
    const ih = nativeInnerHeight();
    if (iw > 40 && ih > 40) {
      const scaled = Math.round(w * (ih / iw));
      return Math.max(540, Math.min(2600, scaled));
    }
    const vv = window.visualViewport;
    if (vv && vv.width > 40 && vv.height > 40) {
      const scaled = Math.round(w * (vv.height / vv.width));
      return Math.max(540, Math.min(2600, scaled));
    }
    const sw = getNativeScreenW();
    const sh = getNativeScreenH();
    if (sw > 0 && sh > 0) {
      const scaled = Math.round(w * (sh / sw));
      return Math.max(540, Math.min(2600, scaled));
    }
    return 768;
  }

  // 2. Synchronous Desktop Viewport Enforcement (beats mobile initial-scale=1, maximum-scale=1 locks)
  function computeDesiredViewportContent() {
    const w = window.__canvaliteCfg.widthPx || 1366;
    const s = window.__canvaliteCfg.fitScale || 1.0;
    return 'width=' + w + ', initial-scale=' + s + ', minimum-scale=0.05, maximum-scale=4.0, user-scalable=yes';
  }

  let viewportSyncing = false;
  let bootObs = window.__canvaliteBootObs || null;

  function enforceViewportMeta(forceReplace) {
    if (viewportSyncing || !isTopFrame || !isTargetDesktopSite() || isAuthPath()) return;
    viewportSyncing = true;
    try {
      const target = computeDesiredViewportContent();
      const head = document.head;
      const container = head || document.documentElement;
      if (!container) return;

      const metas = document.querySelectorAll('meta[name="viewport" i]');
      const hasSingleValid = !forceReplace &&
        metas &&
        metas.length === 1 &&
        metas[0].__canvaliteVp === true &&
        (!head || metas[0].parentNode === head) &&
        metas[0].getAttribute('content') === target;

      if (hasSingleValid) return;

      if (!forceReplace && metas && metas.length === 1 && metas[0].__canvaliteVp === true && (!head || metas[0].parentNode === head)) {
        origSetAttr.call(metas[0], 'content', target);
        return;
      }

      if (metas && metas.length > 0) {
        for (let i = 0; i < metas.length; i++) {
          if (metas[i].parentNode) {
            metas[i].parentNode.removeChild(metas[i]);
          }
        }
      }

      const fresh = document.createElement('meta');
      fresh.__canvaliteVp = true;
      origSetAttr.call(fresh, 'name', 'viewport');
      origSetAttr.call(fresh, 'content', target);
      if (head && head.firstChild) {
        head.insertBefore(fresh, head.firstChild);
      } else {
        container.appendChild(fresh);
      }
    } catch (_) {
    } finally {
      // Drain self-inflicted DOM mutations so MutationObserver never re-triggers in a microtask loop
      try { if (bootObs && bootObs.takeRecords) bootObs.takeRecords(); } catch (_) {}
      viewportSyncing = false;
    }
  }

  // 1. Desktop capability hints on target desktop sites (untouched on auth/captcha origins)
  if (isTargetDesktopSite() && !window.__canvaliteDesktopHooksInstalled) {
    window.__canvaliteDesktopHooksInstalled = true;
    try {
      const origMatchMedia = window.matchMedia ? window.matchMedia.bind(window) : null;
      if (origMatchMedia) {
        window.matchMedia = function(query) {
          if (!isAuthPath()) {
            const q = String(query || '').toLowerCase().replace(/\s+/g, '');
            const forceTrue =
              q.includes('(pointer:fine)') ||
              q.includes('(any-pointer:fine)') ||
              q.includes('(hover:hover)') ||
              q.includes('(any-hover:hover)');
            const forceFalse =
              q.includes('(pointer:coarse)') ||
              q.includes('(any-pointer:coarse)') ||
              q.includes('(hover:none)') ||
              q.includes('(any-hover:none)');

            if (isTopFrame && document.readyState === 'loading' && (q.includes('width') || q.includes('height'))) {
              enforceViewportMeta(false);
            }

            const realMql = origMatchMedia(query);
            if (!forceTrue && !forceFalse) return realMql;

            return {
              matches: forceTrue,
              media: query,
              onchange: null,
              addListener: function() {},
              removeListener: function() {},
              addEventListener: function() {},
              removeEventListener: function() {},
              dispatchEvent: function() { return false; }
            };
          }
          return origMatchMedia(query);
        };
      }
    } catch (_) {}

    try {
      const origMaxTouchDesc = Object.getOwnPropertyDescriptor(Navigator.prototype, 'maxTouchPoints');
      Object.defineProperty(navigator, 'maxTouchPoints', {
        get: function() {
          if (isAuthPath()) {
            return origMaxTouchDesc && origMaxTouchDesc.get ? origMaxTouchDesc.get.call(navigator) : 0;
          }
          return 0;
        },
        configurable: true
      });
    } catch (_) {}

    try {
      Object.defineProperty(window.screen, 'width', {
        get: function() { return isAuthPath() ? getNativeScreenW() : (window.__canvaliteCfg.widthPx || 1366); },
        configurable: true
      });
      Object.defineProperty(window.screen, 'availWidth', {
        get: function() { return isAuthPath() ? getNativeAvailW() : (window.__canvaliteCfg.widthPx || 1366); },
        configurable: true
      });
      Object.defineProperty(window.screen, 'height', {
        get: function() { return isAuthPath() ? getNativeScreenH() : computeDesktopHeightPx(); },
        configurable: true
      });
      Object.defineProperty(window.screen, 'availHeight', {
        get: function() { return isAuthPath() ? getNativeAvailH() : computeDesktopHeightPx(); },
        configurable: true
      });
    } catch (_) {}

    if (isTopFrame) {
      try {
        if (!owDesc || owDesc.configurable !== false) {
          Object.defineProperty(window, 'outerWidth', {
            get: function() {
              if (isAuthPath() && owDesc && owDesc.get) return owDesc.get.call(window);
              const w = window.__canvaliteCfg.widthPx || 1366;
              return Math.max(nativeInnerWidth() || 0, w);
            },
            configurable: true
          });
        }
        if (!ohDesc || ohDesc.configurable !== false) {
          Object.defineProperty(window, 'outerHeight', {
            get: function() {
              if (isAuthPath() && ohDesc && ohDesc.get) return ohDesc.get.call(window);
              return Math.max(nativeInnerHeight() || 0, computeDesktopHeightPx());
            },
            configurable: true
          });
        }
      } catch (_) {}

      // Prevent desktop/SPA code from overwriting meta[name="viewport"] back to device-width / maximum-scale=1
      try {
        Element.prototype.setAttribute = function(name, value) {
          if (!isAuthPath() && this.tagName === 'META') {
            const attrName = String(name || '').toLowerCase();
            if (attrName === 'content' && String(this.getAttribute('name') || '').toLowerCase() === 'viewport') {
              return origSetAttr.call(this, name, computeDesiredViewportContent());
            }
            if (attrName === 'name' && String(value || '').toLowerCase() === 'viewport') {
              const res = origSetAttr.call(this, name, value);
              origSetAttr.call(this, 'content', computeDesiredViewportContent());
              return res;
            }
          }
          return origSetAttr.call(this, name, value);
        };

        if (contentDesc && contentDesc.set && contentDesc.get) {
          Object.defineProperty(HTMLMetaElement.prototype, 'content', {
            get: function() { return contentDesc.get.call(this); },
            set: function(val) {
              if (!isAuthPath() && String(this.name || '').toLowerCase() === 'viewport') {
                return contentDesc.set.call(this, computeDesiredViewportContent());
              }
              return contentDesc.set.call(this, val);
            },
            configurable: true
          });
        }

        if (nameDesc && nameDesc.set && nameDesc.get) {
          Object.defineProperty(HTMLMetaElement.prototype, 'name', {
            get: function() { return nameDesc.get.call(this); },
            set: function(val) {
              const res = nameDesc.set.call(this, val);
              if (!isAuthPath() && String(val || '').toLowerCase() === 'viewport' && contentDesc && contentDesc.set) {
                contentDesc.set.call(this, computeDesiredViewportContent());
              }
              return res;
            },
            configurable: true
          });
        }
      } catch (_) {}

      // Observe immediately at document-start while <head> is still being parsed
      try {
        bootObs = new MutationObserver(function(mutations) {
          if (viewportSyncing) return;
          let needsForceReplace = false;
          let needsSync = false;
          const desired = computeDesiredViewportContent();
          for (let i = 0; i < mutations.length; i++) {
            const m = mutations[i];
            if (m.type === 'attributes' && m.target && m.target.tagName === 'META') {
              if (String(m.target.getAttribute('name') || '').toLowerCase() === 'viewport') {
                if (m.target.__canvaliteVp === true && m.target.getAttribute('content') === desired) {
                  continue;
                }
                if (m.target.__canvaliteVp !== true) {
                  needsForceReplace = true;
                } else {
                  needsSync = true;
                }
              }
            } else if (m.addedNodes && m.addedNodes.length > 0) {
              for (let j = 0; j < m.addedNodes.length; j++) {
                const n = m.addedNodes[j];
                if (!n) continue;
                if (n.nodeName === 'HEAD') {
                  needsSync = true;
                } else if (n.nodeName === 'META') {
                  if (n.__canvaliteVp === true) continue;
                  if (String(n.getAttribute && n.getAttribute('name') || '').toLowerCase() === 'viewport') {
                    needsForceReplace = true;
                  }
                } else if (n.nodeType === 1 && n.querySelector) {
                  const found = n.querySelector('meta[name="viewport" i]');
                  if (found && found.__canvaliteVp !== true) {
                    needsForceReplace = true;
                  }
                }
              }
            }
          }
          if (needsForceReplace) {
            enforceViewportMeta(true);
          } else if (needsSync) {
            enforceViewportMeta(false);
          }
        });
        window.__canvaliteBootObs = bootObs;

        const narrowObserverToHead = function() {
          enforceViewportMeta(false);
          try {
            bootObs.disconnect();
            const headTarget = document.head || document.documentElement;
            if (headTarget) {
              bootObs.observe(headTarget, {
                childList: true,
                subtree: true,
                attributes: true,
                attributeFilter: ['content', 'name']
              });
            }
          } catch (_) {}
        };

        if (document.readyState === 'loading') {
          bootObs.observe(document.documentElement || document, {
            childList: true,
            subtree: true,
            attributes: true,
            attributeFilter: ['content', 'name']
          });
          window.addEventListener('DOMContentLoaded', narrowObserverToHead);
        } else {
          narrowObserverToHead();
        }
      } catch (_) {}
    }
  }

  window.__canvaliteSetViewport = function(widthPx, fitScale, forceReplace) {
    window.__canvaliteCfg.widthPx = widthPx;
    window.__canvaliteCfg.fitScale = fitScale;
    enforceViewportMeta(!!forceReplace);
    try {
      window.dispatchEvent(new Event('resize'));
    } catch (_) {}
  };

  window.__canvaliteGetViewportMetrics = function() {
    const vv = window.visualViewport;
    return JSON.stringify({
      innerWidth: nativeInnerWidth() || 0,
      innerHeight: nativeInnerHeight() || 0,
      vvWidth: vv ? vv.width : (nativeInnerWidth() || 0),
      vvHeight: vv ? vv.height : (nativeInnerHeight() || 0),
      vvScale: vv ? vv.scale : 1.0,
      screenWidth: window.screen ? window.screen.width : 0,
      screenHeight: window.screen ? window.screen.height : 0,
      outerWidth: window.outerWidth || 0,
      outerHeight: window.outerHeight || 0,
      docStartRan: !!window.__canvaliteDocStartRan,
      isCanvaHost: isTargetDesktopSite(),
      isTargetDesktop: isTargetDesktopSite(),
      isAuth: isAuthPath()
    });
  };

  enforceViewportMeta(false);

  if (!firstBridgeInit) {
    return;
  }

  // 3. Blob Download Bridge for Canva & Desktop Exports
  window.__canvaliteFetchBlob = function(blobUrl, suggestedName) {
    try {
      fetch(blobUrl).then(function(resp) {
        return resp.blob();
      }).then(function(blob) {
        const reader = new FileReader();
        reader.onloadend = function() {
          if (window.CanvaLiteNative && typeof reader.result === 'string') {
            window.CanvaLiteNative.saveBase64Download(
              reader.result,
              suggestedName || ('canva-export-' + Date.now()),
              blob.type || 'application/octet-stream'
            );
          }
        };
        reader.readAsDataURL(blob);
      }).catch(function() {});
    } catch (_) {}
  };

  const origAnchorClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function() {
    try {
      const href = this.getAttribute('href') || '';
      if (href.startsWith('blob:') && this.hasAttribute('download')) {
        const filename = this.getAttribute('download') || ('canva-export-' + Date.now());
        window.__canvaliteFetchBlob(href, filename);
        return;
      }
    } catch (_) {}
    return origAnchorClick.apply(this, arguments);
  };

  // 4. Coordinate-mapped element resolver (supports Shadow DOM & viewport edge clamping)
  function resolveClientPoint(normX, normY) {
    const vv = window.visualViewport;
    const clientX = vv ? (vv.offsetLeft + normX * vv.width) : (normX * window.innerWidth);
    const clientY = vv ? (vv.offsetTop + normY * vv.height) : (normY * window.innerHeight);
    const maxW = vv ? (vv.offsetLeft + vv.width) : (window.innerWidth || 1);
    const maxH = vv ? (vv.offsetTop + vv.height) : (window.innerHeight || 1);
    const hitX = Math.max(0, Math.min(maxW - 0.5, clientX));
    const hitY = Math.max(0, Math.min(maxH - 0.5, clientY));
    let target = document.elementFromPoint(hitX, hitY);
    while (target && target.shadowRoot && target.shadowRoot.elementFromPoint) {
      const deeper = target.shadowRoot.elementFromPoint(hitX, hitY);
      if (!deeper || deeper === target) break;
      target = deeper;
    }
    return { clientX: clientX, clientY: clientY, target: target || document.body || document.documentElement };
  }

  function isCrossOriginFrame(el) {
    if (!el || el.tagName !== 'IFRAME') return false;
    try {
      return !el.contentDocument;
    } catch (_) {
      return true;
    }
  }

  function buildPointerOpts(pt, buttons, detail, extra) {
    return Object.assign({
      bubbles: true,
      cancelable: true,
      composed: true,
      view: window,
      clientX: pt.clientX,
      clientY: pt.clientY,
      screenX: pt.clientX,
      screenY: pt.clientY,
      button: buttons === 2 ? 2 : 0,
      buttons: buttons,
      detail: detail || 0
    }, extra || {});
  }

  function createPointerEvent(type, opts) {
    const pointerOpts = Object.assign({
      pointerId: 1,
      pointerType: 'mouse',
      isPrimary: true,
      width: 1,
      height: 1,
      pressure: opts && opts.buttons ? 0.5 : 0
    }, opts || {});
    if (typeof PointerEvent === 'function') {
      return new PointerEvent(type, pointerOpts);
    }
    return new MouseEvent(type, pointerOpts);
  }

  // 5. X11-grade Desktop Mouse Simulation + PointerCapture Polyfill (Canva/React/Sliders/HTML5 DnD)
  window.__canvaliteLastHoverTarget = null;
  window.__canvaliteCapturedEl = window.__canvaliteCapturedEl || null;
  window.__canvaliteSyntheticPointerActive = false;
  window.__canvaliteLastSyntheticPointerTs = window.__canvaliteLastSyntheticPointerTs || 0;
  window.__canvaliteDragState = {
    active: false,
    target: null,
    downX: 0,
    downY: 0,
    lastX: 0,
    lastY: 0,
    rangeEl: null,
    dragSourceEl: null,
    html5Started: false,
    lastDragOverEl: null,
    lastDragOverCanceled: false,
    mouseDownCanceled: false,
    dataTransfer: null
  };

  if (!window.__canvalitePointerCapturePolyfillInstalled && typeof Element !== 'undefined' && Element.prototype) {
    window.__canvalitePointerCapturePolyfillInstalled = true;
    const origSetCapture = Element.prototype.setPointerCapture;
    const origReleaseCapture = Element.prototype.releasePointerCapture;
    const origHasCapture = Element.prototype.hasPointerCapture;

    function isSyntheticPointerContext(pointerId) {
      if (pointerId !== 1) return false;
      if (window.__canvaliteSyntheticPointerActive) return true;
      if (window.__canvaliteDragState && window.__canvaliteDragState.active) return true;
      return (Date.now() - (window.__canvaliteLastSyntheticPointerTs || 0)) < 500;
    }

    Element.prototype.setPointerCapture = function(pointerId) {
      if (pointerId === 1 && (window.__canvaliteSyntheticPointerActive || (window.__canvaliteDragState && window.__canvaliteDragState.active))) {
        const prev = window.__canvaliteCapturedEl;
        window.__canvaliteCapturedEl = this;
        if (prev !== this) {
          try {
            if (prev && typeof prev.dispatchEvent === 'function') {
              prev.dispatchEvent(createPointerEvent('lostpointercapture', { bubbles: true, cancelable: false, composed: true, view: window }));
            }
            if (typeof this.dispatchEvent === 'function') {
              this.dispatchEvent(createPointerEvent('gotpointercapture', { bubbles: true, cancelable: false, composed: true, view: window }));
            }
          } catch (_) {}
        }
        return;
      }
      if (typeof origSetCapture === 'function') {
        try {
          return origSetCapture.call(this, pointerId);
        } catch (err) {
          if (isSyntheticPointerContext(pointerId)) {
            window.__canvaliteCapturedEl = this;
            return;
          }
          throw err;
        }
      }
      if (pointerId === 1) {
        window.__canvaliteCapturedEl = this;
      }
    };

    Element.prototype.hasPointerCapture = function(pointerId) {
      if (pointerId === 1 && window.__canvaliteCapturedEl === this) {
        return true;
      }
      if (typeof origHasCapture === 'function') {
        try {
          return !!origHasCapture.call(this, pointerId);
        } catch (_) {
          return false;
        }
      }
      return false;
    };

    Element.prototype.releasePointerCapture = function(pointerId) {
      if (pointerId === 1 && window.__canvaliteCapturedEl === this) {
        window.__canvaliteCapturedEl = null;
        try {
          if (typeof this.dispatchEvent === 'function') {
            this.dispatchEvent(createPointerEvent('lostpointercapture', { bubbles: true, cancelable: false, composed: true, view: window }));
          }
        } catch (_) {}
        if (typeof origReleaseCapture === 'function' && !isSyntheticPointerContext(pointerId)) {
          try { return origReleaseCapture.call(this, pointerId); } catch (_) {}
        }
        return;
      }
      if (typeof origReleaseCapture === 'function') {
        try {
          return origReleaseCapture.call(this, pointerId);
        } catch (err) {
          if (isSyntheticPointerContext(pointerId)) {
            if (window.__canvaliteCapturedEl === this) {
              window.__canvaliteCapturedEl = null;
            }
            return;
          }
          throw err;
        }
      }
    };
  }

  if (!window.__canvaliteInputActivityTrackerInstalled) {
    window.__canvaliteInputActivityTrackerInstalled = true;
    window.__canvaliteLastTrustedPointerDragMoveTs = window.__canvaliteLastTrustedPointerDragMoveTs || 0;
    window.__canvaliteLastTrustedClickTs = window.__canvaliteLastTrustedClickTs || 0;
    window.__canvaliteLastTrustedClickWithModTs = window.__canvaliteLastTrustedClickWithModTs || 0;
    try {
      window.addEventListener('pointermove', function(e) {
        if (e && e.isTrusted && ((e.buttons || 0) & 1) !== 0) {
          window.__canvaliteLastTrustedPointerDragMoveTs = Date.now();
        }
      }, { capture: true, passive: true });
      window.addEventListener('mousemove', function(e) {
        if (e && e.isTrusted && ((e.buttons || 0) & 1) !== 0) {
          window.__canvaliteLastTrustedPointerDragMoveTs = Date.now();
        }
      }, { capture: true, passive: true });
      window.addEventListener('click', function(e) {
        if (e && e.isTrusted) {
          const now = Date.now();
          window.__canvaliteLastTrustedClickTs = now;
          if (e.ctrlKey || e.shiftKey || e.altKey) {
            window.__canvaliteLastTrustedClickWithModTs = now;
          }
        }
      }, { capture: true, passive: true });
    } catch (_) {}
  }

  function dispatchAcrossTargets(makeEvent, primaryEl, underEl) {
    let seenDoc = false;
    let seenWin = false;
    const docSpy = function() { seenDoc = true; };
    const winSpy = function() { seenWin = true; };
    const hasDocListen = typeof document !== 'undefined' && typeof document.addEventListener === 'function' && typeof document.removeEventListener === 'function';
    const hasWinListen = typeof window.addEventListener === 'function' && typeof window.removeEventListener === 'function';
    const primaryEvent = makeEvent(true, true);
    const evType = primaryEvent && primaryEvent.type;
    if (evType && hasDocListen) {
      try { document.addEventListener(evType, docSpy, false); } catch (_) {}
    }
    if (evType && hasWinListen) {
      try { window.addEventListener(evType, winSpy, false); } catch (_) {}
    }
    try {
      if (primaryEl && typeof primaryEl.dispatchEvent === 'function') {
        try { primaryEl.dispatchEvent(primaryEvent); } catch (_) {}
      }
      if (underEl && underEl !== primaryEl && typeof underEl.dispatchEvent === 'function') {
        try { underEl.dispatchEvent(makeEvent(!seenDoc, false)); } catch (_) {}
      }
      if (!seenDoc && primaryEl !== document && underEl !== document && typeof document !== 'undefined' && typeof document.dispatchEvent === 'function') {
        try { document.dispatchEvent(makeEvent(false, false)); } catch (_) {}
      }
      if (!seenWin && primaryEl !== window && underEl !== window && typeof window.dispatchEvent === 'function') {
        try { window.dispatchEvent(makeEvent(false, false)); } catch (_) {}
      }
    } finally {
      if (evType && hasDocListen) {
        try { document.removeEventListener(evType, docSpy, false); } catch (_) {}
      }
      if (evType && hasWinListen) {
        try { window.removeEventListener(evType, winSpy, false); } catch (_) {}
      }
    }
  }

  function updateRangeInputFromPoint(rangeEl, clientX, clientY, commitChange) {
    if (!rangeEl || rangeEl.tagName !== 'INPUT' || String(rangeEl.type || '').toLowerCase() !== 'range' || rangeEl.disabled) {
      return false;
    }
    try {
      const rect = typeof rangeEl.getBoundingClientRect === 'function' ? rangeEl.getBoundingClientRect() : null;
      if (!rect || (rect.width <= 0 && rect.height <= 0)) return false;
      let ratio;
      if (rect.height > rect.width * 1.5 && rect.height > 0) {
        ratio = 1 - ((clientY - rect.top) / rect.height);
      } else {
        ratio = (clientX - rect.left) / Math.max(1, rect.width);
      }
      ratio = Math.max(0, Math.min(1, ratio));
      const min = Number.isFinite(parseFloat(rangeEl.min)) ? parseFloat(rangeEl.min) : 0;
      const max = Number.isFinite(parseFloat(rangeEl.max)) ? parseFloat(rangeEl.max) : 100;
      const span = max - min;
      if (!(span > 0)) return false;
      let val = min + ratio * span;
      const stepAttr = String(rangeEl.step || '');
      if (stepAttr && stepAttr.toLowerCase() !== 'any') {
        const step = parseFloat(stepAttr);
        if (Number.isFinite(step) && step > 0) {
          val = min + Math.round((val - min) / step) * step;
          const stepStr = stepAttr.toLowerCase();
          const decMatch = stepStr.match(/(?:\.(\d+))?(?:e-(\d+))?/);
          let decimals = 0;
          if (decMatch) {
            decimals = (decMatch[1] ? decMatch[1].length : 0) + (decMatch[2] ? parseInt(decMatch[2], 10) : 0);
          }
          val = Number(val.toFixed(Math.min(10, Math.max(0, decimals))));
        }
      }
      val = Math.max(min, Math.min(max, val));
      const nextStr = String(val);
      if (String(rangeEl.value) !== nextStr) {
        const valueDesc = (typeof HTMLInputElement !== 'undefined' && HTMLInputElement.prototype)
          ? Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')
          : null;
        if (valueDesc && typeof valueDesc.set === 'function') {
          valueDesc.set.call(rangeEl, nextStr);
        } else {
          rangeEl.value = nextStr;
        }
        rangeEl.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
      }
      if (commitChange) {
        rangeEl.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
      }
      return true;
    } catch (_) {
      return false;
    }
  }

  function createSyntheticDataTransfer() {
    const store = Object.create(null);
    return {
      dropEffect: 'move',
      effectAllowed: 'all',
      files: [],
      items: [],
      types: [],
      setData: function(type, val) {
        const k = String(type || '');
        store[k] = String(val == null ? '' : val);
        if (this.types.indexOf(k) === -1) this.types.push(k);
      },
      getData: function(type) {
        const k = String(type || '');
        return Object.prototype.hasOwnProperty.call(store, k) ? store[k] : '';
      },
      clearData: function(type) {
        if (type === undefined) {
          for (const k in store) delete store[k];
          this.types.length = 0;
        } else {
          const k = String(type || '');
          delete store[k];
          const idx = this.types.indexOf(k);
          if (idx !== -1) this.types.splice(idx, 1);
        }
      },
      setDragImage: function() {}
    };
  }

  function dispatchHtml5DragEvent(target, type, pt, dataTransfer) {
    if (!target || typeof target.dispatchEvent !== 'function') return true;
    try {
      const opts = {
        bubbles: true,
        cancelable: type === 'dragstart' || type === 'dragenter' || type === 'dragover' || type === 'drop',
        composed: true,
        view: window,
        clientX: pt.clientX,
        clientY: pt.clientY,
        screenX: pt.clientX,
        screenY: pt.clientY,
        dataTransfer: dataTransfer
      };
      let ev;
      if (typeof DragEvent === 'function') {
        try {
          ev = new DragEvent(type, opts);
        } catch (_) {
          ev = new MouseEvent(type, opts);
          try { Object.defineProperty(ev, 'dataTransfer', { value: dataTransfer, configurable: true }); } catch (_) {}
        }
      } else {
        ev = new MouseEvent(type, opts);
        try { Object.defineProperty(ev, 'dataTransfer', { value: dataTransfer, configurable: true }); } catch (_) {}
      }
      return target.dispatchEvent(ev);
    } catch (_) {
      return true;
    }
  }

  window.__canvaliteMouseHover = function(normX, normY) {
    try {
      const pt = resolveClientPoint(normX, normY);
      const target = pt.target;
      if (!target) return;
      const prev = window.__canvaliteLastHoverTarget;
      const base = buildPointerOpts(pt, 0, 0);
      if (prev && prev !== target) {
        try {
          prev.dispatchEvent(createPointerEvent('pointerout', base));
          prev.dispatchEvent(new MouseEvent('mouseout', base));
        } catch (_) {}
      }
      if (prev !== target) {
        try {
          target.dispatchEvent(createPointerEvent('pointerover', base));
          target.dispatchEvent(new MouseEvent('mouseover', base));
        } catch (_) {}
      }
      window.__canvaliteLastHoverTarget = target;
      target.dispatchEvent(createPointerEvent('pointermove', base));
      target.dispatchEvent(new MouseEvent('mousemove', base));
    } catch (_) {}
  };

  window.__canvaliteMouseLeftClick = function(normX, normY, clickCount, ctrlKey, shiftKey, altKey) {
    try {
      const pt = resolveClientPoint(normX, normY);
      const target = pt.target;
      if (!target) return 'miss';
      if (isCrossOriginFrame(target)) return 'iframe';

      const mods = { ctrlKey: !!ctrlKey, shiftKey: !!shiftKey, altKey: !!altKey };
      const detail = clickCount || 1;
      const downOpts = buildPointerOpts(pt, 1, detail, mods);
      const upOpts = buildPointerOpts(pt, 0, detail, mods);

      window.__canvaliteSyntheticPointerActive = true;
      window.__canvaliteLastSyntheticPointerTs = Date.now();
      try {
        try { target.dispatchEvent(createPointerEvent('pointerover', upOpts)); } catch (_) {}
        target.dispatchEvent(createPointerEvent('pointerdown', downOpts));
        target.dispatchEvent(new MouseEvent('mousedown', downOpts));

        const focusable = target.closest ? (target.closest('input,textarea,select,[contenteditable="true"],button,a,[tabindex]') || target) : target;
        if (focusable && typeof focusable.focus === 'function') {
          try { focusable.focus({ preventScroll: true }); } catch (_) {}
        }

        if (target.tagName === 'INPUT' && String(target.type || '').toLowerCase() === 'range') {
          updateRangeInputFromPoint(target, pt.clientX, pt.clientY, true);
        }

        const upTarget = (window.__canvaliteCapturedEl && window.__canvaliteCapturedEl.isConnected !== false) ? window.__canvaliteCapturedEl : target;
        upTarget.dispatchEvent(createPointerEvent('pointerup', upOpts));
        upTarget.dispatchEvent(new MouseEvent('mouseup', upOpts));
        target.dispatchEvent(new MouseEvent('click', upOpts));
        if (detail >= 2) {
          target.dispatchEvent(new MouseEvent('dblclick', upOpts));
        }

        if (focusable && (focusable.tagName === 'INPUT' || focusable.tagName === 'TEXTAREA' || focusable.isContentEditable)) {
          if (window.CanvaLiteNative && window.CanvaLiteNative.requestSoftKeyboard) {
            window.CanvaLiteNative.requestSoftKeyboard();
          }
        }
      } finally {
        window.__canvaliteSyntheticPointerActive = false;
        window.__canvaliteCapturedEl = null;
      }
      return 'ok';
    } catch (_) {
      return 'err';
    }
  };

  window.__canvaliteMouseDragStart = function(normX, normY, ctrlKey, shiftKey, altKey) {
    try {
      const pt = resolveClientPoint(normX, normY);
      const target = pt.target;
      if (!target) return;
      const mods = { ctrlKey: !!ctrlKey, shiftKey: !!shiftKey, altKey: !!altKey };
      const downOpts = buildPointerOpts(pt, 1, 1, mods);

      const rangeEl = (target.tagName === 'INPUT' && String(target.type || '').toLowerCase() === 'range') ? target : null;
      let dragSourceEl = null;
      try {
        dragSourceEl = target.closest ? target.closest('[draggable="true"]') : (target.draggable ? target : null);
      } catch (_) {}

      window.__canvaliteCapturedEl = null;
      window.__canvaliteDragState = {
        active: true,
        target: target,
        downX: pt.clientX,
        downY: pt.clientY,
        lastX: pt.clientX,
        lastY: pt.clientY,
        rangeEl: rangeEl,
        dragSourceEl: dragSourceEl,
        html5Started: false,
        lastDragOverEl: null,
        lastDragOverCanceled: false,
        mouseDownCanceled: false,
        dataTransfer: null
      };

      window.__canvaliteSyntheticPointerActive = true;
      window.__canvaliteLastSyntheticPointerTs = Date.now();
      try {
        if (window.__canvaliteLastHoverTarget !== target) {
          try {
            target.dispatchEvent(createPointerEvent('pointerover', buildPointerOpts(pt, 0, 0, mods)));
            target.dispatchEvent(new MouseEvent('mouseover', buildPointerOpts(pt, 0, 0, mods)));
            window.__canvaliteLastHoverTarget = target;
          } catch (_) {}
        }
        target.dispatchEvent(createPointerEvent('pointerdown', downOpts));
        const mouseDownNotCanceled = target.dispatchEvent(new MouseEvent('mousedown', downOpts));
        window.__canvaliteDragState.mouseDownCanceled = !mouseDownNotCanceled;
        if (rangeEl) {
          try { rangeEl.focus({ preventScroll: true }); } catch (_) {}
          updateRangeInputFromPoint(rangeEl, pt.clientX, pt.clientY, false);
        }
      } finally {
        window.__canvaliteSyntheticPointerActive = false;
      }
    } catch (_) {}
  };

  window.__canvaliteMouseDragMove = function(normX, normY, ctrlKey, shiftKey, altKey) {
    try {
      const st = window.__canvaliteDragState;
      if (!st || !st.active) return;
      const pt = resolveClientPoint(normX, normY);
      const capturedEl = (window.__canvaliteCapturedEl && window.__canvaliteCapturedEl.isConnected !== false) ? window.__canvaliteCapturedEl : null;
      const dragTarget = (st.target && st.target.isConnected !== false) ? st.target : null;
      const underEl = pt.target || document.body || document.documentElement;
      const primaryEl = capturedEl || dragTarget || underEl;
      const mods = { ctrlKey: !!ctrlKey, shiftKey: !!shiftKey, altKey: !!altKey };
      const dx = pt.clientX - (typeof st.lastX === 'number' ? st.lastX : pt.clientX);
      const dy = pt.clientY - (typeof st.lastY === 'number' ? st.lastY : pt.clientY);
      st.lastX = pt.clientX;
      st.lastY = pt.clientY;

      window.__canvaliteSyntheticPointerActive = true;
      window.__canvaliteLastSyntheticPointerTs = Date.now();
      try {
        dispatchAcrossTargets(function(bubbles, withMovement) {
          const extra = withMovement
            ? Object.assign({ movementX: dx, movementY: dy, bubbles: bubbles }, mods)
            : Object.assign({ movementX: 0, movementY: 0, bubbles: bubbles }, mods);
          return createPointerEvent('pointermove', buildPointerOpts(pt, 1, 0, extra));
        }, primaryEl, underEl);

        dispatchAcrossTargets(function(bubbles, withMovement) {
          const extra = withMovement
            ? Object.assign({ movementX: dx, movementY: dy, bubbles: bubbles }, mods)
            : Object.assign({ movementX: 0, movementY: 0, bubbles: bubbles }, mods);
          return new MouseEvent('mousemove', buildPointerOpts(pt, 1, 0, extra));
        }, primaryEl, underEl);

        if (st.rangeEl) {
          updateRangeInputFromPoint(st.rangeEl, pt.clientX, pt.clientY, false);
        }

        if (st.dragSourceEl && !st.mouseDownCanceled) {
          if (!st.html5Started && Math.hypot(pt.clientX - st.downX, pt.clientY - st.downY) >= 4) {
            const dt = (typeof DataTransfer === 'function') ? new DataTransfer() : createSyntheticDataTransfer();
            const dragStartNotCanceled = dispatchHtml5DragEvent(st.dragSourceEl, 'dragstart', pt, dt);
            if (dragStartNotCanceled !== false) {
              st.html5Started = true;
              st.dataTransfer = dt;
            }
          }
          if (st.html5Started) {
            const overEl = underEl;
            if (overEl !== st.lastDragOverEl) {
              if (st.lastDragOverEl) {
                dispatchHtml5DragEvent(st.lastDragOverEl, 'dragleave', pt, st.dataTransfer);
              }
              dispatchHtml5DragEvent(overEl, 'dragenter', pt, st.dataTransfer);
              st.lastDragOverEl = overEl;
            }
            dispatchHtml5DragEvent(st.dragSourceEl, 'drag', pt, st.dataTransfer);
            const dragOverNotCanceled = dispatchHtml5DragEvent(overEl, 'dragover', pt, st.dataTransfer);
            st.lastDragOverCanceled = !dragOverNotCanceled;
          }
        }
      } finally {
        window.__canvaliteSyntheticPointerActive = false;
      }
    } catch (_) {}
  };

  window.__canvaliteMouseDragEnd = function(normX, normY, ctrlKey, shiftKey, altKey) {
    try {
      const st = window.__canvaliteDragState;
      const pt = resolveClientPoint(normX, normY);
      const capturedEl = (window.__canvaliteCapturedEl && window.__canvaliteCapturedEl.isConnected !== false) ? window.__canvaliteCapturedEl : null;
      const dragTarget = (st && st.target && st.target.isConnected !== false) ? st.target : null;
      const underEl = pt.target || document.body || document.documentElement;
      const primaryEl = capturedEl || dragTarget || underEl;
      const mods = { ctrlKey: !!ctrlKey, shiftKey: !!shiftKey, altKey: !!altKey };

      window.__canvaliteSyntheticPointerActive = true;
      window.__canvaliteLastSyntheticPointerTs = Date.now();
      try {
        if (st && st.html5Started) {
          const dropTarget = pt.target || st.lastDragOverEl || document.body;
          if (st.lastDragOverCanceled && dropTarget) {
            dispatchHtml5DragEvent(dropTarget, 'drop', pt, st.dataTransfer);
          }
          if (st.dragSourceEl) {
            dispatchHtml5DragEvent(st.dragSourceEl, 'dragend', pt, st.dataTransfer);
          }
        }

        if (st && st.rangeEl) {
          updateRangeInputFromPoint(st.rangeEl, pt.clientX, pt.clientY, true);
        }

        dispatchAcrossTargets(function(bubbles) {
          return createPointerEvent('pointerup', buildPointerOpts(pt, 0, 1, Object.assign({ bubbles: bubbles }, mods)));
        }, primaryEl, underEl);

        dispatchAcrossTargets(function(bubbles) {
          return new MouseEvent('mouseup', buildPointerOpts(pt, 0, 1, Object.assign({ bubbles: bubbles }, mods)));
        }, primaryEl, underEl);

        if (capturedEl) {
          window.__canvaliteCapturedEl = null;
          try {
            capturedEl.dispatchEvent(createPointerEvent('lostpointercapture', { bubbles: true, cancelable: false, composed: true, view: window }));
          } catch (_) {}
        }

        if (st && Math.hypot(pt.clientX - st.downX, pt.clientY - st.downY) < 6 && !st.rangeEl && !st.html5Started) {
          const clickTarget = underEl || primaryEl;
          if (clickTarget && typeof clickTarget.dispatchEvent === 'function') {
            clickTarget.dispatchEvent(new MouseEvent('click', buildPointerOpts(pt, 0, 1, mods)));
          }
        }
      } finally {
        window.__canvaliteSyntheticPointerActive = false;
        window.__canvaliteCapturedEl = null;
        window.__canvaliteDragState = {
          active: false,
          target: null,
          downX: 0,
          downY: 0,
          lastX: 0,
          lastY: 0,
          rangeEl: null,
          dragSourceEl: null,
          html5Started: false,
          lastDragOverEl: null,
          lastDragOverCanceled: false,
          mouseDownCanceled: false,
          dataTransfer: null
        };
      }
    } catch (_) {}
  };

  window.__canvaliteRightClick = function(normX, normY) {
    try {
      const pt = resolveClientPoint(normX, normY);
      const target = pt.target;
      if (!target) return;
      const downOpts = buildPointerOpts(pt, 2, 1);
      const upOpts = buildPointerOpts(pt, 0, 1, { button: 2 });
      window.__canvaliteSyntheticPointerActive = true;
      window.__canvaliteLastSyntheticPointerTs = Date.now();
      try {
        target.dispatchEvent(createPointerEvent('pointerdown', downOpts));
        target.dispatchEvent(new MouseEvent('mousedown', downOpts));
        target.dispatchEvent(createPointerEvent('pointerup', upOpts));
        target.dispatchEvent(new MouseEvent('mouseup', upOpts));
        target.dispatchEvent(new MouseEvent('contextmenu', downOpts));
      } finally {
        window.__canvaliteSyntheticPointerActive = false;
        window.__canvaliteCapturedEl = null;
      }
    } catch (_) {}
  };

  if (!window.__canvaliteWheelTrackerInstalled) {
    window.__canvaliteWheelTrackerInstalled = true;
    window.__canvaliteLastWheelTs = window.__canvaliteLastWheelTs || 0;
    window.__canvaliteLastWheelDefaultPrevented = !!window.__canvaliteLastWheelDefaultPrevented;
    window.__canvaliteLastWheelCtrl = !!window.__canvaliteLastWheelCtrl;
    window.__canvaliteLastWheelCanceled = !!window.__canvaliteLastWheelCanceled;
    window.__canvaliteLastTrustedWheelTs = window.__canvaliteLastTrustedWheelTs || 0;
    window.__canvaliteLastTrustedWheelDefaultPrevented = !!window.__canvaliteLastTrustedWheelDefaultPrevented;
    window.__canvaliteLastTrustedWheelCtrl = !!window.__canvaliteLastTrustedWheelCtrl;
    window.__canvaliteLastTrustedCtrlWheelSeq = window.__canvaliteLastTrustedCtrlWheelSeq || 0;
    window.__canvaliteLastConsumedCtrlWheelSeq = window.__canvaliteLastConsumedCtrlWheelSeq || 0;
    window.addEventListener('wheel', function(e) {
      var now = Date.now();
      window.__canvaliteLastWheelTs = now;
      window.__canvaliteLastWheelCtrl = !!(e && e.ctrlKey);
      window.__canvaliteLastWheelDefaultPrevented = !!(e && e.defaultPrevented);
      if (e && e.isTrusted) {
        window.__canvaliteLastTrustedWheelTs = now;
        window.__canvaliteLastTrustedWheelCtrl = !!(e && e.ctrlKey);
        window.__canvaliteLastTrustedWheelDefaultPrevented = !!(e && e.defaultPrevented);
        if (e.ctrlKey) {
          window.__canvaliteLastTrustedCtrlWheelSeq = (window.__canvaliteLastTrustedCtrlWheelSeq || 0) + 1;
        }
        Promise.resolve().then(function() {
          if (e.defaultPrevented) {
            window.__canvaliteLastWheelDefaultPrevented = true;
            window.__canvaliteLastTrustedWheelDefaultPrevented = true;
            window.__canvaliteLastWheelCanceled = true;
          }
        });
      }
    }, { capture: true, passive: true });
    window.addEventListener('wheel', function(e) {
      var now = Date.now();
      window.__canvaliteLastWheelTs = now;
      window.__canvaliteLastWheelDefaultPrevented = !!(e && e.defaultPrevented);
      window.__canvaliteLastWheelCtrl = !!(e && e.ctrlKey);
      window.__canvaliteLastWheelCanceled = !!(e && e.defaultPrevented);
      if (e && e.isTrusted) {
        window.__canvaliteLastTrustedWheelTs = now;
        window.__canvaliteLastTrustedWheelDefaultPrevented = !!(e && e.defaultPrevented);
        window.__canvaliteLastTrustedWheelCtrl = !!(e && e.ctrlKey);
      }
    }, { capture: false, passive: true });
  }

  window.__canvaliteWheelFallback = function(normX, normY, deltaX, deltaY, ctrlKey) {
    try {
      if (!ctrlKey && (Date.now() - (window.__canvaliteLastTrustedWheelTs || window.__canvaliteLastWheelTs || 0) < 35)) {
        return window.__canvaliteLastWheelCanceled ? 'canceled' : 'skipped';
      }
      const pt = resolveClientPoint(normX, normY);
      const target = pt.target;
      if (!target) return 'miss';
      const wheelEv = new WheelEvent('wheel', {
        bubbles: true, cancelable: true, composed: true, view: window,
        clientX: pt.clientX, clientY: pt.clientY,
        deltaX: deltaX, deltaY: deltaY, deltaMode: 0,
        ctrlKey: !!ctrlKey
      });
      const notCanceled = target.dispatchEvent(wheelEv);
      window.__canvaliteLastWheelCanceled = !notCanceled;
      window.__canvaliteLastWheelDefaultPrevented = !notCanceled;
      window.__canvaliteLastWheelCtrl = !!ctrlKey;
      if (!notCanceled) {
        return 'canceled';
      }
      if (!ctrlKey) {
        let el = target;
        while (el && el !== document.documentElement) {
          const st = getComputedStyle(el);
          const canScrollY = (st.overflowY === 'auto' || st.overflowY === 'scroll') && el.scrollHeight > el.clientHeight;
          const canScrollX = (st.overflowX === 'auto' || st.overflowX === 'scroll') && el.scrollWidth > el.clientWidth;
          if ((deltaY !== 0 && canScrollY) || (deltaX !== 0 && canScrollX)) {
            el.scrollBy(deltaX, deltaY);
            return 'scrolled';
          }
          el = el.parentElement;
        }
        window.scrollBy(deltaX, deltaY);
      }
      return 'scrolled';
    } catch (_) {
      return 'error';
    }
  };

  // 6. Desktop Keyboard Shortcut Fallback
  window.__canvaliteDispatchShortcut = function(action) {
    try {
      const target = document.activeElement || document.body || document.documentElement;
      const fire = function(key, code, keyCode, ctrl, shift) {
        const opts = {
          key: key, code: code, keyCode: keyCode, which: keyCode,
          ctrlKey: !!ctrl, shiftKey: !!shift, bubbles: true, cancelable: true
        };
        target.dispatchEvent(new KeyboardEvent('keydown', opts));
        target.dispatchEvent(new KeyboardEvent('keyup', opts));
      };
      if (action === 'undo') fire('z', 'KeyZ', 90, true, false);
      else if (action === 'redo') fire('z', 'KeyZ', 90, true, true);
      else if (action === 'copy') { try { document.execCommand('copy'); } catch (_) {} fire('c', 'KeyC', 67, true, false); }
      else if (action === 'paste') { try { document.execCommand('paste'); } catch (_) {} fire('v', 'KeyV', 86, true, false); }
      else if (action === 'delete') { fire('Delete', 'Delete', 46, false, false); fire('Backspace', 'Backspace', 8, false, false); }
      else if (action === 'select_all') fire('a', 'KeyA', 65, true, false);
    } catch (_) {}
  };
})();
""".trimIndent()
    }

    fun buildViewportUpdateCall(
        desktopWidthPx: Int,
        fitScale: Float,
        forceReplace: Boolean = false
    ): String {
        val safeWidth = desktopWidthPx.coerceIn(1024, 2560)
        val safeScale = String.format(Locale.US, "%.4f", fitScale.coerceIn(0.05f, 3.0f))
        return "window.__canvaliteSetViewport && window.__canvaliteSetViewport($safeWidth, $safeScale, $forceReplace);"
    }
}
