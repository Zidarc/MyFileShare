import { useCallback, useEffect, useRef, useState } from 'react';
import { isPresence, parseJson, type Device } from '@myfileshare/protocol';
import type { Pairing } from './pairing';

type Data = string | ArrayBuffer;
export type Hub = {
  connected: boolean;
  devices: Device[];
  /** Throws if the socket is not open. */
  send: (data: string | ArrayBufferView<ArrayBuffer>) => void;
  /** Bytes queued on the socket but not yet sent: wait for it to shrink before sending more. */
  bufferedAmount: () => number;
};

/**
 * Keeps a WebSocket to the pairing's room open (reconnecting), tracks who is online, and passes every message
 * that is not a presence update to `onMessage` (text as a string, file chunks as an ArrayBuffer).
 */
export function useHub(pairing: Pairing, onMessage?: (data: Data) => void): Hub {
  const [state, setState] = useState<{ connected: boolean; devices: Device[] }>({ connected: false, devices: [] });
  const wsRef = useRef<WebSocket | null>(null);
  const onMessageRef = useRef(onMessage);
  onMessageRef.current = onMessage;
  const { roomId, deviceId, kind, name } = pairing;

  useEffect(() => {
    const url = `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws?room=${roomId}`;
    let ws: WebSocket;
    let retry: ReturnType<typeof setTimeout>;
    let beat: ReturnType<typeof setInterval>;
    let stopped = false;

    const connect = () => {
      ws = new WebSocket(url);
      ws.binaryType = 'arraybuffer';
      wsRef.current = ws;
      ws.onopen = () => {
        ws.send(JSON.stringify({ type: 'hello', deviceId, kind, name }));
        beat = setInterval(() => ws.send('ping'), 20_000); // the hub answers 'pong' without waking up
        setState((s) => ({ ...s, connected: true }));
      };
      ws.onmessage = (e: MessageEvent<Data>) => {
        const msg = parseJson(e.data);
        if (isPresence(msg)) setState((s) => ({ ...s, devices: msg.devices }));
        else onMessageRef.current?.(e.data);
      };
      ws.onclose = (e) => {
        clearInterval(beat);
        setState({ connected: false, devices: [] });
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

  const send = useCallback((data: string | ArrayBufferView<ArrayBuffer>) => {
    const ws = wsRef.current;
    if (ws?.readyState !== WebSocket.OPEN) throw new Error('Not connected to the hub');
    ws.send(data);
  }, []);
  const bufferedAmount = useCallback(() => wsRef.current?.bufferedAmount ?? 0, []);

  return { ...state, send, bufferedAmount };
}
