// Allègement réseau pour la montre : pas d'images, de vidéos, de polices ni de pisteurs.
// Rien n'est jamais bloqué pour la connexion et les vérifications anti-robot (Cloudflare, Google…).
"use strict";
const HEAVY = new Set(["image", "imageset", "media", "font", "object"]);
const TRACKERS = [
  "google-analytics.com", "googletagmanager.com", "doubleclick.net", "googlesyndication.com",
  "segment.io", "segment.com", "sentry.io", "intercom.io", "intercomcdn.com", "intercomassets.com",
  "hotjar.com", "fullstory.com", "browser-intake-datadoghq.com", "facebook.net",
  "ads-twitter.com", "clarity.ms", "redditstatic.com", "cookielaw.org", "onetrust.com", "osano.com",
  "hubspot.com", "hs-scripts.com"
];
const AUTH = [
  "challenges.cloudflare.com", "cloudflare.com", "accounts.google.com", "google.com", "gstatic.com",
  "googleapis.com", "recaptcha.net", "hcaptcha.com", "arkoselabs.com", "funcaptcha.com", "apple.com"
];
const matches = (host, list) => list.some((d) => host === d || host.endsWith("." + d));
const hostOf = (u) => { try { return new URL(u).hostname; } catch (e) { return ""; } };

browser.webRequest.onBeforeRequest.addListener(
  (d) => {
    if (d.type === "main_frame" || d.type === "sub_frame") return {};
    const host = hostOf(d.url);
    const from = hostOf(d.documentUrl || d.originUrl || "");
    if (matches(host, AUTH) || matches(from, AUTH)) return {};
    if (matches(host, TRACKERS)) return { cancel: true };
    if (HEAVY.has(d.type)) return { cancel: true };
    return {};
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);

// Connexion par cookie : la valeur de « sessionKey » copiée depuis le navigateur de l'ordinateur.
// Ce cookie est HttpOnly : seule l'API cookies de l'extension peut le poser.
browser.runtime.onMessage.addListener((msg) => {
  if (!msg || msg.type !== "setSessionCookie") return undefined;
  const value = String(msg.value || "").trim();
  if (!value) return Promise.resolve({ ok: false, error: "valeur vide" });
  return browser.cookies.set({
    url: "https://claude.ai/",
    domain: ".claude.ai",
    path: "/",
    name: "sessionKey",
    value,
    secure: true,
    httpOnly: true,
    sameSite: "lax",
    expirationDate: Math.floor(Date.now() / 1000) + 30 * 24 * 3600
  }).then((c) => ({ ok: !!c }), (e) => ({ ok: false, error: String(e) }));
});
