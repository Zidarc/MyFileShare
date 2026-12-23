import type { ComponentProps, ReactNode } from 'react';

type ButtonProps = ComponentProps<'button'> & { look?: 'primary' | 'plain' | 'quiet' };

const LOOKS = {
  primary: 'bg-amber text-on-amber border-amber hover:brightness-95 active:brightness-90',
  plain: 'bg-surface text-ink border-line hover:border-muted active:bg-bg',
  quiet: 'bg-transparent text-ink border-transparent hover:bg-line/50 active:bg-line',
};

export function Button({ look = 'plain', className = '', ...props }: ButtonProps) {
  return (
    <button
      type="button"
      className={`inline-flex min-h-11 items-center justify-center gap-2 rounded-control border px-4 text-label font-semibold whitespace-nowrap disabled:opacity-60 ${LOOKS[look]} ${className}`}
      {...props}
    />
  );
}

export function IconButton({ label, className = '', ...props }: ComponentProps<'button'> & { label: string }) {
  return (
    <button
      type="button"
      aria-label={label}
      title={label}
      className={`grid size-11 shrink-0 place-items-center rounded-control text-muted hover:bg-line/50 hover:text-ink active:bg-line ${className}`}
      {...props}
    />
  );
}

/** One setting: the whole row is the switch. */
export function Toggle({ label, hint, on, onChange }: { label: string; hint: string; on: boolean; onChange: (on: boolean) => void }) {
  return (
    <label className="flex min-h-11 items-center gap-4 py-3">
      <span className="min-w-0 flex-1">
        <span className="block font-semibold">{label}</span>
        <span className="block text-label text-muted">{hint}</span>
      </span>
      <input type="checkbox" role="switch" className="peer sr-only" checked={on} onChange={(e) => onChange(e.target.checked)} />
      <span
        aria-hidden
        className="h-6 w-10 shrink-0 rounded-full border border-muted bg-surface p-0.5 transition-colors duration-200 after:block after:size-4.5 after:rounded-full after:bg-muted after:transition-transform after:duration-200 peer-checked:border-amber peer-checked:bg-amber peer-checked:after:translate-x-4 peer-checked:after:bg-on-amber peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-ink"
      />
    </label>
  );
}

const ICONS = {
  laptop: 'M4.5 5.5a1 1 0 0 1 1-1h13a1 1 0 0 1 1 1v10h-15zM2.5 18.5h19',
  phone: 'M7 3.5a1 1 0 0 1 1-1h8a1 1 0 0 1 1 1v17a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1zM11 18.5h2',
  file: 'M6 3.5h8l4 4v13H6zM14 3.5v4h4',
  files: 'M8 6.500h7l3 3v11H8zM5 17.500v-14h8',
  picture: 'M3.500 5.500h17v13h-17zM4 16l4.500-4.500 4 4 2.500-2.500 5 5M15.500 9.500h.01',
  text: 'M5 6.500h14M5 11.500h14M5 16.500h8',
  link: 'M10 14l4-4M8.500 11.500 6.300 13.700a2.800 2.800 0 0 0 4 4l2.200-2.200M15.500 12.500l2.200-2.200a2.800 2.800 0 0 0-4-4l-2.200 2.200',
  folder: 'M3.500 6.500h6l2 2.500h9v10h-17z',
  settings: 'M4 7.500h9M17 7.500h3M4 16.500h3M11 16.500h9M13 5.500v4h4v-4zM7 14.500v4h4v-4z',
  back: 'M14.500 5.500 8 12l6.500 6.500',
};
export type IconName = keyof typeof ICONS;

export function Icon({ name, size = 20 }: { name: IconName; size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="round" strokeLinejoin="round" aria-hidden className="shrink-0">
      <path d={ICONS[name]} />
    </svg>
  );
}

export function Heading({ children }: { children: ReactNode }) {
  return <h1 className="text-title font-semibold text-balance">{children}</h1>;
}
