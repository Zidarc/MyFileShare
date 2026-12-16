import { useEffect, useRef, useState } from 'react';
import { makeKey, pairUrl, parsePairUrl } from '@myfileshare/protocol';
import { renderSVG } from 'uqr';
import { countOutbox } from './db';
import { clearPairing, createPairing, deviceKind, loadPairing, type Pairing } from './pairing';
import SendPage from './SendPage';
import { Items } from './Items';
import { Receiver, type ReceivedItem } from './receive';
import { buttonClass, Page } from './ui';
import { useHub, type Hub } from './useHub';

export default function App() {
  if (location.pathname === '/pair') return <PairPage />;
  if (location.pathname === '/send') return <SendPage />;
  return <Home />;
}

/** Opened from the QR code: saves the key from the link, then removes it from the address bar. */
function PairPage() {
  const [state, setState] = useState<'saving' | 'confirm' | 'done' | 'invalid'>('saving');
  const [key] = useState(() => parsePairUrl(location.href));

  const save = () =>
    createPairing(key!).then(
      () => setState('done'),
      () => setState('invalid'),
    );

  useEffect(() => {
    history.replaceState(null, '', '/pair'); // the key is in state now; don't leave it in the address bar or history
    if (!key) return setState('invalid');
    // A link must not silently replace an existing pairing: anyone could send you one with their own key.
    loadPairing().then((existing) => (existing && existing.key !== key ? setState('confirm') : existing ? setState('done') : save()), () => setState('invalid'));
    // eslint-disable-next-line react-hooks/exhaustive-deps -- runs once on load
  }, []);

  return (
    <Page>
      {state === 'saving' && <p className="text-slate-300">Pairing…</p>}
      {state === 'confirm' && (
        <>
          <p role="alert" className="text-amber-300">This device is already paired. Replace the pairing with the one in this link? Only do this if you just scanned the QR code on your own laptop.</p>
          <div className="flex justify-center gap-2">
            <button className={buttonClass} onClick={() => { setState('saving'); save(); }}>Replace pairing</button>
            <a className={buttonClass} href="/">Keep current</a>
          </div>
        </>
      )}
      {state === 'done' && (
        <>
          <p role="status" className="text-emerald-400 text-lg">Paired ✓</p>
          <p className="text-slate-300">Open MyFileShare from your home screen, or <a className="underline" href="/">continue here</a>.</p>
        </>
      )}
      {state === 'invalid' && <p role="alert" className="text-rose-400">This pairing link is not valid. Scan a fresh QR code from your laptop.</p>}
    </Page>
  );
}

function Home() {
  const [pairing, setPairing] = useState<Pairing | null | undefined>(undefined); // undefined = still loading

  // A laptop with no pairing makes one straight away; a phone has to scan a laptop's QR code.
  useEffect(() => {
    if (pairing !== undefined) return;
    loadPairing().then((p) => (p || deviceKind() === 'phone' ? setPairing(p ?? null) : createPairing(makeKey()).then(setPairing)));
  }, [pairing]);

  if (pairing === undefined) return <Page><p className="text-slate-300">Loading…</p></Page>;
  if (pairing === null)
    return <Page><p className="text-slate-300">Not paired yet. Open MyFileShare on your laptop and scan the QR code with your phone's camera.</p></Page>;
  return <Paired pairing={pairing} onUnpair={() => clearPairing().then(() => setPairing(undefined))} />;
}

function Paired({ pairing, onUnpair }: { pairing: Pairing; onUnpair: () => void }) {
  const [items, setItems] = useState<ReceivedItem[]>([]);
  const [unseen, setUnseen] = useState(0);
  const sendRef = useRef<Hub['send']>(undefined);
  const receiver = useRef<Receiver>(undefined);
  receiver.current ??= new Receiver(
    pairing.kind,
    (item) => {
      setItems((prev) => [item, ...prev]);
      if (document.hidden) setUnseen((n) => n + 1);
    },
    (id) => {
      try {
        sendRef.current?.(JSON.stringify({ type: 'ack', id }));
      } catch (err) {
        console.warn('Could not ack', id, err); // the sender will report that the transfer was not confirmed
      }
    },
  );
  const { connected, devices, send } = useHub(pairing, (data) => receiver.current?.handle(data));
  sendRef.current = send;

  // A background tab shows "(1) MyFileShare" until you come back to it.
  useEffect(() => {
    document.title = unseen > 0 ? `(${unseen}) MyFileShare` : 'MyFileShare';
    const clear = () => document.hidden || setUnseen(0);
    document.addEventListener('visibilitychange', clear);
    return () => document.removeEventListener('visibilitychange', clear);
  }, [unseen]);
  const peer = pairing.kind === 'phone' ? 'Laptop' : 'Phone';
  const peerOnline = devices.some((d) => d.kind !== pairing.kind);
  const [waiting, setWaiting] = useState(0);
  useEffect(() => void countOutbox().then(setWaiting), []);

  return (
    <Page>
      <p role="status" className="inline-flex items-center gap-2 text-lg">
        <span aria-hidden className={`size-2.5 rounded-full ${peerOnline ? 'bg-emerald-400' : 'bg-slate-500'}`} />
        Paired with {peer}
        <span className="sr-only">{peerOnline ? 'online' : 'offline'}</span>
      </p>
      <p className="text-sm text-slate-400">{connected ? 'Hub connected' : 'Connecting to hub…'}</p>
      {waiting > 0 && <p><a className="underline text-slate-300" href="/send">{waiting} waiting to send</a></p>}
      {pairing.kind === 'laptop' && !peerOnline && <PairQr pairingKey={pairing.key} />}
      {items.length > 0 && <Items items={items} />}
      <button className={buttonClass} onClick={onUnpair}>Unpair</button>
    </Page>
  );
}

function PairQr({ pairingKey }: { pairingKey: string }) {
  const link = pairUrl(location.origin, pairingKey);
  return (
    <div className="space-y-3">
      <p className="text-slate-300">Scan with your phone's camera to pair it:</p>
      <div className="mx-auto size-56 rounded-lg overflow-hidden [&>svg]:size-full" dangerouslySetInnerHTML={{ __html: renderSVG(link) }} />
      <input readOnly aria-label="Pairing link" value={link} onFocus={(e) => e.target.select()} className="w-full rounded bg-slate-800 px-2 py-1 text-xs text-slate-300" />
      <button className={buttonClass} onClick={() => navigator.clipboard.writeText(link)}>Copy link</button>
    </div>
  );
}
