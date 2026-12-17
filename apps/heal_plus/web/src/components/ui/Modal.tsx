import { X } from 'lucide-react';
import { useEffect, useRef, type ReactNode } from 'react';

interface ModalProps {
  open: boolean;
  title?: string;
  onClose: () => void;
  children: ReactNode;
  size?: 'sm' | 'md' | 'lg' | 'xl';
  maxWidth?: string;
}

const sizeClasses = {
  sm: 'max-w-md',
  md: 'max-w-lg',
  lg: 'max-w-2xl',
  xl: 'max-w-5xl'
};

export function Modal({ open, title, onClose, children, size = 'md', maxWidth }: ModalProps) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const node = dialog.current;
    if (!open || !node) return;
    if (typeof node.showModal !== 'function') {
      node.open = true;
      return () => {
        node.open = false;
      };
    }
    node.showModal();
    return () => node.close();
  }, [open]);
  if (!open) return null;

  return (
    <dialog
      ref={dialog}
      aria-label={title}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
      className="heal-dialog fixed inset-0 m-0 h-dvh max-h-none w-full max-w-none overflow-y-auto bg-transparent text-inherit"
    >
      <button
        type="button"
        className="fixed inset-0 bg-slate-950/45 backdrop-blur-sm"
        aria-label="Fechar modal"
        onClick={onClose}
      />
      <div className="flex min-h-full items-center justify-center p-4">
        <section
          className={`relative w-full ${maxWidth || sizeClasses[size]} overflow-hidden rounded-[1.25rem] border border-heal-line bg-white shadow-soft dark:border-zinc-800 dark:bg-zinc-900`}
        >
          {title ? (
            <div className="flex items-center justify-between border-b border-heal-line px-6 py-4 dark:border-zinc-800">
              <h2 className="text-lg font-black text-heal-ink dark:text-white">{title}</h2>
              <button
                type="button"
                onClick={onClose}
                className="flex h-8 w-8 items-center justify-center rounded-xl text-heal-muted transition hover:bg-slate-100 hover:text-heal-ink dark:hover:bg-zinc-800 dark:hover:text-white"
                aria-label="Fechar"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
          ) : null}
          <div className="p-6">{children}</div>
        </section>
      </div>
    </dialog>
  );
}
