/** Keep a desktop card tied to the radio that received the message, even
 * when it was the only radio at the time. A slot number can be reused. */
export function radioNoticeTag(key: string, tag: string): string {
  return "r:" + key + "|" + tag;
}

export function noticeTarget(raw: string): { radio: string | null; tag: string } {
  const end = raw.startsWith("r:") ? raw.indexOf("|") : -1;
  if (end <= 2) return { radio: null, tag: raw };
  return { radio: raw.slice(2, end), tag: raw.slice(end + 1) };
}

export function noticeConversation(raw: string): string | null {
  const { tag } = noticeTarget(raw);
  return tag.startsWith("c:") && tag.length > 2 ? tag.slice(2) : null;
}
