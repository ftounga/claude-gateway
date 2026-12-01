/**
 * **Le nom d'un fichier téléchargé** (F-184 / SF-184-05), lu dans l'en-tête `Content-Disposition`.
 *
 * <p>Avec un jeu de caractères, Spring écrit le nom deux fois :
 * `filename="=?UTF-8?Q?rapport-v3.pdf?="; filename*=UTF-8''rapport-v3.pdf`. Le premier est encodé selon la
 * RFC 2047 ; le lire tel quel donnait `=_UTF-8_Q_rapport-v3.pdf_=` une fois nettoyé par le navigateur. On lit
 * donc d'abord `filename*` (RFC 6266/5987), puis `filename` en décodant une éventuelle forme RFC 2047.</p>
 *
 * @returns le nom, ou `null` si l'en-tête n'en donne pas
 */
export function filenameFromDisposition(header: string | null | undefined): string | null {
  if (!header) {
    return null;
  }
  const extended = /filename\*\s*=\s*([^']*)'[^']*'([^;]+)/i.exec(header);
  if (extended) {
    const name = percentDecode(extended[2].trim().replace(/^"|"$/g, ''));
    if (name) {
      return name;
    }
  }
  const plain = /(?:^|;)\s*filename\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;]+))/i.exec(header);
  if (!plain) {
    return null;
  }
  const raw = (plain[1] !== undefined ? plain[1].replace(/\\(.)/g, '$1') : plain[2]).trim();
  const name = decodeRfc2047(raw);
  return name || null;
}

function percentDecode(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

/** Décode les mots `=?charset?Q|B?…?=` (UTF-8 seul), laisse le reste tel quel. */
function decodeRfc2047(value: string): string {
  return value.replace(/=\?([^?]+)\?([QqBb])\?([^?]*)\?=/g, (word, charset: string, encoding: string, text: string) => {
    if (charset.toLowerCase() !== 'utf-8') {
      return word;
    }
    try {
      const bytes = encoding.toUpperCase() === 'B' ? base64Bytes(text) : qBytes(text);
      return new TextDecoder('utf-8').decode(bytes);
    } catch {
      return word;
    }
  });
}

function qBytes(text: string): Uint8Array {
  const out: number[] = [];
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (c === '_') {
      out.push(0x20);
    } else if (c === '=' && /^[0-9A-Fa-f]{2}$/.test(text.slice(i + 1, i + 3))) {
      out.push(parseInt(text.slice(i + 1, i + 3), 16));
      i += 2;
    } else {
      out.push(c.charCodeAt(0));
    }
  }
  return new Uint8Array(out);
}

function base64Bytes(text: string): Uint8Array {
  const binary = atob(text);
  return Uint8Array.from(binary, (ch) => ch.charCodeAt(0));
}
