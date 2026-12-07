import { DurableObject } from 'cloudflare:workers';

/** One instance per pairing room. M1: echoes every message back to its sender. */
export class Room extends DurableObject<Env> {
  async fetch(): Promise<Response> {
    const [client, server] = Object.values(new WebSocketPair());
    // Hibernation API: the object can sleep between messages without dropping the socket.
    this.ctx.acceptWebSocket(server);
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer) {
    ws.send(message);
  }
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (url.pathname !== '/ws') return new Response('Not found', { status: 404 });
    if (req.headers.get('Upgrade') !== 'websocket') return new Response('Expected a WebSocket', { status: 426 });
    // M2 will send sha256(pairing key) as hex; reject anything else that could make arbitrary objects.
    const room = url.searchParams.get('room') ?? '';
    if (!/^[\w-]{1,64}$/.test(room)) return new Response('Bad room', { status: 400 });
    return env.ROOM.getByName(room).fetch(req);
  },
} satisfies ExportedHandler<Env>;
