const surfaceColors = new Set([
  '#22242a', 'rgb(34, 36, 42)',
  '#16171a', 'rgb(22, 23, 26)',
  '#171717', 'rgb(23, 23, 23)',
  '#1f1f1f', 'rgb(31, 31, 31)',
  '#202124', 'rgb(32, 33, 36)',
]);
const blackenedSheets = new WeakSet();

const blackenRules = (rules) => {
  for (const { style, cssRules } of rules) {
    for (const property of style ?? []) {
      if (!property.startsWith('--') && property !== 'background-color') continue;
      if (surfaceColors.has(style.getPropertyValue(property).trim().toLowerCase())) {
        style.setProperty(property, '#000', style.getPropertyPriority(property));
      }
    }
    if (cssRules?.length) blackenRules(cssRules);
  }
};

const isDarkPage = () =>
  document.querySelector('meta[name="color-scheme"]')?.content.startsWith('dark');

const blackenNewSheets = () => {
  if (!isDarkPage()) return;
  for (const sheet of document.styleSheets) {
    if (blackenedSheets.has(sheet)) continue;
    blackenedSheets.add(sheet);
    try {
      blackenRules(sheet.cssRules);
    } catch (error) {
      if (error.name !== 'SecurityError') throw error;
    }
  }
};

new MutationObserver(blackenNewSheets).observe(document, { childList: true, subtree: true });
document.addEventListener('load', blackenNewSheets, true);
