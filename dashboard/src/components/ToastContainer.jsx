import React from 'react';
import { CheckCircle2, AlertTriangle, XCircle, X } from 'lucide-react';

const STYLES = {
  success: {
    icon: CheckCircle2,
    classes: 'border-emerald-500/30 bg-emerald-950/95 text-emerald-100',
    iconClass: 'text-emerald-400',
  },
  warning: {
    icon: AlertTriangle,
    classes: 'border-amber-500/30 bg-amber-950/95 text-amber-100',
    iconClass: 'text-amber-400',
  },
  error: {
    icon: XCircle,
    classes: 'border-rose-500/30 bg-rose-950/95 text-rose-100',
    iconClass: 'text-rose-400',
  },
};

export default function ToastContainer({ toasts, onDismiss }) {
  if (toasts.length === 0) return null;

  return (
    <div className="fixed bottom-4 right-4 z-50 flex flex-col gap-2.5 max-w-sm w-[calc(100vw-2rem)]">
      {toasts.map((toast) => {
        const style = STYLES[toast.variant] || STYLES.success;
        const Icon = style.icon;
        return (
          <div
            key={toast.id}
            className={`flex items-start gap-2.5 rounded-xl border px-4 py-3 shadow-xl backdrop-blur-md ${style.classes}`}
          >
            <Icon className={`h-4 w-4 mt-0.5 shrink-0 ${style.iconClass}`} />
            <div className="flex-1 min-w-0">
              {toast.title && <p className="text-xs font-bold">{toast.title}</p>}
              <p className="text-xs opacity-90">{toast.message}</p>
            </div>
            <button
              type="button"
              onClick={() => onDismiss(toast.id)}
              className="opacity-70 hover:opacity-100 transition-opacity"
              aria-label="Dismiss notification"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        );
      })}
    </div>
  );
}
