"use strict";
const repo = "AMRZueib/LREC-Converter";
function selectAsset(release, checksum) {
  const tag = release.tag_name;
  if (release.draft !== false || release.prerelease !== false ||
      typeof tag !== "string" || !/^v\d+\.\d+\.\d+$/.test(tag)) {
    throw new Error("Expected a stable Android release");
  }
  const base = "https://github.com/" + repo + "/releases/download/" + tag + "/";
  const apk = "LREC-Converter-Android-" + tag + ".apk";
  const uploaded = name => release.assets.find(a => a.name === name &&
    a.state === "uploaded" && a.size > 0 && a.browser_download_url === base + name);
  const app = uploaded(apk);
  if (!app) throw new Error("Versioned APK missing");
  if (!checksum) return app;
  const sum = uploaded(apk + ".sha256");
  if (!sum) throw new Error("Checksum missing");
  return sum;
}

async function start() {
  const status = document.getElementById("status");
  const checksum = location.search === "?sha256";
  const control = new AbortController();
  const timeout = setTimeout(() => control.abort(), 12000);
  try {
    const response = await fetch("https://api.github.com/repos/" + repo + "/releases/latest",
      {cache: "no-store", credentials: "omit", signal: control.signal});
    if (!response.ok) throw new Error("GitHub unavailable");
    const asset = selectAsset(await response.json(), checksum);
    const link = document.getElementById("download");
    link.href = asset.browser_download_url;
    link.textContent = asset.name;
    status.textContent = checksum ? "SHA-256" : "Android 8.0+ · " + (asset.size / 1e6).toFixed(2) + " MB";
    link.hidden = false;
    document.getElementById("hint").hidden = false;
    location.replace(link.href);
  } catch {
    status.textContent = "Open the latest release below to download manually. اختر أحدث إصدار أدناه للتنزيل يدويًا.";
  } finally {
    clearTimeout(timeout);
  }
}
start();
