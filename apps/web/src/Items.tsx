import { useEffect, useState } from 'react';
import { buttonClass } from './ui';
import type { ReceivedItem } from './receive';

const IMAGE = /^image\/(png|jpeg|gif|webp|avif|bmp)$/; // not svg
const sizeLabel = (n: number) => (n < 1024 ? `${n} B` : n < 1024 ** 2 ? `${(n / 1024).toFixed(0)} KB` : `${(n / 1024 ** 2).toFixed(1)} MB`);

/** Received items, newest first. */
export function Items({ items }: { items: ReceivedItem[] }) {
  return (
    <ul className="space-y-3 text-left">
      {items.map((item) => (
        <li key={item.id} className="rounded-lg bg-slate-800 p-3">
          {item.kind === 'text' ? <TextItem text={item.text} /> : <FileItem item={item} />}
        </li>
      ))}
    </ul>
  );
}

/** Text is shown as plain text. A line becomes a link only if it is a whole http(s) URL (never javascript:). */
function TextItem({ text }: { text: string }) {
  return (
    <p className="whitespace-pre-wrap break-words">
      {text.split('\n').map((line, i) => (
        <span key={i} className="block">
          {isWebUrl(line) ? <a className="underline text-sky-300" href={line.trim()} target="_blank" rel="noopener noreferrer">{line}</a> : line}
        </span>
      ))}
    </p>
  );
}

function isWebUrl(line: string) {
  try {
    return /^https?:$/.test(new URL(line.trim()).protocol) && /^https?:\/\//i.test(line.trim());
  } catch {
    return false;
  }
}

function FileItem({ item }: { item: Extract<ReceivedItem, { kind: 'file' }> }) {
  const [urls, setUrls] = useState<{ download: string; preview: string | null }>();
  // Created in an effect (not useMemo) so React StrictMode's mount/unmount/mount in dev doesn't leave us with a revoked URL.
  useEffect(() => {
    const download = URL.createObjectURL(item.blob);
    // Only an allow-listed image type is ever put on a blob the browser could render (the sender picks the MIME type).
    const preview = IMAGE.test(item.mime) ? URL.createObjectURL(new Blob([item.blob], { type: item.mime })) : null;
    setUrls({ download, preview });
    return () => {
      URL.revokeObjectURL(download);
      if (preview) URL.revokeObjectURL(preview);
    };
  }, [item]);
  if (!urls) return null;
  return (
    <div className="space-y-2">
      {urls.preview && <img src={urls.preview} alt={item.name} className="max-h-48 rounded" />}
      <p className="break-all">{item.name} <span className="text-slate-400 text-sm">({sizeLabel(item.size)})</span></p>
      <a className={buttonClass + ' inline-block'} href={urls.download} download={item.name}>Download</a>
    </div>
  );
}
