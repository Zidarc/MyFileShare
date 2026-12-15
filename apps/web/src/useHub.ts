import { useEffect, useState } from 'react';
import { isPresence, parseJson, type Device } from '@myfileshare/protocol';
import type { Pairing } from './pairing';

export type Hub = { connected: boolean; devices: Device[] };

/** Keeps a WebSocket to the pairing's room open (reconnecting), and tracks who is online. */
export function useHub(pairing: Pairing): Hub {
  const [hub, setHub] = useState<Hub>({ connected: false, devices: [] });
  const { roomId, deviceId, kind, name } = pairing;

  useEffect(() => {
    const url = `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws?room=${roomId}`;
    let ws: WebSocket;
    let retry: ReturnType<typeof setTimeout>;
    let beat: ReturnType<typeof setInterval>;
    let stopped = false;

    const connect = () => {
      ws = new WebSocket(url);
      ws.onopen = () => {
        ws.send(JSON.stringify({ type: 'hello', deviceId, kind, name }));
        beat = setInterval(() => ws.send('ping'), 20_000); // the hub answers 'pong' without waking up
        setHub((h) => ({ ...h, connected: true }));
      };
      ws.onmessage = (e) => {
        const msg = parseJson(e.data);
        if (isPresence(msg)) setHub((h) => ({ ...h, devices: msg.devices }));
      };
      ws.onclose = (e) => {
        clearInterval(beat);
        setHub({ connected: false, devices: [] });
        if (!stopped && e.code !== 1008) retry = setTimeout(connect, 2000); // 1008 = room full, retrying won't help
      };
    };
    connect();

    return () => {
      stopped = true;
      clearTimeout(retry);
      clearInterval(beat);
      ws.close();
    };
  }, [roomId, deviceId, kind, name]);

  return hub;
}
