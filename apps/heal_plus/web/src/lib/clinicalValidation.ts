import { isValid, parseISO } from 'date-fns';

/** Real calendar date in YYYY-MM-DD (rejects 2026-02-31 and free text). */
export function isCalendarDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const parsed = parseISO(value);
  return isValid(parsed) && parsed.toISOString().slice(0, 10) === value;
}

/** Today in the user's calendar, so a record made this evening is not "in the future" in UTC. */
function localToday(now: Date): string {
  const month = String(now.getMonth() + 1).padStart(2, '0');
  const day = String(now.getDate()).padStart(2, '0');
  return `${now.getFullYear()}-${month}-${day}`;
}

export function isNotFuture(value: string, now: Date = new Date()): boolean {
  return value <= localToday(now);
}

export const EARLIEST_BIRTH_DATE = '1900-01-01';

type ImageKind = 'image/jpeg' | 'image/png' | 'image/webp';

/** Detects the real format from the first bytes; the browser-declared type only reflects the extension. */
export function detectImageKind(header: Uint8Array): ImageKind | null {
  if (header.length >= 3 && header[0] === 0xff && header[1] === 0xd8 && header[2] === 0xff) return 'image/jpeg';
  const png = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
  if (header.length >= 8 && png.every((byte, index) => header[index] === byte)) return 'image/png';
  const ascii = (start: number, text: string) =>
    header.length >= start + text.length && [...text].every((char, index) => header[start + index] === char.charCodeAt(0));
  if (ascii(0, 'RIFF') && ascii(8, 'WEBP')) return 'image/webp';
  return null;
}

/** FileReader instead of Blob.arrayBuffer: it also exists in older browsers and in the test DOM. */
function readHeader(file: File): Promise<Uint8Array> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(new Uint8Array(reader.result as ArrayBuffer));
    reader.onerror = () => reject(reader.error ?? new Error('Não foi possível ler o arquivo.'));
    reader.readAsArrayBuffer(file.slice(0, 12));
  });
}

/** Message for a file whose content is not the image it claims to be, or null when it is consistent. */
export async function validateImageSignature(file: File): Promise<string | null> {
  const header = await readHeader(file);
  const kind = detectImageKind(header);
  if (!kind) return 'O arquivo não parece ser uma imagem JPEG, PNG ou WebP. Escolha outra foto.';
  if (kind !== file.type) {
    return 'O conteúdo do arquivo não corresponde ao formato informado. Salve a foto novamente como JPEG, PNG ou WebP.';
  }
  return null;
}
