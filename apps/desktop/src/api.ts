import { invoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { useEffect, useState } from 'react';
import type { Item, Link } from './items.ts';

/** Everything the window shows. The Rust side owns it; we only ask for it again when it says something changed. */
export type View = {
  phone: string | null;
  link: Link;
  code: string | null;
  /** Whether the code can work right now (it needs the internet once). */
  code_ready: boolean;
  /** The phone that scanned the code and is asking its user. */
  joining: string | null;
  metered: boolean;
  outdated: boolean;
  items: Item[];
  computer: string;
  clipboard: boolean;
  autostart: boolean;
  folder: string;
  version: string;
};

export function useView() {
  const [view, setView] = useState<View>();
  useEffect(() => {
    let busy = false;
    let again = false;
    const load = async () => {
      again = true;
      if (busy) return; // the running one goes round once more, so requests never pile up
      busy = true;
      while (again) {
        again = false;
        setView(await invoke<View>('view'));
      }
      busy = false;
    };
    const listening = listen('changed', load);
    void load();
    return () => void listening.then((stop) => stop());
  }, []);
  return { view, reload: async () => setView(await invoke<View>('view')) };
}
