'use client';

import { useEffect, useId, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react';
import { createPortal } from 'react-dom';
import { Button, Skeleton, type ModalProps } from 'antd';
import { LeftOutlined } from '@ant-design/icons';
import './form-screen.css';

type Screen = { element: HTMLElement; back: HTMLButtonElement };
const screens: Screen[] = [];
const subscribeToClient = () => () => {};
const clientSnapshot = () => true;
const serverSnapshot = () => false;
const historyKey = 'cwnuFormScreen';
let entry: { url: string; id: string } | undefined;
let returning = false;
let background: HTMLElement | null = null;
let previousInert = false;

function syncScreens() {
  const top = screens.at(-1);
  if (top && !background) {
    background = document.querySelector<HTMLElement>('.app-content-layer');
    previousInert = background?.inert ?? false;
    if (background) background.inert = true;
  }
  if (!top && background) {
    background.inert = previousInert;
    background = null;
  }
  for (const screen of screens) screen.element.inert = screen !== top;

  if (returning) return;
  if (top && (!entry || history.state?.[historyKey] !== entry.id)) {
    entry = { url: location.href, id: top.element.id + '-' + Date.now() };
    history.pushState({ ...history.state, [historyKey]: entry.id }, '', location.href);
    window.addEventListener('popstate', onBack);
  } else if (!top && entry) {
    if (entry.url === location.href && history.state?.[historyKey] === entry.id) {
      returning = true;
      history.back();
    } else {
      entry = undefined;
      window.removeEventListener('popstate', onBack);
    }
  }
}

function activeDialog() {
  return Array.from(document.querySelectorAll<HTMLElement>('.ant-modal-wrap [role="dialog"]')).reverse()
    .find(dialog => dialog.getClientRects().length > 0);
}

function onBack() {
  const wasReturning = returning;
  const samePage = entry?.url === location.href;
  returning = false;
  entry = undefined;
  window.removeEventListener('popstate', onBack);
  if (!wasReturning && samePage) {
    const dialog = activeDialog();
    if (dialog) dialog.querySelector<HTMLElement>('.ant-modal-close')?.click();
    else screens.at(-1)?.back.click();
  }
  // React may close a child and reveal its parent in the same event.
  if (samePage) requestAnimationFrame(syncScreens);
}

/** A full-page task with its own scroll, heading and actions. The listing stays mounted to preserve filters and scroll. */
export default function FormScreen({
  open = false, children, title, footer, onCancel, onOk, okText = '确定', cancelText = '取消',
  okType, okButtonProps, cancelButtonProps, confirmLoading, loading, closable = true,
  keyboard = true, afterClose, afterOpenChange, forceRender, destroyOnClose, destroyOnHidden, width, rootClassName, className,
}: ModalProps) {
  const id = useId();
  const page = useRef<HTMLElement>(null);
  const back = useRef<HTMLButtonElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const callbacks = useRef({ afterClose, afterOpenChange });
  const mounted = useSyncExternalStore(subscribeToClient, clientSnapshot, serverSnapshot);
  const [visited, setVisited] = useState(open);
  if (open && !visited) setVisited(true);
  useLayoutEffect(() => { callbacks.current = { afterClose, afterOpenChange }; });
  useEffect(() => {
    if (!open || !mounted || !page.current || !back.current) return;
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const screen = { element: page.current, back: back.current };
    screens.push(screen);
    queueMicrotask(syncScreens);
    heading.current?.focus({ preventScroll: true });
    callbacks.current.afterOpenChange?.(true);
    return () => {
      const index = screens.indexOf(screen);
      if (index !== -1) screens.splice(index, 1);
      queueMicrotask(() => {
        syncScreens();
        if (previous?.isConnected && !previous.closest('[inert], [hidden]')) previous.focus({ preventScroll: true });
      });
      callbacks.current.afterOpenChange?.(false);
      callbacks.current.afterClose?.();
    };
  }, [open, mounted]);

  useEffect(() => {
    if (!open || !keyboard) return;
    function onKey(event: KeyboardEvent) {
      if (event.defaultPrevented || event.key !== 'Escape' || event.isComposing || screens.at(-1)?.element !== page.current || activeDialog()) return;
      if (Array.from(document.querySelectorAll<HTMLElement>('.ant-select-dropdown, .ant-picker-dropdown, .ant-popover, .ant-dropdown, .ant-image-preview-wrap')).some(popup => popup.getClientRects().length > 0)) return;
      event.preventDefault();
      back.current?.click();
    }
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, keyboard]);

  if (!mounted || (!open && !forceRender && (!visited || destroyOnClose || destroyOnHidden))) return null;
  const cancel = <Button onClick={event => onCancel?.(event as React.MouseEvent<HTMLButtonElement>)} {...cancelButtonProps}>{cancelText}</Button>;
  const ok = <Button type={okType === 'danger' ? 'primary' : okType || 'primary'} danger={okType === 'danger'} onClick={onOk} loading={confirmLoading} {...okButtonProps}>{okText}</Button>;
  const actions = typeof footer === 'function'
    ? footer(<>{cancel}{ok}</>, { CancelBtn: () => cancel, OkBtn: () => ok })
    : footer === undefined ? <>{cancel}{ok}</> : footer;
  const maxWidth = typeof width === 'number' ? Math.max(680, width) : typeof width === 'string' ? width : undefined;
  return createPortal(
    <main hidden={!open} id={id} ref={page} aria-labelledby={id + '-title'} className={['form-screen', rootClassName, className].filter(Boolean).join(' ')}>
      <header className="form-screen-header">
        <div className="form-screen-bar">
          <button type="button" ref={back} className="form-screen-back" onClick={onCancel} disabled={closable === false || cancelButtonProps?.disabled || !onCancel} aria-label="返回上一级"><LeftOutlined /> 返回</button>
          <h1 id={id + '-title'} ref={heading} tabIndex={-1}>{title}</h1>
        </div>
      </header>
      <div className="form-screen-scroll"><div className="form-screen-content" style={{ maxWidth }}>{loading ? <Skeleton active /> : children}</div></div>
      {actions != null && actions !== false && <footer className="form-screen-footer"><div className="form-screen-actions">{actions}</div></footer>}
    </main>, document.body
  );
}
