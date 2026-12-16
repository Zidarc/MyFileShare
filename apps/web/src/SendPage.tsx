import { useEffect, useRef, useState } from 'react';
import { isAck, parseJson } from '@myfileshare/protocol';
import { deleteOutbox, listOutbox } from './db';
import { loadPairing, type Pairing } from './pairing';
import { sendOutboxItem, type Link } from './send';
import { buttonClass, Page } from './ui';
import { useHub } from './useHub';

const ERRORS: Record<string, string> = {
  retry: "Couldn't catch that share. Please share it again.",
  'too-many': 'That is too many files. Share at most 10 at a time.',
  'too-big': 'One of those files is over 100 MB, which is too big for now.',
  failed: "Couldn't save that share. Please try again.",
  blocked: "That didn't come from your phone's share sheet, so it was ignored.",
};

/** Where Android's share sheet lands: delivers whatever is waiting in the outbox to the paired laptop. */
export default function SendPage() {
  const [pairing, setPairing] = useState<Pairing | null | undefined>(undefined);
  useEffect(() => void loadPairing().then((p) => setPairing(p ?? null)), []);

  const error = new URLSearchParams(location.search).get('error');
  if (error) return <Message text={ERRORS[error] ?? ERRORS.failed} />;
  if (pairing === undefined) return <Message text="Loading…" />;
  if (pairing === null) return <Message text="Not paired yet. Open MyFileShare on your laptop, scan its QR code, then share again. What you shared is kept." />;
  return <Sender pairing={pairing} />;
}

const Message = ({ text }: { text: string }) => (
  <Page>
    <p role="status" className="text-slate-300">{text}</p>
    <a className={buttonClass} href="/">Open MyFileShare</a>
  </Page>
);

type Phase = 'waiting' | 'sending' | 'done' | 'empty' | 'error';

function Sender({ pairing }: { pairing: Pairing }) {
  const acks = useRef(new Map<string, () => void>());
  const done = useRef(false);
  const [phase, setPhase] = useState<Phase>('waiting');
  const [line, setLine] = useState('');
  const { connected, devices, send, bufferedAmount } = useHub(pairing, (data) => {
    const msg = parseJson(data);
    if (isAck(msg)) acks.current.get(msg.id)?.();
  });
  const to = pairing.kind === 'phone' ? 'laptop' : 'phone';
  const peerOnline = devices.some((d) => d.kind === to);
  const peer = to === 'laptop' ? 'Laptop' : 'Phone';

  // Sends whatever is in the outbox whenever the other device is online. If it drops mid-send the effect is
  // cleaned up (aborting the send) and starts again from the top when it is back: no resume until M7.
  useEffect(() => {
    if (done.current) return;
    if (!connected || !peerOnline) return setPhase('waiting');
    const ac = new AbortController();
    const link: Link = {
      from: pairing.kind,
      to,
      send,
      bufferedAmount,
      signal: ac.signal,
      waitAck: (id) =>
        new Promise<void>((resolve, reject) => {
          const signal = AbortSignal.any([ac.signal, AbortSignal.timeout(30_000)]);
          acks.current.set(id, resolve);
          signal.addEventListener('abort', () => {
            acks.current.delete(id);
            reject(signal.reason);
          });
        }),
    };

    (async () => {
      const items = await listOutbox();
      if (items.length === 0) return setPhase('empty');
      setPhase('sending');
      for (const item of items) {
        await sendOutboxItem(item, link, setLine);
        await deleteOutbox(item.id);
      }
      done.current = true;
      setPhase('done');
    })().catch((err: Error) => {
      if (ac.signal.aborted && ac.signal.reason?.name !== 'TimeoutError') return; // the other device left; we retry when it is back
      console.error(err);
      setLine(err.name === 'TimeoutError' ? `${peer} did not confirm. Open MyFileShare on it and try again.` : err.message);
      setPhase('error');
    });
    return () => ac.abort();
  }, [connected, peerOnline, pairing.kind, to, peer, send, bufferedAmount]);

  return (
    <Page>
      {phase === 'waiting' && <p role="status" className="text-slate-300">{connected ? `Waiting for ${peer}… Open MyFileShare on it.` : 'Connecting to hub…'}</p>}
      {phase === 'sending' && <p role="status" className="text-slate-300">{line || 'Sending…'}</p>}
      {phase === 'done' && (
        <>
          <p role="status" className="text-emerald-400 text-lg">Sent ✓</p>
          <p className="text-slate-400 text-sm">Press back to return to the app you shared from.</p>
        </>
      )}
      {phase === 'empty' && <p role="status" className="text-slate-300">Nothing to send. Share something from another app.</p>}
      {phase === 'error' && <p role="alert" className="text-rose-400">{line}</p>}
      <a className={buttonClass} href="/">Open MyFileShare</a>
    </Page>
  );
}
