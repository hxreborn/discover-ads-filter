const style = document.createElement('style');
style.textContent = css;
new MutationObserver((_, observer) => {
  if (!document.head) return;
  observer.disconnect();
  document.head.append(style);
}).observe(document, { childList: true, subtree: true });
