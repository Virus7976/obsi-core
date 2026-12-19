# Obsi design system

One design for ObsiTube, ObsiRead and ObsiLearn. The code is in
`src/main/java/app/obsi/core/ui/Design.kt` and `SettingsParts.kt`. Build every screen from these
parts. If a screen needs something new and it can recur, add it here and in core first.

## The feel

Calm, dark-friendly, grouped. A screen is a few quiet blocks, not a stack of loud cards.
Each block says what you need at a glance: a count, a ring, the value a setting has now.
Colour is for the one thing that needs you. Everything else is grey on grey.

Three questions for every screen:

1. What does the person need to see at a glance here? Show it at the right of the row, as a
   value, a count or a ring. Do not make them open a page to learn a state.
2. What is the one action? Give it one clear target. Everything else is quieter.
3. What is clutter? Repeated icons, a line under every row, colour on facts that are not news,
   a chevron on every row, a tinted tile behind every icon. Take it out.

### One job per screen

Each screen does one thing, and does it very well. It does not try to show everything.

- **Library, Feed, Queue, Courses:** one list. Plain rows on the page: no card, no box behind
  them. A quiet grey label over each part. The state of a row (a ring, a dot, "Saved") sits at
  the right or in its one grey line of facts.
- **Home** shows a few of each part (three to five rows), then "See all" opens that part's own
  screen. It never shows a full list and a summary of the same list together.
- **Settings and sheets:** grouped cards (`GroupCard`), each row with its value at the right.
- Secondary things (highlights, stats, a mode that is on) go under a "More" label at the end.
  One exception: when the screen ends in the whole library (hundreds of rows), "More" sits just
  above that list, so it is still in reach.
- One main action, and it is quiet unless it needs you: a pill in `surfaceContainerHighest`,
  not a big accent button.

## Tokens

### Spacing (`Space`)

| Token | dp | Use |
|---|---|---|
| `xs` | 4 | label to its block, icon to its text inside a badge |
| `s` | 8 | between a label and a group, small gaps |
| `m` | 12 | between a row's text and its value |
| `l` | 16 | row side padding, icon to text |
| `xl` | 24 | between unrelated blocks |
| `xxl` | 32 | empty states |
| `gutter` | 16 | side margin of every screen |
| `groupGap` | 20 | between two groups of rows |

Nothing sits at a value off this list.

### Radius (`Radius`)

| Token | dp | Use |
|---|---|---|
| `group` | 24 | a group of rows, a card |
| `tile` | 16 | a small tile, an input |
| `thumb` | 12 | a picture: thumbnail, cover |
| pill | 50% | buttons, search, badges, chips |

The user can scale all radii with the Roundness setting (`AppSettings.roundness`); the theme's
`Shapes` follow it.

### Surfaces

From the theme (`buildScheme` in `Theme.kt`). Three steps only:

| Layer | Colour | Use |
|---|---|---|
| Page | `surface` | the screen behind everything |
| Group | `surfaceContainer` | a group of rows, a card |
| Raised | `surfaceContainerHigh` | round buttons, the search pill, the tab bar |
| Pressed / chosen | `surfaceContainerHighest` | the chosen tab, a row action, a count pill |

A sheet sits on `surfaceContainerLow`. `SmoothSheet` sets `LocalBehind` to it, so the gaps
between rows in a sheet are the sheet's colour. A screen with its own background sets
`LocalBehind` too.

### Type

The theme's fonts: Bricolage for titles and labels, Atkinson for body text.

| Role | Style | Colour |
|---|---|---|
| Screen title ("Settings", "Library") | `headlineLarge` bold, `ScreenTitle` | onSurface |
| Page title next to a back button | `titleLarge` | onSurface |
| Group label ("Your notes") | `bodyMedium`, `GroupLabel` | onSurfaceVariant |
| Row title | `bodyLarge` | onSurface |
| Row line under the title | `bodyMedium` | onSurfaceVariant |
| Row value at the right | `bodyLarge`, tabular figures, `RowValue` | onSurfaceVariant |
| Content section header on Home ("Playlists") | `titleMedium` | onSurface |

Numbers that change or line up use tabular figures (`Tabular`), so they do not jump.

### Colour

- The accent (`primary`) marks the one thing that needs you: the chosen tab, progress, a
  "New" update, saving now.
- Facts are grey: "Offline", "Done", counts, values.
- `error` is for something that failed and needs a fix. Nothing else.
- No gradients, no tinted tile behind each icon, no coloured section titles.

## Parts

### Groups and rows

- `GroupCard { ... }` is one rounded block of rows. Rows inside are joined with a 2 dp gap
  (`RowGap`) painted in the colour behind the group, like a phone's own settings.
  The first row paints no gap.
- `Section(title) { ... }` is a `GroupLabel` over a `GroupCard`, with an optional footer and an
  action at the right of the label.
- `ListRow(title, subtitle, icon, value, onClick, trailing)` is the one row. 56 dp or taller,
  24 dp icon in `onSurface`, title `bodyLarge`. Put the state in `value` ("Ink", "On", "14").
  Use `trailing` for a ring, a switch, a row action.
- No chevron on rows that open a page: the grouped shape already says "tap me".
- `RowDivider()` inside a group is a wider gap: a break between sub-groups.
- Subtitles only when the line carries news ("10 cards left today", "Watching now"). A
  description of what the page is ("Font, text size, the player") is noise on a menu: the value
  says more.

### At a glance

| Part | When |
|---|---|
| `RowValue("Paper")` | the setting's value now |
| `ValueRing("10", progress)` | a count with progress, like cards left today with today's done part as the ring |
| `CountBadge(n)` | a count on an icon or a tab: inverse colours, a ring the colour of what it sits on, 99+ |
| `CountPill(n)` | a quiet count at the end of a list row |
| `StatusDot(on)` | a state that is only on or off, where the word would be too loud |
| `glanceCount(n)` | the text of a count: nothing for 0, "1.2k" past a thousand |
| `RowAction("Mark quote")` | one tap at the end of a row, without opening it |
| `ReviewRow(onClick, left)` | the Review row with its ring, the same in every app |
| `StatsRow(onOpen)` | the streak and this week, with the mini week chart |

Rules:

- Never show "0 things". Show nothing, or a calm sentence ("Nothing due", "Done for today").
- A count on a tab is a `CountBadge`, never the accent: the tab's own colour already says
  which tab you are on.
- The ring's number is what is left; the ring fills with what is done.

### Top of a screen

- Main screen: `ScreenTitle` at the left, `RoundIconButton`s at the right (add, settings).
- Inner page: `RoundIconButton` back at the left, the page's name in `titleLarge` next to it.
  Settings' own menu: the back button, then the big title under it, then the search pill.
- `RoundIconButton` is 48 dp, `surfaceContainerHigh`, 24 dp icon. It can carry a `badge`.

### Search

`SearchField`: a pill in `surfaceContainerHigh`, no outline, search icon, clear button when there
is text. The same in every screen.

### Tabs

`FloatingTabs`: a floating pill at the bottom, icon over a short name, the chosen tab in the
accent with a soft shape behind it that slides. Counts are `CountBadge`s; a dot is the accent.
Every app's Home uses it.

### Sheets

`SmoothSheet`, a `SheetHeader` at the top, `GroupCard`s of `ListRow`s inside, steps that slide in
the same sheet (`SheetPages`) instead of a dialog on a sheet.

How a sheet reads, top to bottom:

1. **Header** (`SheetHeader`): the title in the middle, 20sp SemiBold. Back on the left when this is
   a deeper step; the sheet's one extra button on the right. Both sides keep 56dp, so the title
   stays centred.
2. **What it is about**: one row with an icon and the item's name in grey, when the sheet acts on one
   thing.
3. **The question**: a `CapsLabel` ("WHO CAN SEE IT"): 13sp, upper case, 0.8sp tracking, grey.
4. **The answers**: `ChoiceCards`, 60dp tall, 16dp corners, 8dp apart.
5. **One warning at most**: `NoticeCard`, a soft red (or accent) tinted card with a filled round mark.
6. **The one action**: `PillButton`, full width, 52dp, fully round. Main = inverse colours.
7. **A caption**: `Caption`, one centred grey line on what happens next.

### Menus

A menu (`DrawerMenu`) is a floating card that unrolls from its button:

- 28dp corners (`MenuRadius`), `surfaceContainerHigh`, a 1dp `outlineVariant` hairline, almost no
  shadow (2dp). 232 to 296dp wide. 8dp padding at the top and bottom.
- Rows (`MenuItem`) are 48dp, inset 8dp from the card's sides, so a press and a pick are pills.
  Icon 22dp in grey, name 16sp, a value or a check at the end.
- The top row may be a lone action (like "Scheduled tasks"), then a `MenuDivider`.
- `MenuDivider`: 1dp, inset 24dp from both sides, 8dp above and below.
- `MenuLabel`: a quiet grey name over a group ("Sort by", "Group by"). Never bold, never a button.

### Picked and on

One look for "this is the one picked", everywhere:

- A tint of the accent colour at 14% behind it (`SelectedTint`, `selectedFill()`), with its icon
  and name in the accent colour.
- In a menu: a pill row with a check at the end (`MenuItem(selected = true)`).
- In a sheet: a `ChoiceCard` with a filled radio at the end.
- In settings: a tinted pill chip, no outline.
- Never a thick outline, never bold text, never a second colour for "picked".

### Buttons

- **One main action per sheet or screen**: `PillButton` (Main): inverse colours, full width.
- **A second answer**: `PillButton` (Quiet): `surfaceContainerHighest`, same size.
- **Cannot be undone**: `PillButton` (Danger), and it says what goes ("Delete 3 videos").
- **Top of a screen**: `RoundIconButton`, 48dp circles in `surfaceContainerHigh`, no text.
  A number with a ring goes in a `RingButton` of the same size (like cards left today).
- **In a row**: `RowAction`, a small quiet pill. Never a filled accent button inside a list.

### Labels

| Label | Where | Look |
| --- | --- | --- |
| `GroupLabel` | over a part of a list | bodyMedium, grey, sentence case |
| `MenuLabel` | over a group in a menu | bodyMedium, grey, 24dp in |
| `CapsLabel` | over a question in a sheet | 13sp, upper case, 0.8sp tracking, grey |
| `Caption` | under a sheet's button | bodyMedium, grey, centred |

### Where these numbers come from

From the Claude Android app's menus and share sheet (screenshots, December 2026), checked against
public third-party summaries of Claude's design (a 4dp spacing step, few surface steps, almost no
shadows, quiet upper-case labels). We match the feel: the sizes, the calm and how a pick looks. We
never use Claude's or Anthropic's colours, fonts, logo or wording. Our accent stays our own.

### Empty states

`EmptyState(icon, title, text, action)`: a soft 64 dp circle with the icon, a short title, one
line that says what fills this place, and at most one action. Never a bare "No items".

## Motion

- Springs from `LocalSpring` (the user's Motion setting: calm, lively, playful).
- Things open out of what you tapped (`DrawerMenu`, `pageSlide`).
- The ring and tab highlight animate with the same spring.
- No motion that carries meaning on its own: a transition is never load-bearing.

## Copy

- Plain, short, one idea. Sentence case. Labels say what a thing does ("Mark quote", "Review").
- Values are one word or a number ("On", "Auto", "Ink", "14").
- No em-dash-heavy copy, no "Oops", no exclamation marks.

## Checklist for a new or changed screen

- [ ] It has one job. Lists are plain rows; settings are grouped cards.
- [ ] A pick looks like a pick: accent tint, accent name, a check or a filled radio.
- [ ] A sheet has one `PillButton` at most as its main action.
- [ ] Built from `GroupCard`/`Section`/`ListRow`, not a hand-made card.
- [ ] Every row that has a state shows it at the right.
- [ ] Counts use `glanceCount`, rings or badges; no "0 x".
- [ ] One accent-coloured thing at most, and it is the thing that needs you.
- [ ] No chevrons on menu rows, no tinted icon tiles, no coloured section labels.
- [ ] Spacing on the `Space` scale; radii on the `Radius` scale.
- [ ] An empty state from `EmptyState`.
- [ ] Looked at on the phone in light and dark.
