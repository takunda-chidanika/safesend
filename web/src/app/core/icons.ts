import { inject } from '@angular/core';
import { MatIconRegistry } from '@angular/material/icon';
import { DomSanitizer } from '@angular/platform-browser';

// Drawn for SafeSend, 24 by 24. They take the colour of the text around them.
const ICONS = {
  menu: 'M4 7h16M4 12h16M4 17h16',
  payments: 'M4 9h15M15 5l4 4-4 4M20 15H5M9 11l-4 4 4 4',
  cases: 'M7 4h10v16H7zM10 9h4M10 12h4M10 15h2',
  comparison: 'M4 20h16M8 20v-9M12 20V5M16 20v-6',
  problems: 'M12 4l9 16H3zM12 10v4M12 17v1',
  logout: 'M14 5H6v14h8M10 12h10M17 9l3 3-3 3',
};

export function registerIcons(): void {
  const registry = inject(MatIconRegistry);
  const sanitizer = inject(DomSanitizer);
  for (const [name, path] of Object.entries(ICONS)) {
    // Material takes an icon only as trusted HTML. This text is fixed above and holds nothing from outside.
    const svg = sanitizer.bypassSecurityTrustHtml(
      `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="${path}"/></svg>`,
    );
    registry.addSvgIconLiteral(name, svg);
  }
}
