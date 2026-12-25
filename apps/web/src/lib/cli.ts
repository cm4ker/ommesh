/**
 * MeshCore CLI command catalog, autocomplete, history stepping, and command preparation
 * — backed by Rust `meshcore-domain::cli` via WASM.
 */

import * as wasm from "@meshnet/meshcore-wasm";
import type { McrsInfo } from "@meshnet/meshcore";
import { t, type Key } from "../i18n/index.js";

export type CliGroup = "node" | "updates" | "advert" | "where" | "radio" | "repeat" | "access" | "power" | "net" | "sensors";

export const CLI_GROUPS: CliGroup[] = ["node", "updates", "advert", "where", "radio", "repeat", "access", "power", "net", "sensors"];

export const CLI_GROUP_TITLE: Record<CliGroup, Key> = {
  node: "cli.group.node",
  updates: "cli.group.updates",
  advert: "cli.group.advert",
  where: "cli.group.where",
  radio: "cli.group.radio",
  repeat: "cli.group.repeat",
  access: "cli.group.access",
  power: "cli.group.power",
  net: "cli.group.net",
  sensors: "cli.group.sensors",
};

export interface CliCommand {
  text: string;
  arg?: Key;
  values?: string[];
  about: Key;
  group: CliGroup;
  mcrs?: number;
  cap?: number;
  feat?: number;
}

export interface CliContext {
  mcrs?: McrsInfo | null;
  isRs?: boolean;
}

export type CliTarget = "node" | "radio";

export const COMMANDS: CliCommand[] = wasm.cliNodeCommands() as CliCommand[];
export const RADIO_COMMANDS: CliCommand[] = wasm.cliRadioCommands() as CliCommand[];
export const MCRS_NODE_COMMANDS: CliCommand[] = wasm.cliMcrsNodeCommands() as CliCommand[];
export const MCRS_RADIO_COMMANDS: CliCommand[] = wasm.cliMcrsRadioCommands() as CliCommand[];

function toWasmCtx(ctx?: CliContext): { mcrs: McrsInfo | null; isRs: boolean } | null {
  if (!ctx) return null;
  return { mcrs: ctx.mcrs ?? null, isRs: Boolean(ctx.isRs) };
}

export function commandsFor(target: CliTarget, ctx?: CliContext): CliCommand[] {
  return wasm.cliCommandsFor(target, toWasmCtx(ctx)) as CliCommand[];
}

export interface Suggestion {
  label: string;
  fill: string;
  about?: Key;
  hint?: string;
}

export interface Suggestions {
  chips: Suggestion[];
  hint: string | null;
  total: number;
}

export function suggest(draft: string, target: CliTarget = "node", limit = 12, ctx?: CliContext): Suggestions {
  const raw = wasm.cliSuggest(draft, target, limit, toWasmCtx(ctx)) as {
    chips: { label: string; fill: string; about?: Key; hint?: Key }[];
    hint: Key | null;
    total: number;
  };
  const chips: Suggestion[] = raw.chips.map((c) => {
    const out: Suggestion = { label: c.label, fill: c.fill };
    if (c.about !== undefined) out.about = c.about;
    if (c.hint !== undefined) out.hint = t(c.hint);
    return out;
  });
  return {
    chips,
    hint: raw.hint ? t(raw.hint) : null,
    total: raw.total,
  };
}

export function stepPick(current: number | null, count: number, key: "ArrowUp" | "ArrowDown"): number | null {
  return wasm.cliStepPick(current ?? undefined, count, key) ?? null;
}

export interface ConsoleAssistInput {
  draft: string;
  suggestions: Suggestions;
  focused: boolean;
  recall: number | null;
  picked: number | null;
  dismissed: boolean;
  dismissedHint: string | null;
  limit: number;
}

export interface ConsoleAssist {
  shown: Suggestion[];
  activePick: number | null;
  activeHint: string | null;
  showList: boolean;
  showHintBar: boolean;
}

export function consoleAssist(input: ConsoleAssistInput): ConsoleAssist {
  return wasm.cliConsoleAssist(input) as ConsoleAssist;
}

export interface HistoryWalk {
  index: number | null;
  draft: string;
  saved: string;
}

export function stepHistory(current: HistoryWalk, past: readonly string[], key: "ArrowUp" | "ArrowDown"): HistoryWalk | null {
  return (wasm.cliStepHistory(current, past, key) as HistoryWalk | null) ?? null;
}

export function prepareConsoleCommand(draft: string): string {
  return wasm.cliPrepareConsoleCommand(draft);
}

export function isDangerousCommand(command: string): boolean {
  return wasm.cliIsDangerousCommand(command);
}
