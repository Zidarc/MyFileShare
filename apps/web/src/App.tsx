import { useEffect, useState, type ReactNode } from 'react';
import { makeKey, pairUrl, parsePairUrl } from '@myfileshare/protocol';
import { renderSVG } from 'uqr';
import { clearPairing, createPairing, deviceKind, loadPairing, type Pairing } from './pairing';
import { useHub } from './useHub';

const Page = ({ children }: { children: ReactNode }) => (
  <main className="min-h-dvh grid place-items-center bg-slate-900 text-slate-100 p-6">
    <div className="text-center space-y-4 max-w-sm">
      <h1 className="text-3xl font-semibold">MyFileShare</h1>
      {children}
    </div>
  </main>
);

const buttonClass = 'rounded-lg bg-slate-700 px-3 py-1.5 text-sm hover:bg-slate-600';

export default function App() {
  return location.pathname === '/pair' ? <PairPage /> : <Home />;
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
  const { connected, devices } = useHub(pairing);
  const peer = pairing.kind === 'phone' ? 'Laptop' : 'Phone';
  const peerOnline = devices.some((d) => d.kind !== pairing.kind);

  return (
    <Page>
      <p role="status" className="inline-flex items-center gap-2 text-lg">
        <span aria-hidden className={`size-2.5 rounded-full ${peerOnline ? 'bg-emerald-400' : 'bg-slate-500'}`} />
        Paired with {peer}
        <span className="sr-only">{peerOnline ? 'online' : 'offline'}</span>
      </p>
      <p className="text-sm text-slate-400">{connected ? 'Hub connected' : 'Connecting to hub…'}</p>
      {pairing.kind === 'laptop' && !peerOnline && <PairQr pairingKey={pairing.key} />}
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
