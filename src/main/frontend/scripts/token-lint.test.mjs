import { describe, expect, it } from "vitest";
import { lintSource } from "./token-lint.mjs";

const rules = (source, opts) => lintSource(source, opts).map((f) => `${f.rule}:${f.match}`);

describe("token lint", () => {
  it("passes semantic tokens and the scale", () => {
    expect(rules('<p className="bg-muted p-2 text-xs text-2xs text-muted-foreground text-primary-text text-primary-foreground hover:bg-primary/90" />')).toEqual([]);
  });

  it("flags Tailwind palette colors, with variants and opacity", () => {
    expect(rules('className="bg-red-500 hover:text-slate-700/50 dark:border-t-zinc-200 bg-white bg-mauve-500 text-taupe-50"')).toEqual([
      "palette-color:bg-red-500",
      "palette-color:text-slate-700",
      "palette-color:border-t-zinc-200",
      "palette-color:bg-white",
      "palette-color:bg-mauve-500",
      "palette-color:text-taupe-50",
    ]);
  });

  it("flags arbitrary colors but not color-mix over tokens", () => {
    expect(rules('className="bg-[#1a1a1a] text-[oklch(0.5_0.2_293)] bg-[red] text-[color:#fff] border-[color:Navy] bg-[var(--muted)] supports-[color:oklch(0_0_0)]:bg-muted bg-[color-mix(in_oklch,var(--secondary),var(--foreground)_5%)]"')).toEqual([
      "arbitrary-color:bg-[#1a1a1a]",
      "arbitrary-color:text-[oklch(0.5_0.2_293)]",
      "arbitrary-color:bg-[red]",
      "arbitrary-color:text-[color:#fff]",
      "arbitrary-color:border-[color:Navy]",
    ]);
  });

  it("flags one-off spacing and type sizes, not layout sizes or data variants", () => {
    expect(rules('className="pb-[7px] -mt-[3px] gap-x-[1.5rem] text-[11px] text-[length:11px] max-w-[1600px] grid-cols-[auto_1fr] data-[side=top]:p-2"')).toEqual([
      "arbitrary-spacing:pb-[7px]",
      "arbitrary-spacing:-mt-[3px]",
      "arbitrary-spacing:gap-x-[1.5rem]",
      "arbitrary-spacing:text-[11px]",
      "arbitrary-spacing:text-[length:11px]",
    ]);
  });

  it("flags text-primary used for text", () => {
    expect(rules('className="text-primary underline"')).toEqual(["text-primary:text-primary"]);
  });

  it("applies only the text-primary rule to vendored shadcn code", () => {
    expect(rules('className="bg-black/10 p-[3px] text-primary"', { vendored: true })).toEqual(["text-primary:text-primary"]);
  });

  it("ignores token-lint-allow outside a comment", () => {
    expect(rules('const help = "token-lint-allow";\nclassName="text-primary"')).toEqual(["text-primary:text-primary"]);
    expect(rules('const help = "https://example.com/token-lint-allow";\nclassName="text-primary"')).toEqual(["text-primary:text-primary"]);
  });

  it("honours token-lint-allow on the line or the one above", () => {
    expect(rules("// token-lint-allow: reason\nclassName=\"pb-[7px]\"\nclassName=\"pb-[7px]\" {/* token-lint-allow */}")).toEqual([]);
  });
});
