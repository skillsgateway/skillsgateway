import { vi } from "vitest";

/**
 * Story tests (both the `storybook` and the `visual` project) assert on the settled state of a
 * story. Enter animations (dialogs, menus, popovers fade and zoom in) would otherwise leave an
 * element at opacity 0 when a play function checks that it is visible, or when a screenshot is
 * taken. Motion itself is not under test here, so it is switched off.
 */
const style = document.createElement("style");
style.dataset.storyTests = "no-motion";
style.textContent = `*, *::before, *::after {
  animation-duration: 0s !important;
  animation-delay: 0s !important;
  transition-duration: 0s !important;
  transition-delay: 0s !important;
}`;
document.head.appendChild(style);

/**
 * Fixtures and stories derive dates from "now" (an expiry tomorrow, a lapse yesterday, a fixture
 * that is "already expired"). A fixed clock keeps both their assertions and their pixels the same
 * from one day to the next. Only Date is faked: timers stay real, so React, user-event and
 * findBy* behave as before. Set at module level so dates computed at import time see it too.
 * Move it forward only together with the fixtures that assume it.
 */
vi.useFakeTimers({ toFake: ["Date"], now: new Date("2026-11-20T09:30:00Z") });
