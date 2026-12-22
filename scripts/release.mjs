import { appendFileSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { basename, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { execFileSync } from "node:child_process";
import { baseVersion, githubBody, problems, readRelease, updaterNotes } from "./news.mjs";

const root = fileURLToPath(new URL("../", import.meta.url));
const readJson = (path) => JSON.parse(readFileSync(path, "utf8"));
const json = (path, value) => writeFileSync(path, `${JSON.stringify(value, null, 2)}\n`);

export function releaseInfo(base, env) {
  if (!/^\d+\.\d+\.\d+$/.test(base)) throw new Error("package.json must contain a stable X.Y.Z version");
  const tagged = env.GITHUB_REF?.startsWith("refs/tags/");
  if (tagged && env.GITHUB_REF !== `refs/tags/v${base}`) throw new Error("The release tag must match the version in package.json");
  const publish = env.GITHUB_EVENT_NAME === "push" && (tagged || env.GITHUB_REF === "refs/heads/master");
  const run = env.GITHUB_RUN_NUMBER ?? "0";
  const attempt = env.GITHUB_RUN_ATTEMPT ?? "1";
  if (!/^\d+$/.test(run) || !/^\d+$/.test(attempt)) throw new Error("Invalid build number");
  const version = tagged ? base : `${base}-dev.${run}.${attempt}`;
  return { version, channel: tagged ? "stable" : "dev", tag: tagged ? `v${base}` : `dev-${version}`, publish };
}

/**
 * What the updater of each platform downloads, by the key it looks for, and the end of that file's name.
 * The updater looks for `<os>-<arch>-<installer>` first and `<os>-<arch>` after it, so a Linux copy
 * installed from the .deb finds its package and an AppImage the plain key. One universal macOS archive
 * serves both kinds of Mac.
 */
const UPDATES = [
  ["windows-x86_64", "x64", "_x64-setup.exe"],
  ["windows-aarch64", "arm64", "_arm64-setup.exe"],
  ["windows-i686", "x86", "_x86-setup.exe"],
  ["darwin-aarch64", "macOS", "_universal.app.tar.gz"],
  ["darwin-x86_64", "macOS", "_universal.app.tar.gz"],
  ["linux-x86_64", "Linux x64 AppImage", "_amd64.AppImage"],
  ["linux-x86_64-deb", "Linux x64 .deb", "_amd64.deb"],
  ["linux-aarch64", "Linux ARM64 AppImage", "_aarch64.AppImage"],
  ["linux-aarch64-deb", "Linux ARM64 .deb", "_arm64.deb"],
];

/**
 * The feed the desktop updater reads. With the version's news (scripts/news.mjs) it carries them whole
 * under `news`, which the app shows in the reader's language before the download; its notes then list
 * the new things in both languages, for clients from before 0.7.0, which show the notes as they are.
 */
export function makeManifest({ version, tag, repository, files, signature, news = null, date = new Date().toISOString() }) {
  if (!/^[\w.-]+\/[\w.-]+$/.test(repository)) throw new Error("Invalid GitHub repository");
  const platforms = {};
  for (const [target, what, ending] of UPDATES) {
    const matches = files.filter((name) => name.endsWith(ending));
    if (matches.length !== 1) throw new Error(`Expected exactly one ${what} installer`);
    const name = matches[0];
    if (basename(name) !== name || !name.includes(`_${version}_`)) throw new Error(`Installer version does not match ${version}`);
    if (!files.includes(`${name}.sig`)) throw new Error(`Missing signature for ${what}`);
    const signed = signature(`${name}.sig`).trim();
    if (!signed) throw new Error(`Empty signature for ${what}`);
    platforms[target] = { signature: signed, url: `https://github.com/${repository}/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(name)}` };
  }
  const notes = news ? updaterNotes(news) : `Ommesh ${version}\nRelease details: https://github.com/${repository}/releases/tag/${encodeURIComponent(tag)}`;
  return { version, notes, pub_date: date, platforms, ...(news ? { news } : {}) };
}

function gh(...args) {
  return execFileSync("gh", args, { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trim();
}

const sleep = (ms) => Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms);

/**
 * A file put on the rolling dev release again. GitHub now and then answers with a 500, and
 * --clobber deletes the old file before the new one goes up, so one such answer left the
 * channel without its feed (run 36966380421). Uploading over a file is safe to repeat; an
 * error that is not the server's own is not tried again.
 */
function uploadAgain(run, pause, ...args) {
  for (let attempt = 1; ; attempt++) {
    try {
      return run(...args);
    } catch (error) {
      if (attempt >= 4 || !/HTTP 5\d\d/.test(String(error.stderr ?? ""))) throw error;
      console.log(`GitHub failed the upload (try ${attempt}), trying again.`);
      pause(5000 * attempt);
    }
  }
}

function releaseByTag(repo, tag, run = gh) {
  try { return JSON.parse(run("api", `repos/${repo}/releases/tags/${encodeURIComponent(tag)}`)); }
  catch (error) {
    if (String(error.stderr).includes("HTTP 404")) return null;
    throw error;
  }
}

function feedVersion(repo, run) {
  const { version } = JSON.parse(run("release", "download", "dev", "--repo", repo, "--pattern", "latest.json", "--output", "-"));
  if (typeof version !== "string" || !/^\d+\.\d+\.\d+-dev\.\d+\.\d+$/.test(version)) throw new Error("Cannot verify current dev feed version; refusing to promote");
  return version;
}

const devBuild = (version) => version.match(/-dev\.(\d+)\.(\d+)$/)?.slice(1).map(Number) ?? null;

/** Whether dev build `version` came after `than`, by run number and then attempt (validate a published feed before comparing). */
export function newerBuild(version, than) {
  const [mine, theirs] = [devBuild(version), devBuild(than)];
  if (!mine) return false;
  if (!theirs) return true;
  return mine[0] !== theirs[0] ? mine[0] > theirs[0] : mine[1] > theirs[1];
}

// Every feed points to immutable files. A published tag is never rebuilt in place.
export function publish(info, directory, env, run = gh, pause = sleep, bootstrap = false) {
  const repo = env.GITHUB_REPOSITORY;
  const manifest = readJson(resolve(directory, "latest.json"));
  if (!info.publish || manifest.version !== info.version) throw new Error("Not a matching release build");
  const notesFile = resolve(directory, "release-notes.md");
  // A stable release's page says what it brings; a Dev build's keeps the feed's short notes.
  const body = info.channel === "stable" && manifest.news ? githubBody(manifest.news, repo) : manifest.notes;
  writeFileSync(notesFile, `${body}\n\nBuilt from ${env.GITHUB_SHA}.\n`);
  const assets = readdirSync(directory).filter((name) => name !== "release-notes.md").map((name) => resolve(directory, name));
  run("release", "create", info.tag, "--repo", repo, "--target", env.GITHUB_SHA, "--draft", "--latest=false", "--title", `Ommesh ${info.version}`, "--notes-file", notesFile, ...(info.channel === "dev" ? ["--prerelease"] : []));
  run("release", "upload", info.tag, "--repo", repo, ...assets);
  run("release", "edit", info.tag, "--repo", repo, "--draft=false", ...(info.channel === "stable" ? ["--latest"] : ["--latest=false"]));
  if (info.channel !== "dev") return;

  // A slow older build must not move the rolling feed back past a newer one.
  // Publishing runs one at a time, so the feed read here is still the feed when
  // it is replaced below. It is not enough that master moved on: pushes closer
  // together than a build would then never reach the feed at all.
  const current = bootstrap ? null : feedVersion(repo, run);
  if (current && !newerBuild(info.version, current)) {
    console.log(`Kept the current dev feed: ${current} is not older than ${info.version}.`);
    return;
  }
  const channelRelease = releaseByTag(repo, "dev", run);
  if (channelRelease?.draft) throw new Error("The dev channel release must be public");
  const manualAssets = assets.filter((path) => basename(path) !== "latest.json");
  uploadAgain(run, pause, "release", "upload", "dev", "--repo", repo, "--clobber", ...manualAssets);
  const currentNames = new Set(manualAssets.map((path) => basename(path)));
  for (const asset of channelRelease?.assets ?? []) {
    // Only rolling download aliases are replaced here; old versioned releases go in pruneDevReleases.
    // Builds from before the rename to Ommesh were named Meshnet.
    if (/^(?:Ommesh|Meshnet).*\.(?:exe|tar\.gz|AppImage|deb|dmg|apk|zip)(?:\.sig)?$/.test(asset.name) && !currentNames.has(asset.name)) {
      run("release", "delete-asset", "dev", asset.name, "--repo", repo, "--yes");
    }
  }
  writeFileSync(notesFile, `Latest development build: [Ommesh ${info.version}](https://github.com/${repo}/releases/tag/${info.tag}).\n\nWindows installers, the macOS disk image, Linux AppImages and .deb packages, standalone CLI/TUI archives, Android APK and web bundle are also attached here for manual download. Desktop clients use latest.json below, which points to the immutable versioned release.\n`);
  run("release", "edit", "dev", "--repo", repo, "--prerelease", "--latest=false", "--title", `Dev · ${info.version}`, "--notes-file", notesFile);
  // This is the final write, after every platform's package and its signature exist.
  uploadAgain(run, pause, "release", "upload", "dev", "--repo", repo, "--clobber", resolve(directory, "latest.json"));
}

/** Deletes all but the newest `keep` versioned Dev releases, with their tags. The feed
 * points to the newest; the one before stays for clients that read the old feed. */
export function pruneDevReleases(repo, run = gh, keep = 2) {
  const tags = JSON.parse(run("release", "list", "--repo", repo, "--limit", "1000", "--exclude-drafts", "--json", "tagName"))
    .map(({ tagName }) => tagName)
    .filter((tag) => /^dev-.+-dev\.\d+\.\d+$/.test(tag))
    .sort((a, b) => (newerBuild(a, b) ? -1 : newerBuild(b, a) ? 1 : 0));
  for (const tag of tags.slice(keep)) run("release", "delete", tag, "--repo", repo, "--cleanup-tag", "--yes");
}

/**
 * What the version brings, from its news file. A stable release cannot go out without one: its page, the
 * feed and the app's What's new all say it. A Dev build carries the news of the version it leads to, once written.
 */
export function releaseNews(info, read = readRelease) {
  const version = baseVersion(info.version);
  const news = read(version);
  if (info.channel === "stable") {
    if (!news) throw new Error(`Write apps/web/src/news/${version}.json before tagging v${version}: what this version brings`);
    const wrong = problems(news, `${version}.json`);
    if (wrong.length) throw new Error(wrong.join("\n"));
  }
  return news && problems(news).length === 0 ? news : null;
}

// The Windows build runs in an MSVC environment for the target. An x64
// runner also packages ARM64. Tauri 2.11 uses the x86 offline runtime for
// every target other than x64, so only the ARM64 bundle needs its own hook.
export function offlineConfig(env, host = process.arch) {
  const arm64 = (env.VSCMD_ARG_TGT_ARCH || host).toLowerCase() === "arm64";
  const windows = arm64
    ? { webviewInstallMode: { type: "skip" }, nsis: { installerHooks: "windows/offline-arm64.nsh" } }
    : { webviewInstallMode: { type: "offlineInstaller", silent: true } };
  const config = { bundle: { createUpdaterArtifacts: false, windows } };
  if (arm64) {
    config.build = { beforeBundleCommand: "powershell.exe -NoProfile -NonInteractive -File src-tauri/windows/webview2-arm64.ps1" };
  }
  return config;
}

export function main(command, directory = "out", env = process.env) {
  const info = releaseInfo(readJson(resolve(root, "package.json")).version, env);
  if (command === "prepare") {
    // Before any build starts, so a tag without its news fails in seconds rather than after the installers.
    releaseNews(info);
    json(resolve(root, "apps/desktop/src-tauri/tauri.release.json"), { version: info.version, bundle: { createUpdaterArtifacts: info.publish } });
    json(resolve(root, "apps/desktop/src-tauri/tauri.offline.json"), offlineConfig(env));
    if (env.GITHUB_ENV) appendFileSync(env.GITHUB_ENV, `MESHNET_VERSION=${info.version}\n`);
    if (env.GITHUB_OUTPUT) for (const [key, value] of Object.entries(info)) appendFileSync(env.GITHUB_OUTPUT, `${key}=${value}\n`);
    console.log(JSON.stringify(info));
  } else if (command === "manifest") {
    const files = readdirSync(directory);
    json(resolve(directory, "latest.json"), makeManifest({ ...info, repository: env.GITHUB_REPOSITORY, files, signature: (name) => readFileSync(resolve(directory, name), "utf8"), news: releaseNews(info) }));
  } else if (command === "publish") {
    if (!info.publish) throw new Error("Only publishing pushes can create releases");
    // Bootstrap the channel once; existing releases and their files are kept.
    const bootstrap = info.channel === "dev" && !releaseByTag(env.GITHUB_REPOSITORY, "dev");
    if (bootstrap) {
      gh("release", "create", "dev", "--repo", env.GITHUB_REPOSITORY, "--target", env.GITHUB_SHA, "--prerelease", "--latest=false", "--title", "Dev builds", "--notes", "Development builds of Ommesh.");
    }
    publish(info, directory, env, gh, sleep, bootstrap);
    if (info.channel === "dev") pruneDevReleases(env.GITHUB_REPOSITORY);
  } else throw new Error("Usage: node scripts/release.mjs prepare|manifest|publish [directory]");
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) main(process.argv[2], process.argv[3]);
