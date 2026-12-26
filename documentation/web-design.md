# Web design

The web app uses Angular Material with one theme. Every colour is written down once, in the theme file. Pages use the variables, never a hex value.

## Colours

| Variable | Hex | Use |
|---|---|---|
| `--safesend-navy` | `#023448` | Side menu, top bar, headings |
| `--safesend-dark-navy` | `#022837` | Body text, sign-in background, footer, text on lime |
| `--safesend-mid-navy` | `#1b485a` | Links, focus outlines, menu borders and hover, buttons on navy |
| `--safesend-light-navy` | `#cfe0e7` | Background of every button except the main one |
| `--safesend-lime` | `#bed600` | Main button, active menu item, highlights |
| `--safesend-white` | `#ffffff` | Cards, tables, forms, text on navy |
| `--safesend-page` | `#eeeeee` | Page background |
| `--safesend-line` | `#d5dadd` | Borders and table lines |
| `--safesend-muted` | `#4a5a62` | Secondary text |
| `--safesend-error` | `#b3261e` | Errors and dangerous actions |
| `--safesend-error-light` | `#fce8e6` | Background of an error message |
| `--safesend-chart-new` | `#00769b` | Charts only: the new fraud check |
| `--safesend-chart-old` | `#8a9c00` | Charts only: the old fraud check |

## Rules

- Never put lime text on white, or white text on lime. Neither can be read.
- Never show a status by colour alone. Always add a word or an icon.
- The main button is lime. All other buttons are light navy, or mid navy when they sit on navy.
- Use the chart colours only for old and new on the comparison screen, never for text, buttons or statuses. Label each series in words, because the two colours are close in brightness.

## Setting up the app

Copy the templates when the Angular app is created:

| Template | Copy to |
|---|---|
| `documentation/templates/web/_theme.scss` | `web/src/theme/_theme.scss` |
| `documentation/templates/web/styles.scss` | `web/src/styles.scss` |
| `documentation/templates/web/check-colours.mjs` | `web/tools/check-colours.mjs` |

After that, the copies in `web/` are the ones to change.

The app needs `@angular/material`, `@angular/cdk` and `@fontsource/roboto`, each pinned to an exact version. Keep Material and the CDK on the same version.

Add `node tools/check-colours.mjs` to the `lint` script in `web/package.json`. It runs from `web/` and fails when it finds a colour outside the theme. It is a text search, so reviewers should still look for colours it cannot recognise, such as `'orange'`.
