import { test } from "node:test";
import assert from "node:assert/strict";
import { saveFile } from "./saveFile.js";

test("saveFile rejects empty content before touching any shell", async () => {
  await assert.rejects(() => saveFile("ommesh-empty.json", "", "application/json", "History"), /nothing to write/);
});

test("saveFile invokes native desktop_save_file in the Tauri shell instead of a blob link", async () => {
  const prevWindow = (globalThis as Record<string, unknown>).window;
  const calls: { cmd: string; args: unknown }[] = [];
  (globalThis as Record<string, unknown>).window = {
    __TAURI_INTERNALS__: {
      invoke: async (cmd: string, args: unknown) => {
        calls.push({ cmd, args });
        return "ommesh-Node-2026-12-29.json";
      },
    },
  };
  try {
    const how = await saveFile("ommesh-Node-2026-12-29.json", '{"format":"ommesh-history"}\n', "application/json", "History");
    assert.equal(how, "downloaded");
    assert.deepEqual(calls, [
      {
        cmd: "desktop_save_file",
        args: { name: "ommesh-Node-2026-12-29.json", text: '{"format":"ommesh-history"}\n' },
      },
    ]);
  } finally {
    if (prevWindow === undefined) delete (globalThis as Record<string, unknown>).window;
    else (globalThis as Record<string, unknown>).window = prevWindow;
  }
});

test("saveFile surfaces Tauri write errors instead of claiming success", async () => {
  const prevWindow = (globalThis as Record<string, unknown>).window;
  (globalThis as Record<string, unknown>).window = {
    __TAURI_INTERNALS__: {
      invoke: async () => {
        throw new Error("disk full");
      },
    },
  };
  try {
    await assert.rejects(
      () => saveFile("ommesh-Node-2026-12-29.json", '{"format":"ommesh-history"}\n', "application/json", "History"),
      /disk full/,
    );
  } finally {
    if (prevWindow === undefined) delete (globalThis as Record<string, unknown>).window;
    else (globalThis as Record<string, unknown>).window = prevWindow;
  }
});
