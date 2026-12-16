import { DurableObject } from 'cloudflare:workers';
import { isHello, parseJson, type Device, type Presence } from '@myfileshare/protocol';

const MAX_SOCKETS = 4; // phone, laptop tab, extension, one spare

/** One instance per pairing room. Relays messages between the devices in it and tells them who is online. */
export class Room extends DurableObject<Env> {
  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    // Answered by the runtime without waking this object, so keepalives cost nothing.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong'));
  }

  async fetch(): Promise<Response> {
    const [client, server] = Object.values(new WebSocketPair());
    // Hibernation API: the object can sleep between messages without dropping the socket.
    this.ctx.acceptWebSocket(server);
    if (this.ctx.getWebSockets().length > MAX_SOCKETS) server.close(1008, 'Room is full');
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer) {
    const hello = parseJson(message);
    if (isHello(hello)) {
      const { deviceId, kind, name } = hello;
      ws.serializeAttachment({ deviceId, kind, name } satisfies Device); // survives hibernation
      this.broadcastPresence();
    } else if (ws.deserializeAttachment()) {
      // Only devices that said hello may relay. Everything else goes to the other sockets unchanged.
      for (const other of this.openSockets(ws)) other.send(message);
    }
  }

  webSocketClose(ws: WebSocket) {
    this.broadcastPresence(ws);
  }

  webSocketError(ws: WebSocket) {
    this.broadcastPresence(ws);
  }

  /** Sockets we can still send to (a closing socket throws on send), minus `except`. */
  private openSockets(except?: WebSocket) {
    return this.ctx.getWebSockets().filter((ws) => ws !== except && ws.readyState === WebSocket.OPEN);
  }

  /** Send everyone the list of devices that said hello, skipping `leaving` (a socket that just closed). */
  private broadcastPresence(leaving?: WebSocket) {
    const sockets = this.openSockets(leaving);
    const byId = new Map<string, Device>(); // two tabs of one device count once
    for (const ws of sockets) {
      const device = ws.deserializeAttachment() as Device | null;
      if (device) byId.set(device.deviceId, device);
    }
    const msg = JSON.stringify({ type: 'presence', devices: [...byId.values()] } satisfies Presence);
    for (const ws of sockets) ws.send(msg);
  }
}

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    // A share POST the service worker didn't catch (first launch right after install): ask the user to share again.
    if (url.pathname === '/share-target') return Response.redirect(`${url.origin}/send?error=retry`, 303);
    if (url.pathname !== '/ws') return new Response('Not found', { status: 404 });
    if (req.headers.get('Upgrade') !== 'websocket') return new Response('Expected a WebSocket', { status: 426 });
    // The room is sha256(key) as 64 hex chars; reject anything else so nobody can make arbitrary objects.
    const room = url.searchParams.get('room') ?? '';
    if (!/^[0-9a-f]{64}$/.test(room)) return new Response('Bad room', { status: 400 });
    return env.ROOM.getByName(room).fetch(req);
  },
} satisfies ExportedHandler<Env>;
