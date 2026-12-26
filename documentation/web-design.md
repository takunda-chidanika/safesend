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

## Dark areas

`styles.scss` switches links, focus outlines and text, outlined and icon buttons to readable colours, depending on where they are:

- **`.on-navy`**: put this class on every element with a navy background, such as the side menu or the sign-in page, and around every `mat-toolbar`. Buttons become mid navy with white text, links white and focus outlines lime. Without it, a toolbar shows white text on light navy buttons.
- **`.on-navy main`**: a `main` element inside a navy area is the white card on the sign-in page. It gets the normal colours back. Do not put a navy area inside a `main` without adding `.on-navy` to it again.

The class does not set the background, the normal text colour or the heading colour. The component does that. Headings are navy by default, so give them a light colour on navy. Short messages (the Material snack bar) are handled already.

## Setting up the app

Copy the templates when the Angular app is created:

| Template | Copy to |
|---|---|
| `documentation/templates/web/_theme.scss` | `web/src/theme/_theme.scss` |
| `documentation/templates/web/styles.scss` | `web/src/styles.scss` |
| `documentation/templates/web/check-colours.mjs` | `web/tools/check-colours.mjs` |
| `documentation/templates/web/check-colours.test.mjs` | `web/tools/check-colours.test.mjs` |

After that, the copies in `web/` are the ones to change.

The app needs `@angular/material`, `@angular/cdk` and `@fontsource/roboto`, each pinned to an exact version. Keep Material and the CDK on the same version.

## The colour check

`check-colours.mjs` fails when it finds a colour outside the theme. CI runs `npm ci`, `npm test` and `npm run build`, but not lint, so add the check to `scripts` in `web/package.json` as `prebuild`. npm then runs it before every build:

```json
"prebuild": "node --test tools/check-colours.test.mjs && node tools/check-colours.mjs"
```

The first half tests the check itself. To run either by hand, use the same commands from `web/`. Both need Node 22 or later and nothing else.

It is a text search that reads one line at a time, so it has limits:

- It misses less common colour names, such as `'teal'`, and names that are not beside a colour property, such as `isNew ? 'green' : 'red'`.
- In TypeScript and HTML it misses a hex value alone on its own line.
- It wrongly reports text that looks like a hex value, such as `Payment: #1234` or an id in quotes like `'#add'`. Reword the text or rename the id.
