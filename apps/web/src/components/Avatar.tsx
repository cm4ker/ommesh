import { AdvType } from "@meshnet/meshcore";
import type { ChannelAccess } from "../lib/channels.js";
import { hue, initials, trailingEmoji } from "../lib/format.js";
import { LockIcon, RepeaterIcon, RoomIcon, SensorIcon, UnlockIcon } from "./Icons.js";

/**
 * A swatch with initials for a person, or the emoji their name ends with; a
 * glyph for infrastructure; "#" for a channel anyone can read, a lock for
 * a private one and an open lock for messages sent without a key. The hue is hashed from the name; lightness and chroma come
 * from the stylesheet, so a hashed colour stays inside the palette's range.
 */
export function Avatar({ name, type = AdvType.Chat, size = 32, channel, icon, spooler = false }: { name: string; type?: number | undefined; size?: number; channel?: ChannelAccess | undefined; icon?: React.ReactNode; spooler?: boolean | undefined }) {
  const style = { width: size, height: size, fontSize: Math.round(size * 0.38), "--hue": hue(name) } as React.CSSProperties;
  let glyph: React.ReactNode;
  if (icon) glyph = icon;
  else if (channel === "private") glyph = <LockIcon size={size * 0.55} />;
  else if (channel === "keyless") glyph = <UnlockIcon size={size * 0.55} />;
  else if (channel) glyph = "#";
  else if (type === AdvType.Repeater) glyph = <RepeaterIcon size={size * 0.55} />;
  else if (type === AdvType.Room) glyph = <RoomIcon size={size * 0.55} />;
  else if (type === AdvType.Sensor) glyph = <SensorIcon size={size * 0.55} />;
  else {
    const emoji = trailingEmoji(name);
    if (emoji) style.fontSize = Math.round(size * 0.55);
    glyph = emoji ?? initials(name);
  }
  const badge = spooler && type === AdvType.Repeater ? Math.max(13, Math.round(size * 0.38)) : 0;
  return (
    <span className="avatar" style={style} aria-hidden="true">
      {glyph}
      {badge ? (
        <span className="avatar-spooler" style={{ width: badge, height: badge }}>
          <svg width={Math.round(badge * 0.68)} height={Math.round(badge * 0.68)} viewBox="0 0 12 12" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
            <path d="M6 2.2v6.6M3.3 6.3 6 9l2.7-2.7" />
          </svg>
        </span>
      ) : null}
    </span>
  );
}

/** A sender's name over their message, in the hue of their avatar, so the two read as one. */
export function SenderName({ name }: { name: string }) {
  return (
    <span className="msg-sender" style={{ "--hue": hue(name) } as React.CSSProperties}>
      {name}
    </span>
  );
}
