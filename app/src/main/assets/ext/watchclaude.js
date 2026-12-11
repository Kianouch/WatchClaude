// Script injecté dans claude.ai par l'appli WatchClaude.
// Il ne lit que la page claude.ai et ne parle qu'à l'appli (messagerie native GeckoView).
// Rôle : taper la question dans claude.ai, l'envoyer, et renvoyer la réponse à l'écran rond.
(function () {
  "use strict";
  const port = browser.runtime.connectNative("watchclaude");
  const post = (m) => { try { port.postMessage(m); } catch (e) { /* appli fermée */ } };

  // --- 0. Vue complète lisible sur la montre ---
  // L'écran rond fait environ 225 px CSS de large : on met la page en page sur 320 px,
  // le moteur la réduit pour qu'elle tienne entière (au lieu d'une mise en page cassée).
  const VIEWPORT = "width=320";
  function fitViewport() {
    if (!document.head) return;
    let m = document.querySelector('meta[name="viewport"]');
    if (!m) {
      m = document.createElement("meta");
      m.setAttribute("name", "viewport");
      document.head.appendChild(m);
    }
    if (m.getAttribute("content") !== VIEWPORT) m.setAttribute("content", VIEWPORT);
  }

  // --- 1. Lecture de la page ---
  function replyNodes() {
    let nodes = document.querySelectorAll("[data-is-streaming]");
    if (nodes.length === 0) nodes = document.querySelectorAll(".font-claude-response, .font-claude-message");
    return nodes;
  }

  function textOf(el) {
    const t = (el.innerText || el.textContent || "");
    return t.replace(/\n{3,}/g, "\n\n").trim();
  }

  function lastReply() {
    const nodes = replyNodes();
    if (nodes.length === 0) return null;
    const el = nodes[nodes.length - 1];
    return {
      count: nodes.length,
      text: textOf(el),
      streaming: el.getAttribute("data-is-streaming") === "true"
    };
  }

  function lastQuestion() {
    const q = document.querySelectorAll('[data-testid="user-message"]');
    return q.length ? textOf(q[q.length - 1]) : "";
  }

  function composer() {
    return document.querySelector('div.ProseMirror[contenteditable="true"]')
        || document.querySelector('[contenteditable="true"][role="textbox"]')
        || document.querySelector('fieldset [contenteditable="true"]')
        || document.querySelector("textarea");
  }

  function sendButton() {
    const buttons = Array.from(document.querySelectorAll("button[aria-label]"));
    return buttons.find((b) => /^(send|envoyer)/i.test(b.getAttribute("aria-label") || "") && !b.disabled);
  }

  function isLogin() {
    return /^\/(login|logout|magic-link|onboarding|signup)/.test(location.pathname)
        || (!composer() && !!document.querySelector('input[type="email"]'));
  }

  // --- 2. Suivi de la réponse à la question posée depuis la montre ---
  let awaiting = null;   // { count, prev, last }
  let doneTimer = null;

  function track() {
    if (!awaiting) return;
    const r = lastReply();
    if (!r) return;
    const isNew = r.count > awaiting.count || (r.text !== awaiting.prev && (r.streaming || awaiting.count === 0));
    if (!isNew || !r.text) return;
    clearTimeout(doneTimer);
    if (r.streaming) {
      if (r.text !== awaiting.last) {
        awaiting.last = r.text;
        post({ type: "reply", text: r.text, streaming: true });
      }
      return;
    }
    // Fin de réponse : on attend qu'elle soit stable un instant.
    doneTimer = setTimeout(() => {
      const f = lastReply();
      if (!awaiting || !f || f.streaming) return;
      post({ type: "reply", text: f.text, streaming: false });
      awaiting = null;
    }, 1200);
  }

  let trackPending = null;
  const observer = new MutationObserver(() => {
    if (trackPending) return;
    trackPending = setTimeout(() => { trackPending = null; track(); }, 400);
  });
  function startObserver() {
    observer.observe(document.documentElement, {
      childList: true, subtree: true, characterData: true,
      attributes: true, attributeFilter: ["data-is-streaming"]
    });
  }
  if (document.documentElement) startObserver();
  else document.addEventListener("DOMContentLoaded", startObserver);

  function startAwaiting() {
    const r = lastReply();
    awaiting = { count: r ? r.count : 0, prev: r ? r.text : "", last: "" };
  }

  // --- 3. Poser une question ---
  function ask(text) {
    const el = composer();
    if (!el) { post({ type: "sent", ok: false, why: "composer" }); return; }
    startAwaiting();
    el.focus();
    if (el.tagName === "TEXTAREA") el.select();
    else document.execCommand("selectAll", false, null);
    document.execCommand("insertText", false, text);
    clickSendWhenReady((ok) => {
      if (!ok) awaiting = null;
      post({ type: "sent", ok: ok, why: ok ? "" : "send" });
    });
  }

  function clickSendWhenReady(done) {
    let tries = 0;
    const t = setInterval(() => {
      const b = sendButton();
      if (b) { clearInterval(t); b.click(); done(true); return; }
      if (++tries > 20) { clearInterval(t); done(false); }
    }, 200);
  }

  // Question passée dans l'adresse (claude.ai/new?q=…) : si le site l'a seulement pré-remplie,
  // on clique sur Envoyer ; s'il l'a déjà envoyée, il n'y a plus de bouton actif et on ne fait rien.
  function handleQueryParam() {
    let q = null;
    try { q = new URL(location.href).searchParams.get("q"); } catch (e) { /* ignore */ }
    if (!q) return;
    startAwaiting();
    awaiting.count = 0;
    setTimeout(() => {
      const el = composer();
      const filled = el && textOf(el).length > 0;
      if (filled && sendButton()) sendButton().click();
    }, 3000);
  }

  // --- 4. Mode vocal de claude.ai (expérimental sur la montre) ---
  function findVoiceButton() {
    const buttons = Array.from(document.querySelectorAll("button[aria-label]"));
    const label = (b) => b.getAttribute("aria-label") || "";
    const strict = /voice mode|mode vocal|conversation vocale|start voice|voice conversation/i;
    const loose = /voice|vocal|voix/i;
    return buttons.find((b) => strict.test(label(b)))
        || buttons.find((b) => loose.test(label(b)) && !/dict/i.test(label(b)));
  }

  port.onMessage.addListener((msg) => {
    if (!msg) return;
    if (msg.type === "ask") ask(String(msg.text || ""));
    else if (msg.type === "stop") {
      const b = Array.from(document.querySelectorAll("button[aria-label]"))
          .find((x) => /stop/i.test(x.getAttribute("aria-label") || ""));
      if (b) b.click();
      awaiting = null;
    } else if (msg.type === "last") {
      sendLast();
    } else if (msg.type === "type") {
      typeIntoPage(String(msg.text || ""), !!msg.submit);
    } else if (msg.type === "voice") {
      const b = findVoiceButton();
      if (b) b.click();
      post({ type: "voice", found: !!b });
    }
  });

  // --- Saisie depuis le clavier de l'appli (connexion : e-mail, code) ---
  function isField(el) {
    if (!el) return false;
    if (el.isContentEditable) return true;
    if (el.tagName === "TEXTAREA") return true;
    return el.tagName === "INPUT" && !/^(hidden|checkbox|radio|submit|button)$/i.test(el.type || "");
  }

  function visible(el) {
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }

  function targetField() {
    const a = document.activeElement;
    if (isField(a)) return a;
    const all = Array.from(document.querySelectorAll('input[type="email"], input[autocomplete="one-time-code"], input[type="text"], input:not([type]), input[type="tel"], input[type="number"], textarea'));
    return all.find((el) => visible(el) && !el.disabled && !el.value) || all.find((el) => visible(el) && !el.disabled) || null;
  }

  function typeIntoPage(text, submit) {
    const el = targetField();
    if (!el) { post({ type: "typed", ok: false }); return; }
    el.focus();
    if (el.select) el.select();
    let ok = false;
    try { ok = document.execCommand("insertText", false, text); } catch (e) { ok = false; }
    if (!ok || (el.value !== undefined && el.value !== text && !el.isContentEditable)) {
      // Repli : on écrit la valeur directement et on prévient la page (React voit le changement).
      el.value = text;
      el.dispatchEvent(new Event("input", { bubbles: true }));
      el.dispatchEvent(new Event("change", { bubbles: true }));
    }
    if (submit) {
      setTimeout(() => {
        const form = el.form;
        const btn = (form && form.querySelector('button[type="submit"], button:not([type])'))
            || Array.from(document.querySelectorAll("button")).find((b) =>
                visible(b) && !b.disabled && /continu|suivant|next|verify|vérif|connexion|log ?in|sign ?in/i.test(b.innerText || ""));
        if (btn) btn.click();
        else if (form && form.requestSubmit) form.requestSubmit();
      }, 300);
    }
    post({ type: "typed", ok: true });
  }

  function sendLast() {
    const r = lastReply();
    post({ type: "last", question: lastQuestion(), answer: r ? r.text : "", streaming: !!(r && r.streaming) });
  }

  // --- 5. État de la page (adresse, connexion) envoyé à l'appli quand il change ---
  let lastState = "";
  let lastHref = "";
  function checkState() {
    fitViewport();
    const s = { type: "state", href: location.href, login: isLogin(), composer: !!composer() };
    const key = JSON.stringify(s);
    if (key !== lastState) { lastState = key; post(s); }
    if (location.href !== lastHref) {
      lastHref = location.href;
      if (!awaiting) setTimeout(() => { if (!awaiting) sendLast(); }, 2500);
    }
  }

  document.addEventListener("DOMContentLoaded", () => { fitViewport(); handleQueryParam(); });
  checkState();
  setInterval(checkState, 1000);
})();
