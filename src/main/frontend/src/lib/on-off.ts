/** The two choices of an on/off segmented control. */
export const ON_OFF = [
  { value: "on", label: "On" },
  { value: "off", label: "Off" },
] as const;

export const onOff = (enabled: boolean | undefined) => (enabled ? "on" : "off");
