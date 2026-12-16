import type { ReactNode } from 'react';

export const Page = ({ children }: { children: ReactNode }) => (
  <main className="min-h-dvh grid place-items-center bg-slate-900 text-slate-100 p-6">
    <div className="text-center space-y-4 max-w-sm">
      <h1 className="text-3xl font-semibold">MyFileShare</h1>
      {children}
    </div>
  </main>
);

export const buttonClass = 'rounded-lg bg-slate-700 px-3 py-1.5 text-sm hover:bg-slate-600';
