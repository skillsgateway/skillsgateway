/** Same-origin BFF client: the session cookie is the only credential. */

/**
 * Spring Security's CSRF cookie and header. The cookie is readable by script by
 * design, and echoing it back is what distinguishes a request this application
 * made from one a third-party page made with the same ambient session.
 *
 * @Requirements GW_AUTH_0030
 */
const CSRF_COOKIE = "XSRF-TOKEN";
const CSRF_HEADER = "X-XSRF-TOKEN";

function csrfToken(): string | undefined {
  for (const entry of document.cookie.split(";")) {
    const separator = entry.indexOf("=");
    if (separator > 0 && entry.slice(0, separator).trim() === CSRF_COOKIE) {
      return decodeURIComponent(entry.slice(separator + 1));
    }
  }
  return undefined;
}

export class ApiError extends Error {
  readonly status: number;
  /** What to do about the refusal, when the server says. */
  readonly nextStep?: string;

  constructor(status: number, detail: string, nextStep?: string) {
    super(detail);
    this.status = status;
    this.nextStep = nextStep;
  }
}

async function parseError(response: Response): Promise<ApiError> {
  let detail = `${response.status} ${response.statusText}`;
  let nextStep: string | undefined;
  try {
    const body: unknown = await response.json();
    if (body && typeof body === "object" && "detail" in body && typeof body.detail === "string") {
      detail = body.detail;
    }
    if (body && typeof body === "object" && "nextStep" in body && typeof body.nextStep === "string") {
      nextStep = body.nextStep;
    }
  } catch {
    // Non-JSON error body; keep the status line.
  }
  return new ApiError(response.status, detail, nextStep);
}

/**
 * Ends the browser session through Spring Security's own logout endpoint — the CSRF
 * token the session chain requires is the one every other call already carries — and then
 * returns to the portal root, which re-enters the login. The gateway registers no custom
 * logout handling; this is the default endpoint, called with the default contract.
 *
 * @Requirements GW_AUTH_0045
 */
export async function signOut(): Promise<void> {
  const token = csrfToken();
  const response = await fetch("/logout", {
    method: "POST",
    headers: token === undefined ? {} : { [CSRF_HEADER]: token },
  });
  // A refused sign-out must not look like a finished one.
  if (!response.ok) throw await parseError(response);
  window.location.assign("/");
}

const RELOAD_KEY = "sgw-session-reload";
const RELOAD_WINDOW_MS = 30_000;

/**
 * `/api/**` answers a bare 401 once the session is gone. Reloading the page restarts the
 * OIDC flow. The timestamp in sessionStorage stops a reload loop: a second 401 within the
 * window (login did not take) surfaces as an ordinary error instead of reloading again.
 */
function reloadOnExpiredSession(): void {
  try {
    const last = Number(window.sessionStorage.getItem(RELOAD_KEY));
    if (Date.now() - last < RELOAD_WINDOW_MS) return;
    window.sessionStorage.setItem(RELOAD_KEY, String(Date.now()));
  } catch {
    // Storage blocked: reload at most is unguarded, so do nothing rather than risk a loop.
    return;
  }
  window.location.reload();
}

export async function api<T>(path: string, init?: RequestInit): Promise<T> {
  const token = csrfToken();
  const response = await fetch(path, {
    // Spread init first: headers must win, or a caller passing its own would
    // drop the content type and the token with it.
    ...init,
    headers: {
      "Content-Type": "application/json",
      ...(token === undefined ? {} : { [CSRF_HEADER]: token }),
      ...init?.headers,
    },
  });
  if (response.status === 401) {
    reloadOnExpiredSession();
  }
  if (!response.ok) {
    throw await parseError(response);
  }
  if (response.status === 204) {
    return undefined as T;
  }
  return (await response.json()) as T;
}
