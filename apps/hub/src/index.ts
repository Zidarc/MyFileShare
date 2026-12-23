import { DurableObject } from 'cloudflare:workers';

const ROLES = ['phone', 'laptop'] as const;
type Role = (typeof ROLES)[number];

const peer = (online: boolean) => JSON.stringify({ type: 'peer', online });

/** One instance per pairing: passes sealed frames between the phone and the laptop, and tells each when the other is there. */
export class Room extends DurableObject<Env> {
  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    // Answered by the runtime without waking this object, so keepalives cost nothing.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair('ping', 'pong'));
  }

  async fetch(req: Request): Promise<Response> {
    const role = new URL(req.url).searchParams.get('role') as Role; // checked by the Worker below
    const [client, server] = Object.values(new WebSocketPair());
    // One socket per role. The newest wins: the old one is usually a dead connection the network hasn't noticed yet.
    for (const old of this.open(role)) old.close(4000, 'replaced');
    this.ctx.acceptWebSocket(server, [role]); // hibernation API: the object can sleep without dropping the socket
    const others = this.open(opposite(role));
    server.send(peer(others.length > 0));
    for (const other of others) other.send(peer(true));
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer) {
    if (typeof message === 'string') return; // only the relay talks in text
    for (const other of this.open(opposite(this.roleOf(ws)))) other.send(message);
  }

  webSocketClose(ws: WebSocket) {
    this.left(ws);
  }

  webSocketError(ws: WebSocket) {
    this.left(ws);
  }

  private left(ws: WebSocket) {
    const role = this.roleOf(ws);
    if (this.open(role).some((other) => other !== ws)) return; // it was replaced, the device is still here
    for (const other of this.open(opposite(role))) other.send(peer(false));
  }

  private roleOf(ws: WebSocket) {
    return this.ctx.getTags(ws)[0] as Role;
  }

  /** Sockets we can still send to (a closing socket throws on send). */
  private open(role: Role) {
    return this.ctx.getWebSockets(role).filter((ws) => ws.readyState === WebSocket.OPEN);
  }
}

const opposite = (role: Role): Role => (role === 'phone' ? 'laptop' : 'phone');

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (url.pathname !== '/ws') return new Response('Not found', { status: 404 });
    if (req.headers.get('Upgrade') !== 'websocket') return new Response('Expected a WebSocket', { status: 426 });
    // The room is sha256 of the pairing key as 64 hex characters; anything else can't be one of ours.
    const room = url.searchParams.get('room') ?? '';
    if (!/^[0-9a-f]{64}$/.test(room)) return new Response('Bad room', { status: 400 });
    if (!ROLES.includes(url.searchParams.get('role') as Role)) return new Response('Bad role', { status: 400 });
    return env.ROOM.getByName(room).fetch(req);
  },
} satisfies ExportedHandler<Env>;
