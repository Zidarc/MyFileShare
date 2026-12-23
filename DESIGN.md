---
name: MyFileShare
description: Copy here, paste there. Your phone and your laptop as one desk.
colors:
  bg: "#F4F5FB"
  surface: "#FFFFFF"
  ink: "#1C1F3A"
  muted: "#595E7E"
  line: "#D9DCEA"
  amber: "#FFB224"
  on-amber: "#1C1F3A"
  amber-text: "#8F5400"
  good: "#1B7148"
  bad: "#B3261E"
  dark-bg: "#14162B"
  dark-surface: "#1F2242"
  dark-ink: "#ECEEFA"
  dark-muted: "#A9AECD"
  dark-line: "#3A3E66"
  dark-amber-text: "#FFC45C"
  dark-good: "#74D6A4"
  dark-bad: "#FFB4AB"
typography:
  title: { fontFamily: "Segoe UI Variable, Cantarell, Noto Sans, system-ui, sans-serif", fontSize: "20px", fontWeight: 600, lineHeight: 1.3 }
  body: { fontSize: "14px", fontWeight: 400, lineHeight: 1.45 }
  label: { fontSize: "13px", fontWeight: 600, lineHeight: 1.3 }
  small: { fontSize: "12px", fontWeight: 400, lineHeight: 1.35 }
rounded: { control: "8px", panel: "12px", tag: "4px" }
spacing: { xs: "4px", sm: "8px", md: "12px", lg: "16px", xl: "24px" }
components:
  button-primary: { backgroundColor: "{colors.amber}", textColor: "{colors.on-amber}", rounded: "{rounded.control}", height: "44px" }
  button-plain: { backgroundColor: "{colors.surface}", textColor: "{colors.ink}", rounded: "{rounded.control}", height: "44px" }
---

# MyFileShare design

## Overview

**The scene:** a desk, a laptop open, a phone next to it. The user has something in hand and wants it on the other device. They
look at this app for two seconds, or not at all. So: follow the system's light or dark theme, open instantly, answer one
question first ("are they connected?"), then get out of the way.

**The idea: two ends and a line.** The laptop is one end, the phone is the other, and the line between them is the status. It is
the only decoration in the product, and it always means something:

| Line | Meaning | Words next to it |
|---|---|---|
| Solid amber | Direct, over the same Wi-Fi | Connected over Wi-Fi |
| Dashed amber | Through the relay | Connected over the internet |
| Grey with a gap | The other side is away | Phone is away. What you send will wait. |
| Amber filling from the sender's end | Something is moving | photo.jpg, 40% |

## Colors

- **Amber is for what is moving or ready to move:** the line, the main button, progress. Nothing else is amber.
- Amber is a fill, never text on a light background (1.7:1). Text in that family uses `amber-text`.
- `good` and `bad` only appear with a word or an icon, never as the only signal.
- Every text pair is at least 5.5:1 in both themes (checked on 23 Dec 2026).

## Typography

The system's own font on each platform, so nothing is downloaded and it looks at home. Four sizes only. File sizes and
percentages use tabular numbers. On Android the same four roles map to Material `titleLarge`, `bodyMedium`, `labelLarge`,
`bodySmall`, in sp.

## Layout

One column, 420 px wide by default on the laptop, the same order on both devices:
1. The line, with both names and one sentence of status.
2. What needs you, only when something does (finish setup, no permission).
3. Send: the big action.
4. Recent: newest first, both directions in one list.

Settings are a second screen. 16 px side margins, 24 px between groups, 8 px inside them.

## Elevation & Depth

Flat. Panels are separated by `line` borders and the `surface` tone. Only menus and dialogs cast a shadow.

## Shapes

8 px controls, 12 px panels. The tag (the small slanted label from the icon) is the only other shape.

## Components

- **Button:** 44 px high (48 dp on Android). One primary per screen. States: hover (darker 6%), pressed, focus (2 px `ink` ring, 2 px gap), disabled (60%, with the reason in words nearby).
- **Row in Recent:** type icon, name, one line of detail (size, when, state), one action on the right: Copy, Open, Cancel or Try again. While moving, the row's bottom border is the progress bar.
- **Drop area:** the whole window accepts files; the outline appears only while something is dragged over it.
- **Setup step (phone):** what to switch on, why in one short sentence, a button that opens the exact screen, a tick when it is done.
- **States every list and screen has:** empty (says what to do first), waiting, moving, done, failed (says what happened and what to press).

**Motion:** the line reacts in 200 ms; progress moves with the data. Nothing else animates. With "reduce motion" on, states swap without movement.

**Voice:** short and literal. "Sent to vivo V2434", "Waiting for your phone", "Not enough space on your laptop. Free up 1.2 GB and try again."
Say Wi-Fi, internet, phone, laptop. Never say hub, relay, socket, session, peer, payload.

## Do's and Don'ts

- Do say what happens next when something can't happen now.
- Do keep the window useful at 360 px wide and at 200% text size.
- Don't ask for confirmation to receive something.
- Don't add cards inside panels, badges, section labels in capitals, or arrows on buttons.
- Don't animate while idle: an idle window must cost nothing.
