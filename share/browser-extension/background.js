const HOST_NAME = "com.omalexy.handoff";
let nativePort = null;
let reconnectTimer = null;
let lastSentUrl = "";
let debounceTimer = null;

function ensureNativePort() {
  if (nativePort) return nativePort;
  try {
    nativePort = chrome.runtime.connectNative(HOST_NAME);
    nativePort.onMessage.addListener((msg) => {
      if (msg && msg.reqId && msg.cmd) {
        handleBridgeCommand(msg)
          .then((res) => {
            try { nativePort && nativePort.postMessage({ reqId: msg.reqId, ...res }); } catch (_e) {}
          })
          .catch((err) => {
            try { nativePort && nativePort.postMessage({ reqId: msg.reqId, ok: false, error: String(err) }); } catch (_e) {}
          });
      }
    });
    nativePort.onDisconnect.addListener(() => {
      void chrome.runtime.lastError;
      nativePort = null;
      if (!reconnectTimer) {
        reconnectTimer = setTimeout(() => {
          reconnectTimer = null;
          ensureNativePort();
        }, 1500);
      }
    });
  } catch (_e) {
    nativePort = null;
  }
  return nativePort;
}

function pushTab(tab) {
  if (!tab || tab.incognito || !tab.url) return;
  if (!tab.url.startsWith("http://") && !tab.url.startsWith("https://")) return;
  if (tab.url === lastSentUrl) return;
  lastSentUrl = tab.url;

  const port = ensureNativePort();
  if (port) {
    try {
      port.postMessage({ type: "handoff.laptop_tab", url: tab.url, title: tab.title || "" });
      return;
    } catch (_e) {}
  }
  chrome.runtime.sendNativeMessage(
    HOST_NAME,
    { type: "handoff.laptop_tab", url: tab.url, title: tab.title || "" },
    () => { void chrome.runtime.lastError; }
  );
}

function scheduleActiveTabPush() {
  if (debounceTimer) clearTimeout(debounceTimer);
  debounceTimer = setTimeout(() => {
    chrome.tabs.query({ active: true, lastFocusedWindow: true }, (tabs) => {
      if (tabs && tabs[0]) pushTab(tabs[0]);
    });
  }, 450);
}

chrome.tabs.onActivated.addListener(() => scheduleActiveTabPush());
chrome.tabs.onUpdated.addListener((_tabId, changeInfo, tab) => {
  if (tab && tab.active && (changeInfo.url || changeInfo.status === "complete")) {
    scheduleActiveTabPush();
  }
});
chrome.action.onClicked.addListener((tab) => {
  lastSentUrl = "";
  pushTab(tab);
});

async function resolveTargetTab(msg) {
  const allTabs = await chrome.tabs.query({});
  if (msg.tabId) {
    const t = allTabs.find((x) => x.id === msg.tabId);
    if (t) return t;
  }
  if (msg.urlMatch) {
    const needle = String(msg.urlMatch).toLowerCase();
    const matches = allTabs.filter((t) => (t.url || "").toLowerCase().includes(needle));
    const activeMatch = matches.find((t) => t.active);
    if (activeMatch) return activeMatch;
    if (matches.length > 0) return matches[matches.length - 1];
  }
  const activeFocused = await chrome.tabs.query({ active: true, lastFocusedWindow: true });
  if (activeFocused && activeFocused[0]) return activeFocused[0];
  const anyActive = allTabs.filter((t) => t.active && (t.url || "").startsWith("http"));
  return anyActive[0] || allTabs.find((t) => (t.url || "").startsWith("http")) || allTabs[0] || null;
}

function waitForTabComplete(tabId, timeoutMs = 8000) {
  return new Promise((resolve) => {
    let done = false;
    const finish = (tab) => {
      if (done) return;
      done = true;
      chrome.tabs.onUpdated.removeListener(onUpd);
      resolve(tab || null);
    };
    const onUpd = (id, info, tab) => {
      if (id === tabId && info.status === "complete") finish(tab);
    };
    chrome.tabs.onUpdated.addListener(onUpd);
    chrome.tabs.get(tabId, (tab) => {
      if (!chrome.runtime.lastError && tab && tab.status === "complete") finish(tab);
    });
    setTimeout(() => {
      chrome.tabs.get(tabId, (t) => finish(t));
    }, timeoutMs);
  });
}

async function execInTab(tabId, func, args = []) {
  const results = await chrome.scripting.executeScript({
    target: { tabId },
    func,
    args,
  });
  return results && results[0] ? results[0].result : null;
}

async function handleBridgeCommand(msg) {
  const cmd = msg.cmd;
  if (cmd === "ping") {
    return { ok: true, ext: "omalexy-web-bridge" };
  }
  if (cmd === "list_tabs") {
    const tabs = await chrome.tabs.query({});
    return {
      ok: true,
      tabs: tabs.map((t) => ({
        id: t.id,
        windowId: t.windowId,
        active: Boolean(t.active),
        title: t.title || "",
        url: t.url || "",
      })),
    };
  }
  if (cmd === "open_url") {
    let url = String(msg.url || "").trim();
    if (!url) return { ok: false, error: "missing url" };
    if (!/^https?:\/\//i.test(url)) url = "https://" + url;
    let tab;
    if (msg.newTab) {
      tab = await chrome.tabs.create({ url, active: true });
    } else {
      const cur = await resolveTargetTab(msg);
      if (cur && cur.id) {
        tab = await chrome.tabs.update(cur.id, { url, active: true });
      } else {
        tab = await chrome.tabs.create({ url, active: true });
      }
    }
    if (msg.wait !== false && tab && tab.id) {
      await waitForTabComplete(tab.id, Number(msg.timeoutMs) || 8000);
    }
    return { ok: true, tabId: tab ? tab.id : 0, url };
  }

  const tab = await resolveTargetTab(msg);
  if (!tab || !tab.id) return { ok: false, error: "no active browser tab found" };
  if (!(tab.url || "").startsWith("http://") && !(tab.url || "").startsWith("https://")) {
    return { ok: false, error: "tab URL is not scriptable: " + (tab.url || "") };
  }

  if (cmd === "get_dom") {
    const res = await execInTab(tab.id, () => {
      function deepCollect(root, out) {
        const els = root.querySelectorAll(
          "input, textarea, select, button, a[href], [role='button'], [role='searchbox'], [role='textbox'], [role='link'], ytmusic-play-button-renderer"
        );
        for (const el of els) out.push(el);
        for (const host of root.querySelectorAll("*")) {
          if (host.shadowRoot) deepCollect(host.shadowRoot, out);
        }
      }
      const all = [];
      deepCollect(document, all);
      const visible = [];
      let idx = 0;
      for (const el of all) {
        const r = el.getBoundingClientRect();
        if (r.width < 4 || r.height < 4 || r.bottom < 0 || r.top > window.innerHeight * 2) continue;
        const style = getComputedStyle(el);
        if (style.visibility === "hidden" || style.display === "none") continue;
        el.setAttribute("data-omalexy-idx", String(idx));
        const tag = el.tagName.toLowerCase();
        const role = el.getAttribute("role") || "";
        const aria = el.getAttribute("aria-label") || "";
        const ph = el.getAttribute("placeholder") || "";
        const text = (el.innerText || el.value || "").replace(/\s+/g, " ").trim().slice(0, 80);
        if (!text && !aria && !ph && tag !== "input" && tag !== "textarea") continue;
        visible.push({ idx, tag, role, aria, placeholder: ph, text });
        idx++;
        if (visible.length >= 60) break;
      }
      return { url: location.href, title: document.title, elements: visible };
    });
    return { ok: true, tabId: tab.id, ...res };
  }

  if (cmd === "type") {
    const res = await execInTab(
      tab.id,
      (selectorHint, text, submit) => {
        function collectRoots(root, out = []) {
          out.push(root);
          for (const h of root.querySelectorAll("*")) {
            if (h.shadowRoot) collectRoots(h.shadowRoot, out);
          }
          return out;
        }
        function deepFindAll(roots, selector) {
          const out = [];
          for (const r of roots) out.push(...r.querySelectorAll(selector));
          return out;
        }
        const isVis = (el) => {
          const r = el.getBoundingClientRect();
          if (r.width <= 4 || r.height <= 4) return false;
          const st = getComputedStyle(el);
          return st.display !== "none" && st.visibility !== "hidden";
        };
        const roots = collectRoots(document);
        let target = null;
        if (selectorHint) {
          try {
            const direct = deepFindAll(roots, selectorHint).filter(isVis);
            if (direct.length) target = direct[0];
          } catch (_e) {}
          if (!target) {
            const needle = selectorHint.toLowerCase();
            const inputs = deepFindAll(roots, "input, textarea, [role='searchbox'], [role='textbox'], [contenteditable='true']").filter(isVis);
            target = inputs.find((el) =>
              (el.getAttribute("placeholder") || "").toLowerCase().includes(needle) ||
              (el.getAttribute("aria-label") || "").toLowerCase().includes(needle) ||
              (el.getAttribute("name") || "").toLowerCase().includes(needle)
            ) || null;
          }
        }
        if (!target) {
          const searchCandidates = deepFindAll(
            roots,
            "ytmusic-search-box input#input, input#search, input[name='search_query'], input[type='search'], [role='searchbox'], input[placeholder*='Search' i], input[aria-label*='Search' i], input[type='text'], input:not([type])"
          ).filter(isVis);
          target = searchCandidates[0] || null;
        }
        if (!target) {
          // On YouTube Music, search input stays collapsed behind a search icon button on narrow screens.
          const openSearchBtn = deepFindAll(
            roots,
            "ytmusic-search-box button, ytmusic-search-box tp-yt-paper-icon-button, button[aria-label*='Search' i]"
          ).filter(isVis)[0];
          if (openSearchBtn) openSearchBtn.click();
          const retry = deepFindAll(
            collectRoots(document),
            "ytmusic-search-box input#input, input[placeholder*='Search' i], input[type='search']"
          ).filter(isVis);
          target = retry[0] || null;
        }
        if (!target) return { ok: false, error: "no matching input field found" };

        target.focus();
        target.click();
        if (target.isContentEditable) {
          target.textContent = text;
        } else {
          const proto = target.tagName === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
          const desc = Object.getOwnPropertyDescriptor(proto, "value");
          if (desc && desc.set) desc.set.call(target, text);
          else target.value = text;
        }
        target.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
        target.dispatchEvent(new Event("change", { bubbles: true, composed: true }));

        if (submit) {
          for (const type of ["keydown", "keypress", "keyup"]) {
            target.dispatchEvent(
              new KeyboardEvent(type, { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true, composed: true })
            );
          }
          if (target.form && typeof target.form.requestSubmit === "function") {
            try { target.form.requestSubmit(); } catch (_e) {}
          }
        }
        return { ok: true, typed: text, url: location.href };
      },
      [msg.selector || "", String(msg.text || ""), Boolean(msg.submit !== false)]
    );
    return { tabId: tab.id, ...(res || { ok: false, error: "script failed" }) };
  }

  if (cmd === "click" || cmd === "wait_click") {
    const timeoutMs = cmd === "wait_click" ? (Number(msg.timeoutMs) || 6000) : 0;
    const res = await execInTab(
      tab.id,
      async (selectorHint, timeout) => {
        function collectRoots(root, out = []) {
          out.push(root);
          for (const h of root.querySelectorAll("*")) {
            if (h.shadowRoot) collectRoots(h.shadowRoot, out);
          }
          return out;
        }
        function deepFindAll(roots, selector) {
          const out = [];
          for (const r of roots) out.push(...r.querySelectorAll(selector));
          return out;
        }
        const isVis = (el) => {
          const r = el.getBoundingClientRect();
          if (r.width <= 4 || r.height <= 4) return false;
          const st = getComputedStyle(el);
          return st.display !== "none" && st.visibility !== "hidden";
        };
        const findOne = () => {
          const roots = collectRoots(document);
          if (/^\d+$/.test(selectorHint)) {
            const byIdx = deepFindAll(roots, `[data-omalexy-idx='${selectorHint}']`).filter(isVis);
            if (byIdx.length) return byIdx[0];
          }
          try {
            const direct = deepFindAll(roots, selectorHint).filter(isVis);
            if (direct.length) return direct[0];
          } catch (_e) {}
          const needle = selectorHint.toLowerCase();
          const clickables = deepFindAll(
            roots,
            "button, a[href], [role='button'], ytmusic-play-button-renderer, input[type='submit']"
          ).filter(isVis);
          return clickables.find((el) => {
            const txt = (el.innerText || el.getAttribute("aria-label") || el.getAttribute("title") || "").toLowerCase();
            return txt.includes(needle);
          }) || null;
        };

        const deadline = Date.now() + timeout;
        let el = findOne();
        while (!el && Date.now() < deadline) {
          await new Promise((r) => setTimeout(r, 120));
          el = findOne();
        }
        if (!el) return { ok: false, error: "element not found: " + selectorHint };
        el.scrollIntoView({ block: "center" });
        el.click();
        return {
          ok: true,
          clicked: (el.innerText || el.getAttribute("aria-label") || el.tagName).replace(/\s+/g, " ").trim().slice(0, 80),
        };
      },
      [String(msg.selector || msg.text || ""), timeoutMs]
    );
    return { tabId: tab.id, ...(res || { ok: false, error: "script failed" }) };
  }

  if (cmd === "search_and_play") {
    const query = String(msg.query || "").trim();
    if (!query) return { ok: false, error: "missing search query" };
    // Make sure the tab is active and ready.
    await chrome.tabs.update(tab.id, { active: true });
    await waitForTabComplete(tab.id, 6000);

    const res = await execInTab(
      tab.id,
      async (q) => {
        const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
        function collectRoots(root, out = []) {
          out.push(root);
          for (const h of root.querySelectorAll("*")) {
            if (h.shadowRoot) collectRoots(h.shadowRoot, out);
          }
          return out;
        }
        function deepFindAll(roots, selector) {
          const out = [];
          for (const r of roots) out.push(...r.querySelectorAll(selector));
          return out;
        }
        const isVis = (el) => {
          const r = el.getBoundingClientRect();
          if (r.width <= 4 || r.height <= 4) return false;
          const st = getComputedStyle(el);
          return st.display !== "none" && st.visibility !== "hidden";
        };
        const setAndSubmit = (input) => {
          input.focus();
          input.click();
          const desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value");
          if (desc && desc.set) desc.set.call(input, q);
          else input.value = q;
          input.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
          input.dispatchEvent(new Event("change", { bubbles: true, composed: true }));
          for (const type of ["keydown", "keypress", "keyup"]) {
            input.dispatchEvent(
              new KeyboardEvent(type, { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true, composed: true })
            );
          }
          if (input.form && typeof input.form.requestSubmit === "function") {
            try { input.form.requestSubmit(); } catch (_e) {}
          }
        };

        const host = location.hostname.toLowerCase();
        // Step 1: Click/expand search bar and submit query if not already on the search results for this query.
        if (host.includes("music.youtube.com")) {
          const curSearch = new URLSearchParams(location.search).get("q") || "";
          if (curSearch.toLowerCase() !== q.toLowerCase()) {
            const initialRoots = collectRoots(document);
            let input = deepFindAll(initialRoots, "ytmusic-search-box input#input, input[placeholder*='Search' i]").filter(isVis)[0];
            if (!input) {
              const toggleBtn = deepFindAll(initialRoots, "ytmusic-search-box button, ytmusic-search-box tp-yt-paper-icon-button, button[aria-label*='Search' i]").filter(isVis)[0];
              if (toggleBtn) {
                toggleBtn.click();
                await sleep(180);
              }
              input = deepFindAll(collectRoots(document), "ytmusic-search-box input#input, input[placeholder*='Search' i]").filter(isVis)[0];
            }
            if (input) {
              setAndSubmit(input);
              // Give SPA router a moment to navigate to /search?q=...
              await sleep(450);
              if (!location.pathname.includes("/search")) {
                location.href = "https://music.youtube.com/search?q=" + encodeURIComponent(q);
                return { ok: true, navigated: true };
              }
            } else {
              location.href = "https://music.youtube.com/search?q=" + encodeURIComponent(q);
              return { ok: true, navigated: true };
            }
          }

          // Step 2: Wait for first playable result on YouTube Music and click Play.
          const clickYtmPlay = async () => {
            const deadline = Date.now() + 8000;
            while (Date.now() < deadline) {
              const roots = collectRoots(document);
              const cardBtn = deepFindAll(
                roots,
                "ytmusic-card-shelf-renderer button[aria-label*='Play' i], ytmusic-card-shelf-renderer ytmusic-play-button-renderer #button, ytmusic-card-shelf-renderer ytmusic-play-button-renderer"
              ).filter(isVis)[0];
              if (cardBtn) {
                const card = cardBtn.closest("ytmusic-card-shelf-renderer");
                const title = (card?.querySelector(".title, yt-formatted-string.title")?.textContent || q).trim();
                cardBtn.scrollIntoView({ block: "center" });
                cardBtn.click();
                return { ok: true, played: title };
              }
              const row = deepFindAll(roots, "ytmusic-shelf-renderer ytmusic-responsive-list-item-renderer, ytmusic-responsive-list-item-renderer").filter(isVis)[0];
              if (row) {
                row.scrollIntoView({ block: "center" });
                row.dispatchEvent(new MouseEvent("mouseenter", { bubbles: true }));
                const rowPlay = row.querySelector("ytmusic-play-button-renderer #button, ytmusic-play-button-renderer button, ytmusic-play-button-renderer, ytmusic-item-thumbnail-overlay-renderer");
                const title = (row.querySelector("yt-formatted-string.title, a.yt-simple-endpoint")?.textContent || q).trim();
                if (rowPlay) {
                  rowPlay.click();
                  return { ok: true, played: title };
                }
                const link = row.querySelector("a.yt-simple-endpoint");
                if (link) {
                  link.click();
                  return { ok: true, played: title };
                }
              }
              await sleep(200);
            }
            return { ok: false, error: "timed out waiting for YouTube Music results" };
          };
          return await clickYtmPlay();
        }

        if (host.includes("youtube.com")) {
          const curQ = new URLSearchParams(location.search).get("search_query") || "";
          if (curQ.toLowerCase() !== q.toLowerCase()) {
            const input = deepFindAll(collectRoots(document), "input[name='search_query'], input#search").filter(isVis)[0];
            if (input) {
              setAndSubmit(input);
              await sleep(450);
            } else {
              location.href = "https://www.youtube.com/results?search_query=" + encodeURIComponent(q);
              return { ok: true, navigated: true };
            }
          }
          const deadline = Date.now() + 7000;
          while (Date.now() < deadline) {
            const firstVid = deepFindAll(collectRoots(document), "ytd-video-renderer a#video-title").filter(isVis)[0];
            if (firstVid) {
              const title = (firstVid.textContent || q).trim();
              firstVid.click();
              return { ok: true, played: title };
            }
            await sleep(200);
          }
          return { ok: false, error: "timed out waiting for YouTube results" };
        }

        // Generic website search + click first result
        const genericInput = deepFindAll(
          collectRoots(document),
          "input[type='search'], [role='searchbox'], input[placeholder*='Search' i], input[aria-label*='Search' i], input[type='text'], input:not([type])"
        ).filter(isVis)[0];
        if (!genericInput) return { ok: false, error: "no search bar found on page" };
        setAndSubmit(genericInput);
        return { ok: true, played: q };
      },
      [query]
    );

    if (res && res.navigated) {
      await waitForTabComplete(tab.id, 8000);
      // Run phase 2 once page finishes navigating to /search?q=...
      const phase2 = await execInTab(
        tab.id,
        async (q) => {
          const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
          function collectRoots(root, out = []) {
            out.push(root);
            for (const h of root.querySelectorAll("*")) {
              if (h.shadowRoot) collectRoots(h.shadowRoot, out);
            }
            return out;
          }
          function deepFindAll(roots, selector) {
            const out = [];
            for (const r of roots) out.push(...r.querySelectorAll(selector));
            return out;
          }
          const isVis = (el) => {
            const r = el.getBoundingClientRect();
            if (r.width <= 4 || r.height <= 4) return false;
            const st = getComputedStyle(el);
            return st.display !== "none" && st.visibility !== "hidden";
          };
          const deadline = Date.now() + 8000;
          while (Date.now() < deadline) {
            const roots = collectRoots(document);
            const btn = deepFindAll(
              roots,
              "ytmusic-card-shelf-renderer button[aria-label*='Play' i], ytmusic-card-shelf-renderer ytmusic-play-button-renderer #button, ytmusic-card-shelf-renderer ytmusic-play-button-renderer, ytd-video-renderer a#video-title"
            ).filter(isVis)[0];
            if (btn) {
              const title = (btn.closest("ytmusic-card-shelf-renderer, ytd-video-renderer")?.textContent || q)
                .replace(/\s+/g, " ")
                .trim()
                .slice(0, 80);
              btn.scrollIntoView({ block: "center" });
              btn.click();
              return { ok: true, played: title || q };
            }
            const row = deepFindAll(roots, "ytmusic-shelf-renderer ytmusic-responsive-list-item-renderer, ytmusic-responsive-list-item-renderer").filter(isVis)[0];
            if (row) {
              row.scrollIntoView({ block: "center" });
              row.dispatchEvent(new MouseEvent("mouseenter", { bubbles: true }));
              const rowPlay = row.querySelector("ytmusic-play-button-renderer #button, ytmusic-play-button-renderer button, ytmusic-play-button-renderer, ytmusic-item-thumbnail-overlay-renderer, a.yt-simple-endpoint");
              const title = (row.querySelector("yt-formatted-string.title, a.yt-simple-endpoint")?.textContent || q).trim();
              if (rowPlay) {
                rowPlay.click();
                return { ok: true, played: title || q };
              }
            }
            await sleep(200);
          }
          return { ok: false, error: "no playable result appeared" };
        },
        [query]
      );
      return { tabId: tab.id, ...(phase2 || { ok: false, error: "play failed" }) };
    }
    return { tabId: tab.id, ...(res || { ok: false, error: "search_and_play failed" }) };
  }

  return { ok: false, error: "unknown command: " + cmd };
}

ensureNativePort();
