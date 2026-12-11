// Allègement réseau pour la montre : pas d'images, de vidéos, de polices ni de pisteurs.
// Seul le texte compte sur l'écran rond ; tout le reste coûte du processeur, de la mémoire et de la batterie.
"use strict";
const HEAVY = new Set(["image", "imageset", "media", "font", "object", "ping", "beacon", "csp_report"]);
const TRACKERS = [
  "google-analytics.com", "googletagmanager.com", "doubleclick.net", "googlesyndication.com",
  "segment.io", "segment.com", "sentry.io", "intercom.io", "intercomcdn.com", "intercomassets.com",
  "hotjar.com", "fullstory.com", "datadoghq.com", "browser-intake-datadoghq.com", "facebook.net",
  "facebook.com", "linkedin.com", "licdn.com", "ads-twitter.com", "twitter.com", "x.com",
  "bing.com", "clarity.ms", "reddit.com", "redditstatic.com", "tiktok.com", "cookielaw.org",
  "onetrust.com", "osano.com", "pinimg.com", "quora.com", "hubspot.com", "hs-scripts.com"
];
function isTracker(host) {
  return TRACKERS.some((d) => host === d || host.endsWith("." + d));
}
browser.webRequest.onBeforeRequest.addListener(
  (d) => {
    if (d.type === "main_frame") return {};
    if (HEAVY.has(d.type)) return { cancel: true };
    let host = "";
    try { host = new URL(d.url).hostname; } catch (e) { return {}; }
    if (isTracker(host)) return { cancel: true };
    return {};
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);
