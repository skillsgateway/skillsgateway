#!/usr/bin/env node
// Token lint: portal code styles with the design tokens in src/index.css, never with raw values.
// Colors come from semantic tokens (bg-muted, text-muted-foreground, ...), not from Tailwind's palette
// or arbitrary values; spacing and type sizes come from the scale, not one-off pixel values; violet
// text uses text-primary-text, because text-primary fails WCAG AA on dark backgrounds (DESIGN.md).
// src/components/ui/ is shadcn's vendored code, refreshed by the shadcn CLI, so only the last rule
// applies there. A line that truly needs a raw value says why in a comment containing
// "token-lint-allow" on that line or the one above. Run: pnpm lint:tokens (part of pnpm lint).
import { readdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const PALETTE =
  "slate|gray|zinc|neutral|stone|red|orange|amber|yellow|lime|green|emerald|teal|cyan|sky|blue|indigo|violet|purple|fuchsia|pink|rose|mauve|olive|mist|taupe";
const COLOR_UTILITY =
  "bg|text|border(?:-[xytrblse])?|ring|ring-offset|outline|fill|stroke|from|via|to|divide|decoration|shadow|inset-shadow|accent|caret|placeholder";
// CSS named colors, which Tailwind accepts as arbitrary values (bg-[red], text-[color:navy]).
const NAMED_COLORS =
  "aliceblue|antiquewhite|aqua|aquamarine|azure|beige|bisque|black|blanchedalmond|blue|blueviolet|brown|burlywood|cadetblue|chartreuse|chocolate|coral|cornflowerblue|cornsilk|crimson|cyan|darkblue|darkcyan|darkgoldenrod|darkgray|darkgreen|darkgrey|darkkhaki|darkmagenta|darkolivegreen|darkorange|darkorchid|darkred|darksalmon|darkseagreen|darkslateblue|darkslategray|darkslategrey|darkturquoise|darkviolet|deeppink|deepskyblue|dimgray|dimgrey|dodgerblue|firebrick|floralwhite|forestgreen|fuchsia|gainsboro|ghostwhite|gold|goldenrod|gray|green|greenyellow|grey|honeydew|hotpink|indianred|indigo|ivory|khaki|lavender|lavenderblush|lawngreen|lemonchiffon|lightblue|lightcoral|lightcyan|lightgoldenrodyellow|lightgray|lightgreen|lightgrey|lightpink|lightsalmon|lightseagreen|lightskyblue|lightslategray|lightslategrey|lightsteelblue|lightyellow|lime|limegreen|linen|magenta|maroon|mediumaquamarine|mediumblue|mediumorchid|mediumpurple|mediumseagreen|mediumslateblue|mediumspringgreen|mediumturquoise|mediumvioletred|midnightblue|mintcream|mistyrose|moccasin|navajowhite|navy|oldlace|olive|olivedrab|orange|orangered|orchid|palegoldenrod|palegreen|paleturquoise|palevioletred|papayawhip|peachpuff|peru|pink|plum|powderblue|purple|rebeccapurple|red|rosybrown|royalblue|saddlebrown|salmon|sandybrown|seagreen|seashell|sienna|silver|skyblue|slateblue|slategray|slategrey|snow|springgreen|steelblue|tan|teal|thistle|tomato|turquoise|violet|wheat|white|whitesmoke|yellow|yellowgreen";
const SPACING_UTILITY =
  "p[xytrblse]?|m[xytrblse]?|gap(?:-[xy])?|space-[xy]|inset(?:-[xy])?|top|right|bottom|left|text";

export const RULES = [
  {
    id: "palette-color",
    vendored: false,
    re: new RegExp(`(?<![\\w-])-?(?:${COLOR_UTILITY})-(?:(?:${PALETTE})-\\d{2,3}|white|black)(?![\\w-])`, "g"),
    message: "Tailwind palette color: use a semantic token from src/index.css (e.g. bg-muted, text-destructive).",
  },
  {
    // A bracket followed by ":" is a variant (supports-[color:…]:bg-muted), not a declaration.
    id: "arbitrary-color",
    vendored: false,
    re: new RegExp(
      `(?<![\\w-])[\\w-]+-\\[(?:color:)?(?:(?:#|rgba?\\(|hsla?\\(|oklch\\(|oklab\\(|lab\\(|lch\\(|color\\()[^\\]]*|(?:${NAMED_COLORS}))\\](?!:)`,
      "gi",
    ),
    message: "Arbitrary color value: add or reuse a token in src/index.css.",
  },
  {
    id: "arbitrary-spacing",
    vendored: false,
    re: new RegExp(`(?<![\\w-])-?(?:${SPACING_UTILITY})-\\[(?:length:)?-?[\\d.]+(?:px|rem|em)\\]`, "g"),
    message: "One-off spacing or type size: use the scale (p-2, gap-3, text-xs, text-2xs) or add a token.",
  },
  {
    id: "text-primary",
    vendored: true,
    re: /(?<![\w-])text-primary(?![\w-])/g,
    message: "text-primary for text fails contrast in dark mode: use text-primary-text (DESIGN.md).",
  },
];

// The marker counts only as the first word of a comment ("// token-lint-allow: why" or
// "{/* token-lint-allow: why */}"), so a string or URL that contains it, or contains "//",
// does not open an allowance.
const ALLOW = /(?:^|[\s{])(?:\/\/|\/\*)\s*token-lint-allow/;

/** Findings for one file's source; `vendored` marks shadcn's src/components/ui/. */
export function lintSource(source, { vendored = false } = {}) {
  const findings = [];
  const lines = source.split("\n");
  lines.forEach((text, i) => {
    if (ALLOW.test(text) || (i > 0 && ALLOW.test(lines[i - 1]))) return;
    for (const rule of RULES) {
      if (vendored && !rule.vendored) continue;
      for (const m of text.matchAll(rule.re)) {
        findings.push({ line: i + 1, column: m.index + 1, rule: rule.id, match: m[0], message: rule.message });
      }
    }
  });
  return findings;
}

function* walk(dir) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) yield* walk(full);
    else if (/\.(tsx?|css)$/.test(entry.name) && !/\.test\.tsx?$/.test(entry.name) && !entry.name.endsWith(".gen.ts"))
      yield full;
  }
}

function main() {
  const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
  const src = path.join(root, "src");
  const vendoredDir = path.join(src, "components", "ui") + path.sep;
  let count = 0;
  for (const file of walk(src)) {
    // index.css defines the tokens, so raw values belong there.
    if (file === path.join(src, "index.css")) continue;
    for (const f of lintSource(readFileSync(file, "utf8"), { vendored: file.startsWith(vendoredDir) })) {
      console.error(`${path.relative(root, file)}:${f.line}:${f.column}  ${f.match}  [${f.rule}] ${f.message}`);
      count++;
    }
  }
  if (count > 0) {
    console.error(`\ntoken-lint: ${count} finding(s). The tokens live in src/index.css; DESIGN.md says which to use.`);
    process.exit(1);
  }
  console.log("token-lint: no raw colors, one-off spacing or text-primary text.");
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main();
