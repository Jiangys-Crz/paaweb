'use client';

import { useEffect } from 'react';

const cropSelector = 'body > .md-editor-modal-container > .md-editor-modal-clip';

export function useMarkdownCropScreen() {
  useEffect(() => {
    const observed = new Map<HTMLElement, MutationObserver>();
    let openCrop: HTMLElement | undefined;
    let previousFocus: HTMLElement | undefined;
    let openImageMenu: Element | undefined;

    function attachCrop(clip: HTMLElement) {
      const modal = clip.querySelector<HTMLElement>('.md-editor-modal');
      const close = modal?.querySelector<HTMLElement>('.md-editor-modal-close');
      if (!modal || !close) return;

      modal.setAttribute('role', 'dialog');
      modal.setAttribute('aria-modal', 'true');
      modal.setAttribute('aria-label', modal.querySelector('.md-editor-modal-header')?.textContent?.trim() || '裁剪图片');
      close.setAttribute('role', 'button');
      close.setAttribute('aria-label', '返回编辑器');
      close.tabIndex = 0;

      function syncVisibility() {
        const visible = clip.style.display !== 'none';
        clip.toggleAttribute('data-admin-crop-open', visible);
        if (visible && openCrop !== clip) {
          openCrop = clip;
          previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : undefined;
          close?.focus({ preventScroll: true });
        } else if (!visible && openCrop === clip) {
          openCrop = undefined;
          if (previousFocus?.isConnected) previousFocus.focus({ preventScroll: true });
          previousFocus = undefined;
        }
      }

      const observer = new MutationObserver(syncVisibility);
      observer.observe(clip, { attributes: true, attributeFilter: ['style'] });
      observed.set(clip, observer);
      syncVisibility();
    }

    function syncPortals() {
      for (const clip of document.querySelectorAll<HTMLElement>(cropSelector)) {
        if (!observed.has(clip)) attachCrop(clip);
      }
      for (const [clip, observer] of observed) {
        if (clip.isConnected) continue;
        observer.disconnect();
        observed.delete(clip);
        if (openCrop === clip) openCrop = undefined;
      }
    }

    function handleImageMenu(event: MouseEvent) {
      if (!(event.target instanceof Element)) return;
      const trigger = event.target.closest<HTMLButtonElement>('.cwnu-admin button.md-editor-toolbar-item');
      const dropdown = trigger?.nextElementSibling;
      const wasOpen = dropdown === openImageMenu;
      openImageMenu?.removeAttribute('data-admin-image-menu-open');
      openImageMenu = undefined;
      if (!trigger || trigger.disabled || wasOpen || !dropdown?.matches('.md-editor-dropdown')
        || !dropdown.querySelector('.md-editor-menu-item-image')) return;

      // Keep click-open menus visible when touch emulation fires mouseleave.
      // Reuse the vendor's event to compute the anchored menu position.
      trigger.dispatchEvent(new MouseEvent('mouseenter'));
      dropdown.setAttribute('data-admin-image-menu-open', '');
      openImageMenu = dropdown;
    }

    function handleKeys(event: KeyboardEvent) {
      if (event.isComposing || event.defaultPrevented) return;
      const target = event.target;
      const activate = event.key === 'Enter' || event.key === ' ';
      if (!openCrop) {
        if (event.key === 'Escape' && openImageMenu) {
          openImageMenu.removeAttribute('data-admin-image-menu-open');
          openImageMenu = undefined;
        }
        if (activate && target instanceof HTMLElement && target.matches('.cwnu-admin .md-editor-menu-item-image')) {
          event.preventDefault();
          target.click();
        }
        return;
      }
      if (event.key === 'Escape') {
        event.preventDefault();
        openCrop.querySelector<HTMLElement>('.md-editor-modal-close')?.click();
      } else if (activate && target instanceof HTMLElement
        && openCrop.contains(target) && target.matches('.md-editor-modal-close, .md-editor-clip-upload')) {
        event.preventDefault();
        target.click();
      } else if (event.key === 'Tab') {
        const controls = Array.from(openCrop.querySelectorAll<HTMLElement>('button:not([disabled]), [tabindex="0"]'))
          .filter(control => control.getClientRects().length > 0);
        const first = controls[0], last = controls.at(-1);
        if (!first || !last) return;
        const boundary = event.shiftKey ? first : last;
        if (target !== boundary && target instanceof Node && openCrop.contains(target)) return;
        event.preventDefault();
        (event.shiftKey ? last : first).focus();
      }
    }

    const bodyObserver = new MutationObserver(syncPortals);
    bodyObserver.observe(document.body, { childList: true });
    syncPortals();
    document.addEventListener('click', handleImageMenu);
    document.addEventListener('keydown', handleKeys);
    return () => {
      document.removeEventListener('click', handleImageMenu);
      document.removeEventListener('keydown', handleKeys);
      bodyObserver.disconnect();
      for (const observer of observed.values()) observer.disconnect();
      openImageMenu?.removeAttribute('data-admin-image-menu-open');
    };
  }, []);
}
