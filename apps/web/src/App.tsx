import { useEffect, useState } from 'react';
import { encode, parse } from '@myfileshare/protocol';

type Status = { kind: 'connecting' } | { kind: 'connected'; rtt: number } | { kind: 'offline' };

// M1: one shared room until pairing (M2) gives each pair its own.
const WS_URL = `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws?room=lobby`;

export default function App() {
  const [status, setStatus] = useState<Status>({ kind: 'connecting' });

  useEffect(() => {
    let ws: WebSocket;
    let retry: ReturnType<typeof setTimeout>;
    let stopped = false;

    const connect = () => {
      ws = new WebSocket(WS_URL);
      ws.onopen = () => ws.send(encode({ type: 'ping', t: Date.now() }));
      ws.onmessage = (e) => {
        const msg = parse(e.data);
        if (msg?.type === 'ping') setStatus({ kind: 'connected', rtt: Date.now() - msg.t });
      };
      ws.onclose = () => {
        if (stopped) return;
        setStatus({ kind: 'offline' });
        retry = setTimeout(connect, 2000);
      };
    };
    connect();

    return () => {
      stopped = true;
      clearTimeout(retry);
      ws.close();
    };
  }, []);

  const [dot, label] =
    status.kind === 'connected'
      ? ['bg-emerald-400', `Hub connected (${status.rtt} ms)`]
      : status.kind === 'connecting'
        ? ['bg-amber-400', 'Connecting to hub…']
        : ['bg-rose-500', 'Hub offline, retrying…'];

  return (
    <main className="min-h-dvh grid place-items-center bg-slate-900 text-slate-100 p-6">
      <div className="text-center space-y-4">
        <h1 className="text-3xl font-semibold">MyFileShare</h1>
        <p role="status" className="inline-flex items-center gap-2 text-slate-300">
          <span aria-hidden className={`size-2.5 rounded-full ${dot}`} />
          {label}
        </p>
      </div>
    </main>
  );
}
