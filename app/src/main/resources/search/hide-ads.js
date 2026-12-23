const style = document.createElement('style');
style.textContent = `
  #tads, #tadsb, #bottomads, [data-text-ad="1"] { display: none !important; }
  [data-dsktp-pla-or-su]:has([data-text-ad="1"]) { display: none !important; }
`;
new MutationObserver((_, observer) => {
  if (!document.head) return;
  observer.disconnect();
  document.head.append(style);
}).observe(document, { childList: true, subtree: true });
