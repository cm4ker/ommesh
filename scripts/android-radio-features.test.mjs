import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

for (const project of ["android", "mobile/android"]) {
  test(project + ": Wi-Fi radios do not require Bluetooth hardware", () => {
    const file = new URL("../apps/" + project + "/app/src/main/AndroidManifest.xml", import.meta.url);
    const xml = readFileSync(file, "utf8").replace(/<!--[\s\S]*?-->/g, "");
    const features = xml.match(/<uses-feature\b[^>]*>/g) ?? [];
    // The legacy BLUETOOTH and BLUETOOTH_ADMIN permissions imply classic
    // Bluetooth even when the separate low-energy feature is optional.
    for (const name of ["android.hardware.bluetooth", "android.hardware.bluetooth_le"]) {
      const declarations = features.filter((tag) => tag.match(/\bandroid:name\s*=\s*["']([^"']+)["']/)?.[1] === name);
      assert.equal(declarations.length, 1, name);
      assert.match(declarations[0], /\bandroid:required\s*=\s*["']false["']/, name);
    }
  });
}
