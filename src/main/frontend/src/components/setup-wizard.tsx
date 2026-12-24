import { useState } from "react";
import { toast } from "sonner";
import { useCreateToken } from "@/api/queries";
import { CopyButton, Snippet } from "@/components/copy-snippet";
import { MarketplaceScopePicker, type ScopeSelection } from "@/components/marketplace-scope-picker";
import { SegmentedGroup } from "@/components/segmented-group";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { DEFAULT_LIFETIME, expiryFor, LIFETIMES, type Lifetime } from "@/lib/token-lifetimes";
import { claudeMcpAddCommand } from "@/lib/mcp-settings";
import { scopeChoiceValid, scopesFor, wizardReachSentence } from "@/lib/token-scope";

/**
 * The credential step: name git's `store` helper for this origin only, then hand it the token.
 *
 * `git credential approve` stores nothing when no helper is configured, and still exits 0, so the
 * step has to configure one. The token is read at a prompt rather than written into the command,
 * which keeps it out of the shell history. The config key is quoted so an IPv6 origin's brackets
 * are not read as a glob. The prompt is a separate `printf` because `read -p` means something else
 * in zsh. The second line is one line so that, pasted together with the first, the `read` runs
 * last and takes the token from the keyboard, not from the paste.
 */
function credentialCommand(origin: string, protocol: string, host: string): string {
  const scheme = protocol.replace(":", "");
  return (
    `git config --global 'credential.${origin}.helper' store\n` +
    `printf 'Token: ' && read -rs SGW_TOKEN && echo && ` +
    `printf 'protocol=${scheme}\\nhost=${host}\\nusername=token\\npassword=%s\\n' "$SGW_TOKEN" ` +
    `| git credential approve; unset SGW_TOKEN`
  );
}

/**
 * What a consumer sees on a marketplace the gateway is not serving yet.
 *
 * Stated in the consumer's terms — the status code their client will print — rather than in the
 * gateway's, because the failure this prevents is reading a correct refusal as a broken gateway.
 * Rendered both here and on the marketplace page: someone who opens the wizard from the header
 * never reads the page top-down.
 */
export function HeldNotice({ marketplace }: { marketplace: string }) {
  return (
    <p
      data-testid="setup-held-notice"
      role="status"
      className="rounded-md border border-dashed bg-muted/50 p-3 text-xs text-muted-foreground"
    >
      Nothing is being served for '{marketplace}' yet. Until a snapshot is approved, a clone is
      answered with <span className="font-mono">404</span> — the commands below are already correct
      and start working the moment one is approved. This is not a credential problem: a wrong or
      revoked token is answered with <span className="font-mono">401</span> instead.
    </p>
  );
}

/**
 * Client setup wizard: composes the git credential configuration, the marketplace-add command
 * and the clone snippet for one marketplace, every URL derived from the browsing origin — the
 * gateway serves the portal and the facade from the same server, so where the browser is, is
 * where git clients go.
 *
 * A token minted here goes through the exact same show-once creation flow as the tokens page:
 * the cleartext lives only in this component's state, is shown in its own field while the
 * wizard stays open, and is gone when it closes — no previously issued secret is ever displayed
 * (the server never returns one, and this component never stores one). No command carries it:
 * the credential step reads it at a prompt.
 *
 * @Requirements GW_AUTH_0014, GW_AUTH_0043, GW_AUTH_0062, GW_AUTH_0063, GW_AUTH_0079, GW_AUTH_0081, GW_FACADE_0042
 */
export function SetupWizard({
  marketplace,
  serving,
  mcpEndpoint = null,
  onRetryMcp,
  onClose,
}: {
  marketplace: string;
  serving: boolean;
  /** The marketplace's own MCP endpoint; the MCP option is offered only when there is one. */
  mcpEndpoint?: string | null;
  /** Set when looking the endpoint up failed, which is not the same as there being none. */
  onRetryMcp?: () => void;
  onClose: () => void;
}) {
  const create = useCreateToken();
  // Defaulted, not blank: the name identifies the credential in a later revocation, and a
  // consumer who has not thought about it is better served by a name that says where it came
  // from than by an empty control between them and a working client.
  const [name, setName] = useState(`${marketplace}-client`);
  const [lifetime, setLifetime] = useState<Lifetime>(DEFAULT_LIFETIME);
  const [cleartext, setCleartext] = useState<string | null>(null);
  // Every marketplace by default, and not this one: git keeps one credential per gateway, so a
  // token limited to this marketplace is the one offered for the next, which then answers as if
  // that marketplace did not exist. Limiting is one click away, starting from this marketplace.
  const [scope, setScope] = useState<ScopeSelection>({ choice: "every", chosen: [] });
  // What the server says the created token may fetch: empty is every marketplace. Not the
  // choice as it stood, so the statement after creation is the token's, not the form's.
  const [issuedScopes, setIssuedScopes] = useState<string[]>([]);

  // Same rule as the tokens page it reuses: the server requires a name (NOT NULL), and a
  // whitespace-only one is no name at all.
  const trimmedName = name.trim();
  // A limited choice that names nothing is not creatable: the API would read it as every marketplace.
  const canCreate = trimmedName.length > 0 && scopeChoiceValid(scope.choice, scope.chosen) && !create.isPending;

  const origin = window.location.origin;
  const { protocol, host } = window.location;
  const cloneUrl = `${origin}/git/${marketplace}`;

  const onCreate = (event: React.FormEvent) => {
    event.preventDefault();
    if (!trimmedName) return;
    create.mutate(
      { name: trimmedName, expiresAt: expiryFor(lifetime), scopes: scopesFor(scope.choice, scope.chosen) },
      {
        onSuccess: (issued) => {
          setCleartext(issued.token ?? null);
          setIssuedScopes(issued.scopes ?? []);
          setName("");
          // The mutation would otherwise keep the cleartext for as long as this wizard stays
          // mounted (GW_AUTH_0081); the value now lives in this component's state alone.
          create.reset();
        },
        onError: (error) => toast.error(error.message),
      },
    );
  };

  return (
    <Dialog open onOpenChange={(open) => (open ? undefined : onClose())}>
      <DialogContent className="max-h-[85vh] overflow-y-auto sm:max-w-2xl">
        <DialogHeader>
          <DialogTitle>Set up a client for '{marketplace}'</DialogTitle>
          <DialogDescription>
            Everything below is derived from this page's own address. Git clients authenticate
            with a personal access token, not with your portal session.
          </DialogDescription>
        </DialogHeader>
        <div className="space-y-5">
          {serving ? null : <HeldNotice marketplace={marketplace} />}
          <form onSubmit={onCreate} className="space-y-2">
            <div className="text-sm font-medium">1. Personal access token</div>
            {cleartext ? (
              <>
                <p className="text-xs text-muted-foreground">
                  Token created — paste it when the credential command below asks for it. It is
                  shown only while this wizard is open; only a hash is stored.
                </p>
                <div className="flex items-start gap-2 rounded-md border bg-muted p-3">
                  <code
                    data-testid="wizard-token-value"
                    className="min-w-0 flex-1 font-mono text-xs break-all"
                  >
                    {cleartext}
                  </code>
                  <CopyButton value={cleartext} label="Copy token" />
                </div>
              </>
            ) : (
              <>
                <div className="flex flex-wrap items-end gap-3">
                  <div className="space-y-2">
                    <Label htmlFor="wizard-token-name">Token name</Label>
                    <Input
                      id="wizard-token-name"
                      value={name}
                      onChange={(event) => setName(event.target.value)}
                      autoComplete="off"
                      placeholder="my-laptop"
                      aria-describedby="wizard-token-name-hint"
                    />
                  </div>
                  <SegmentedGroup
                    label="Expires"
                    value={lifetime}
                    options={LIFETIMES}
                    onChange={setLifetime}
                    describedBy="wizard-token-name-hint"
                  />
                  <Button type="submit" disabled={!canCreate}>
                    {create.isPending ? "Creating…" : "Create token"}
                  </Button>
                </div>
                <MarketplaceScopePicker
                  value={scope}
                  onChange={(next) => {
                    setScope(next);
                    create.reset();
                  }}
                  starting={marketplace}
                />
                {create.isError ? (
                  // The one rule this form cannot mirror is the server's lifetime cap, so the
                  // refusal has to be readable where the choice was made rather than only in a
                  // toast that has already gone by the time the reader looks for it.
                  <p role="alert" className="text-xs text-destructive">
                    {create.error.message}
                  </p>
                ) : null}
                <p id="wizard-token-name-hint" className="text-xs text-muted-foreground">
                  A name is required — it identifies the token in your token list. The lifetime
                  defaults to 30 days; this gateway may cap it lower, in which case a longer choice
                  is refused. Already have a token? Leave this and paste its value when the
                  credential command asks for it; existing token values are never shown again.
                </p>
              </>
            )}
            <p data-testid="wizard-token-reach" className="text-xs text-muted-foreground">
              {cleartext || scopeChoiceValid(scope.choice, scope.chosen)
                ? wizardReachSentence(
                    cleartext ? issuedScopes : (scopesFor(scope.choice, scope.chosen) ?? []),
                    marketplace,
                    cleartext !== null,
                  )
                : "No token is created until at least one marketplace is chosen."}
            </p>
          </form>
          <div className="space-y-2">
            <Snippet
              lead
              title="Store the credential — run this first"
              command={credentialCommand(origin, protocol, host)}
              copyLabel="Copy credential command"
              testId="wizard-credential-config"
            />
            <p data-testid="wizard-credential-note" className="text-xs text-muted-foreground">
              Run it in bash or zsh, then paste the token at the prompt; it is not echoed and never
              reaches your shell history. The first line has git keep credentials for this gateway
              only, in plaintext in <span className="font-mono">~/.git-credentials</span>, readable
              only by you. If you already use an OS keychain helper (macOS Keychain, Git Credential
              Manager, libsecret), skip the first line and the token is stored there instead.
            </p>
          </div>
          {/* The `.git` suffix is what makes Claude Code treat the URL as a git remote (and so use
              the stored credential); without it the URL is fetched as a marketplace file. */}
          <Snippet
            title="2. Add the marketplace to Claude Code"
            command={`claude plugin marketplace add ${cloneUrl}.git`}
            copyLabel="Copy marketplace add command"
            testId="wizard-add-command"
          />
          <Snippet
            title="Or clone directly (after storing the credential above)"
            command={`git clone --depth 1 ${cloneUrl}`}
            copyLabel="Copy clone command"
            testId="wizard-clone-command"
          />
          {mcpEndpoint ? (
            <div className="space-y-2">
              <Snippet
                title="Or use it over MCP (skills only)"
                command={claudeMcpAddCommand(marketplace, mcpEndpoint)}
                copyLabel="Copy MCP add command"
                testId="wizard-mcp-command"
              />
              <p data-testid="wizard-mcp-note" className="text-xs text-muted-foreground">
                It asks for a token that may read this marketplace, without echoing it. The command leaves it in the
                client&apos;s configuration, and other local users can see it in the process list while it runs. Claude Code asks for approval for each skill version unless an
                administrator allows{" "}
                <span className="font-mono">Skill(mcp__{marketplace}__*)</span> in managed
                settings.
              </p>
            </div>
          ) : onRetryMcp ? (
            <p data-testid="wizard-mcp-error" role="alert" className="text-xs text-destructive">
              Whether this marketplace is offered over MCP could not be looked up.{" "}
              <Button type="button" variant="link" size="sm" className="h-auto p-0" onClick={onRetryMcp}>
                Try again
              </Button>
            </p>
          ) : null}
          <p data-testid="wizard-ledger-note" className="text-xs text-muted-foreground">
            The facade serves only the approved snapshot of this marketplace, on the single branch
            'main'. Each fetch it serves is recorded on the audit ledger under your identity; a
            refused request (a <span className="font-mono">401</span> or{" "}
            <span className="font-mono">404</span>) is not.
          </p>
        </div>
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>
            Done
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
