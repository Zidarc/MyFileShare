import { DurableObject } from 'cloudflare:workers';
import { type Budget, refill } from './budget';

const ROLES = ['phone', 'laptop'] as const;
type Role = (typeof ROLES)[number];

const peer = (online: boolean) => JSON.stringify({ type: 'peer', online });

/** The apps never send more than this at once. */
const MAX_FRAME = 1024 * 1024;
/**
 * What may still be on its way when a pair has to pause: 1 MiB of file pieces and their answers. Whoever goes on after that is cut off.
 * That can also hit an app that was sending hundreds of tiny files: it connects again, hears that the other one is away, and waits.
 */
const OVERRUN = 200;
/** Save what is left after this many messages. shortcut: up to that many are forgotten when the object sleeps, save more often if that is abused. */
const SAVE_EVERY = 1000;

/** One instance per pairing: passes sealed frames between the phone and the laptop, and tells each when the other is there. */
export class Room extends DurableObject<Env> {
  private readonly perDay = Number(this.env.PAIR_MESSAGES_PER_DAY); // from the command line these are texts
  private budget: Budget;
  private resting: boolean;
  private unsaved = 0;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.budget = ctx.storage.kv.get<Budget>('budget') ?? { left: this.perDay, at: Date.now() };
    this.resting = ctx.storage.kv.get<boolean>('resting') ?? false;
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
    const ready = others.length > 0 && !this.resting;
    server.send(peer(ready));
    if (ready) for (const other of others) other.send(peer(true));
    return new Response(null, { status: 101, webSocket: client });
  }

  webSocketMessage(ws: WebSocket, message: string | ArrayBuffer) {
    if (!this.spend()) {
      if (this.budget.left < -OVERRUN) ws.close(1008, 'too many messages');
      return;
    }
    if (typeof message === 'string') return; // only the relay talks in text
    if (message.byteLength > MAX_FRAME) return ws.close(1009, 'too big');
    for (const other of this.open(opposite(this.roleOf(ws)))) other.send(message);
  }

  /**
   * Takes one message off what this pair may use, so that nobody uses up the day of everybody else. False if there is nothing left:
   * then each device hears that the other one is away, which makes the apps wait, and after a pause that it is back. They go on where
   * they were, a few megabytes at a time.
   */
  private spend(): boolean {
    this.budget = refill(this.budget, this.perDay, Date.now());
    this.budget.left--;
    if (!this.resting && this.budget.left < 0) {
      this.rest(true);
      void this.ctx.storage.setAlarm(Date.now() + Number(this.env.PAIR_REST_SECONDS) * 1000);
    } else if (++this.unsaved >= SAVE_EVERY) {
      this.save();
    }
    return !this.resting;
  }

  alarm() {
    this.rest(false);
  }

  private rest(resting: boolean) {
    this.resting = resting;
    this.ctx.storage.kv.put('resting', resting);
    this.save();
    const [phones, laptops] = ROLES.map((role) => this.open(role));
    if (phones.length && laptops.length) for (const ws of [...phones, ...laptops]) ws.send(peer(!resting));
  }

  private save() {
    this.unsaved = 0;
    this.ctx.storage.kv.put('budget', this.budget);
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
