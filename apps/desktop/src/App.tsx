import { invoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { useEffect, useRef, useState } from 'react';
import { encode } from 'uqr';
import { useView, type View } from './api.ts';
import { detail, isLink, title, toRows, waitsForWifi, type Link, type Row } from './items.ts';
import { Button, Heading, Icon, IconButton, Toggle, type IconName } from './ui.tsx';

export function App() {
  const { view, reload } = useView();
  const [settings, setSettings] = useState(false);
  const [notice, setNotice] = useState('');

  /** Runs a command and shows what went wrong, if anything did. */
  const run = async <T,>(command: string, args?: Record<string, unknown>): Promise<T | undefined> => {
    setNotice('');
    try {
      const answer = await invoke<T>(command, args);
      await reload();
      return answer;
    } catch (error) {
      setNotice(String(error));
    }
  };

  useEffect(() => {
    const listening = listen<string[]>('refused', ({ payload }) => setNotice(payload.length ? refusal(payload) : ''));
    return () => void listening.then((stop) => stop());
  }, []);

  useEffect(() => {
    if (!notice) return;
    const timer = setTimeout(() => setNotice(''), 10_000);
    return () => clearTimeout(timer);
  }, [notice]);

  // The next phone starts on the first page.
  useEffect(() => {
    if (view?.phone === null) setSettings(false);
  }, [view?.phone]);

  if (!view) return null;
  return (
    <main className="flex h-full flex-col">
      {view.phone === null ? (
        <Connect view={view} />
      ) : settings ? (
        <Settings view={view} run={run} onBack={() => setSettings(false)} />
      ) : (
        <Home view={view} run={run} onSettings={() => setSettings(true)} setNotice={setNotice} />
      )}
      <p role="alert" className="text-label text-bad empty:hidden border-t border-line bg-surface px-4 py-3 select-text">
        {notice}
      </p>
    </main>
  );
}

type Run = <T>(command: string, args?: Record<string, unknown>) => Promise<T | undefined>;

const refusal = (folders: string[]) => `"${folders[0]}" is a folder. Zip it first, then send the zip file.`;

// --- Connect a phone ---

function Connect({ view }: { view: View }) {
  return (
    <div className="flex flex-1 flex-col items-center gap-6 overflow-y-auto px-6 py-8">
      <Heading>Connect your phone</Heading>
      {view.code && <Code text={view.code} dim={!view.code_ready} />}
      {view.joining ? (
        <p role="status" className="max-w-[34ch] text-center font-semibold">
          {view.joining} found this computer. Tap Connect on the phone.
        </p>
      ) : view.code_ready ? (
        <ol className="max-w-[40ch] list-decimal space-y-3 pl-5 marker:text-muted">
          <li>Open the camera on your Android phone and point it at this code.</li>
          <li>Install the app if the page asks you to, then tap Connect.</li>
        </ol>
      ) : (
        <p role="status" className="max-w-[40ch] text-center text-muted">
          No internet on this computer. It is needed once, to connect your phone. Trying again by itself.
        </p>
      )}
    </div>
  );
}

function Code({ text, dim }: { text: string; dim: boolean }) {
  const { data, size } = encode(text, { border: 4 });
  const squares = data.flatMap((row, y) => row.flatMap((on, x) => (on ? `M${x} ${y}h1v1h-1z` : [])));
  return (
    <svg viewBox={`0 0 ${size} ${size}`} role="img" aria-label="Code to scan with your phone" shapeRendering="crispEdges" className={`w-60 max-w-full shrink-0 rounded-panel border border-line bg-paper transition-opacity duration-200 ${dim ? 'opacity-25' : ''}`}>
      <path d={squares.join('')} className="fill-print" />
    </svg>
  );
}

// --- Home ---

const STATUS: Record<Link, (phone: string) => string> = {
  wifi: () => 'Connected over Wi-Fi',
  internet: () => 'Connected over the internet',
  away: (phone) => `${phone} is away. What you send will wait.`,
  offline: () => 'No connection. What you send will wait.',
};

function Home({ view, run, onSettings, setNotice }: { view: View; run: Run; onSettings: () => void; setNotice: (text: string) => void }) {
  const rows = toRows(view.items);
  const moving = rows.find((row) => row.state === 'moving');
  const over = useDragOver();
  return (
    <>
      <header className="px-4 pt-4 pb-5">
        <div className="flex items-start justify-between gap-2">
          <Heading>{view.outdated ? 'One of the two apps is too old. Update both.' : STATUS[view.link](view.phone!)}</Heading>
          <IconButton label="Settings" onClick={onSettings} className="-mt-2 -mr-2">
            <Icon name="settings" />
          </IconButton>
        </div>
        <Line view={view} moving={moving} />
      </header>
      <Send run={run} setNotice={setNotice} />
      <section aria-label="Recent" className="flex min-h-0 flex-1 flex-col border-t border-line bg-surface">
        <div className="min-h-0 flex-1 overflow-y-auto">
          {rows.length === 0 && (
            <p className="mx-auto max-w-[36ch] px-4 py-10 text-center text-muted">
              Copy some text here and paste it on your phone. To send a file, drop it on this window.
            </p>
          )}
          <ul>
            {rows.slice(0, 50).map((row) => (
              <Entry key={row.items[0].batch ?? row.items[0].id} row={row} view={view} run={run} />
            ))}
          </ul>
          {rows.some((row) => row.state === 'done' || row.state === 'stopped' || row.state === 'failed') && (
            <div className="flex justify-center py-2">
              <Button look="quiet" onClick={() => run('clear')}>
                Clear the list
              </Button>
            </div>
          )}
        </div>
      </section>
      {over && (
        <div className="pointer-events-none fixed inset-2 grid place-items-center rounded-panel border-2 border-dashed border-ink bg-bg/90">
          <Heading>Drop to send to {view.phone}</Heading>
        </div>
      )}
    </>
  );
}

/** Two ends and a line. The line is the status. */
function Line({ view, moving }: { view: View; moving?: Row }) {
  const progress = moving ? moving.moved / Math.max(moving.size, 1) : 0;
  const connected = view.link === 'wifi' || view.link === 'internet';
  return (
    <div aria-hidden className="mt-4 flex items-center gap-3">
      <span className="flex max-w-[34%] min-w-0 items-center gap-2 text-label font-semibold">
        <Icon name="laptop" />
        <span className="truncate">{view.computer}</span>
      </span>
      <span className="relative h-1 min-w-12 flex-1">
        {moving ? (
          <>
            <span className="absolute inset-0 rounded-full bg-line" />
            <span className={`absolute inset-0 rounded-full bg-amber transition-transform duration-200 ${moving.sent ? 'origin-left' : 'origin-right'}`} style={{ transform: `scaleX(${progress})` }} />
          </>
        ) : view.link === 'wifi' ? (
          <span className="absolute inset-0 rounded-full bg-amber" />
        ) : connected ? (
          <span className="absolute inset-0 bg-[repeating-linear-gradient(90deg,var(--color-amber)_0_10px,transparent_10px_16px)]" />
        ) : (
          <>
            <span className="absolute inset-y-0 left-0 w-[38%] rounded-full bg-muted" />
            <span className="absolute inset-y-0 right-0 w-[38%] rounded-full bg-muted" />
          </>
        )}
      </span>
      <span className={`flex max-w-[34%] min-w-0 items-center gap-2 text-label font-semibold ${connected ? '' : 'text-muted'}`}>
        <span className="truncate">{view.phone}</span>
        <Icon name="phone" />
      </span>
    </div>
  );
}

function Send({ run, setNotice }: { run: Run; setNotice: (text: string) => void }) {
  const [text, setText] = useState('');
  const box = useRef<HTMLTextAreaElement>(null);
  const filled = text.trim() !== '';

  const send = async () => {
    if (filled && (await run('send_text', { text })) !== undefined) setText('');
  };
  const choose = async () => {
    const refused = await run<string[]>('pick_files');
    if (refused?.length) setNotice(refusal(refused));
  };

  // Ctrl+V anywhere: files and images are sent at once, text goes into the box.
  useEffect(() => {
    const onPaste = async (event: ClipboardEvent) => {
      if (event.target === box.current && event.clipboardData?.types.includes('text/plain')) return;
      event.preventDefault();
      const pasted = await run<string | null>('paste');
      if (pasted) setText((now) => now + pasted);
      box.current?.focus();
    };
    window.addEventListener('paste', onPaste);
    return () => window.removeEventListener('paste', onPaste);
  });

  return (
    <form
      className="px-4 pb-4"
      onSubmit={(event) => {
        event.preventDefault();
        void send();
      }}
    >
      <textarea
        ref={box}
        rows={2}
        value={text}
        aria-label="Text for your phone"
        placeholder="Type or paste something for your phone"
        className="block max-h-40 min-h-16 w-full resize-none rounded-control border border-line bg-surface px-3 py-2.5 text-body caret-amber select-text field-sizing-content placeholder:text-muted focus-visible:border-ink focus-visible:outline-none"
        onChange={(event) => setText(event.target.value)}
        onKeyDown={(event) => {
          if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
            event.preventDefault();
            void send();
          }
        }}
      />
      <div className="mt-2 flex gap-2">
        <Button className="flex-1" look={filled ? 'plain' : 'primary'} onClick={choose}>
          Choose files
        </Button>
        {filled && (
          <Button type="submit" className="flex-1" look="primary">
            Send text
          </Button>
        )}
      </div>
    </form>
  );
}

const PICTURES = /\.(jpe?g|png|gif|webp|bmp|heic|avif)$/i;

function iconOf(row: Row): IconName {
  const [first] = row.items;
  if (row.items.length > 1) return 'files';
  if (first.text !== null) return isLink(first.text) ? 'link' : 'text';
  return PICTURES.test(first.name) ? 'picture' : 'file';
}

function Entry({ row, view, run }: { row: Row; view: View; run: Run }) {
  const [first] = row.items;
  const all = (command: string, state: Row['state'][]) => () =>
    row.items.filter((i) => state.includes(i.state)).forEach((i) => void run(command, { id: i.id }));
  const here = !row.sent && row.state === 'done' && first.text === null;
  return (
    <li className="relative border-b border-line">
      <div className="flex min-h-16 items-center gap-3 py-2 pr-2 pl-4">
        <span className="text-muted">
          <Icon name={iconOf(row)} />
        </span>
        <div className="min-w-0 flex-1">
          <p className="truncate font-semibold">{title(row)}</p>
          <p className={`text-small tabular-nums ${row.state === 'failed' ? 'text-bad' : 'text-muted'}`}>{detail(row, view.link, view.metered)}</p>
        </div>
        {(row.state === 'waiting' || row.state === 'moving') && (
          <>
            {waitsForWifi(row, view.metered) && (
              <Button look="quiet" onClick={all('force', ['waiting'])}>
                {row.sent ? 'Send now' : 'Get it now'}
              </Button>
            )}
            <Button look="quiet" onClick={all('cancel', ['waiting', 'moving'])}>
              Cancel
            </Button>
          </>
        )}
        {row.sent && (row.state === 'failed' || row.state === 'stopped') && (
          <Button look="quiet" onClick={all('retry', ['failed', 'stopped'])}>
            Try again
          </Button>
        )}
        {here && (
          <IconButton label="Show in folder" onClick={() => run('reveal', { id: first.id })}>
            <Icon name="folder" />
          </IconButton>
        )}
        {here && row.items.length === 1 && (
          <Button look="quiet" onClick={() => run('open_item', { id: first.id })}>
            Open
          </Button>
        )}
        {first.text !== null && row.state === 'done' && (
          <>
            {isLink(first.text) && (
              <Button look="quiet" onClick={() => run('open_item', { id: first.id })}>
                Open
              </Button>
            )}
            <Button look="quiet" onClick={() => run('copy', { id: first.id })}>
              Copy
            </Button>
          </>
        )}
      </div>
      {row.state === 'moving' && (
        <div
          role="progressbar"
          aria-label={title(row)}
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={Math.floor((100 * row.moved) / Math.max(row.size, 1))}
          className="absolute inset-x-0 -bottom-px h-0.5 origin-left bg-amber transition-transform duration-200"
          style={{ transform: `scaleX(${row.moved / Math.max(row.size, 1)})` }}
        />
      )}
    </li>
  );
}

function useDragOver() {
  const [over, setOver] = useState(false);
  useEffect(() => {
    const listening = [
      listen('tauri://drag-enter', () => setOver(true)),
      listen('tauri://drag-leave', () => setOver(false)),
      listen('tauri://drag-drop', () => setOver(false)),
    ];
    return () => listening.forEach((l) => void l.then((stop) => stop()));
  }, []);
  return over;
}

// --- Settings ---

function Settings({ view, run, onBack }: { view: View; run: Run; onBack: () => void }) {
  const [sure, setSure] = useState(false);
  return (
    <div className="flex-1 overflow-y-auto px-4 pt-2 pb-6">
      <div className="mb-2 -ml-2 flex items-center gap-1">
        <IconButton label="Back" onClick={onBack} autoFocus>
          <Icon name="back" />
        </IconButton>
        <Heading>Settings</Heading>
      </div>
      <div className="divide-y divide-line">
        <Toggle label="Share what I copy" hint="Text you copy here can be pasted on your phone. Passwords from a password manager are never sent." on={view.clipboard} onChange={(on) => run('set_clipboard', { on })} />
        <Toggle label="Start with the computer" hint="So your phone is always connected." on={view.autostart} onChange={(on) => run('set_autostart', { on })} />
        <Setting label="Received files" hint={view.folder}>
          <Button onClick={() => run('pick_folder')}>Change</Button>
        </Setting>
        <Setting label={view.phone ?? ''} hint={sure ? 'The two devices will forget each other.' : 'Your phone'}>
          {sure ? (
            <>
              <Button onClick={() => setSure(false)}>Keep</Button>
              <Button look="primary" onClick={() => run('unpair')}>
                Disconnect
              </Button>
            </>
          ) : (
            <Button onClick={() => setSure(true)}>Disconnect</Button>
          )}
        </Setting>
      </div>
      <div className="mt-4 flex items-center justify-between gap-4">
        <p className="text-small text-muted select-text">MyFileShare {view.version}</p>
        <Button look="quiet" className="-mr-4" onClick={() => run('quit')}>
          Quit
        </Button>
      </div>
    </div>
  );
}

function Setting({ label, hint, children }: { label: string; hint: string; children: React.ReactNode }) {
  return (
    <div className="flex flex-wrap items-center gap-x-4 gap-y-2 py-3">
      <div className="min-w-0 flex-1 basis-40">
        <p className="truncate font-semibold">{label}</p>
        <p className="text-label wrap-anywhere text-muted select-text">{hint}</p>
      </div>
      <div className="flex gap-2">{children}</div>
    </div>
  );
}
