# Quokka — Product Principles

> **Quokka reads like your phone works.** Scroll, pinch, done.

Quokka is an EPUB reader for Android. It is not a better version of existing
readers. It contradicts them.

## Scope: a finished app, not an MVP

Quokka is never an MVP, a prototype or a "first version" to improve later. Those
words are a road to half-baked apps, for people and for agents alike. Everything
Quokka does, it does completely and polished from the first release.

The first release includes everything in this document. The only thing that comes
later is **cross-device sync**, which is the second release. Nothing else is
"for later".

Quokka reads reflowable, DRM-free EPUB books on Android 13 and newer.
Fixed-layout books (comics, picture books) are page-based by nature, and DRM books
aren't the reader's own files, so Quokka doesn't open them. It explains this
kindly instead of failing.

## The core idea: reading apps are still in their iOS 6 era

Before iOS 7, apps imitated physical objects: leather calendars, a compass that
looked like a compass, iBooks with wooden shelves and page-curl animations. That
made sense while people were learning touchscreens. iOS 7 dropped the imitation,
because people no longer needed it, and built what was actually best for the
screen.

Reading apps flattened the *visuals* but kept the imitation at the core:

| Paper imitation (skeuomorphism) | Quokka |
|---|---|
| Pages and page turns | One continuous scroll |
| Page numbers, "locations", percentages | Time left and scroll position |
| Tap zones to turn the page | Thumb gestures, one hand |
| A bookshelf of covers | Opens straight into your book |
| Publisher's print layout | Your layout, on every book |

**The page is the last skeuomorph. Quokka removes it.**

Competitors can't follow. Kindle, Kobo and KOReader are tied to e-ink, where
scrolling doesn't work. Stores need the page for publisher deals and pricing.
Power-user apps would lose their users if they removed options.

## Principles

### 1. Scroll is the only reading UI
There is no page mode, no toggle and no setting for it. Scrolling isn't a feature
of Quokka; it's what Quokka is.

### 2. Built for two-minute bursts
Phone reading happens in a queue, on the bus, while waiting for coffee. Quokka is
optimized for **coming back**, not for long sessions:
- Opening the app takes you straight to your line, with zero taps.
- The last line you read is gently marked, so you never wonder "where was I?"
- Position is saved continuously and restored exactly.

### 3. Your books, your marks, no store
Quokka never sells books. An EPUB opened from Files, Downloads or a messenger just
opens. There is no import wizard and no "all files access" permission.

What the reader adds is as much theirs as the file: their library, their place and
their highlights.
- **Nothing is lost by accident.** Quokka does what was asked at once, then offers
  Undo. It never asks "Are you sure?"
- **Updates and repairs keep everything.** If a book's file is damaged, its place and
  highlights wait for a good copy.
- **Highlights can leave.** The reader can take all of a book's highlights with
  them, in one step.
- **Reading is private.** It needs no account and no connection, and Quokka tells
  nobody what is being read.

### 4. Your style belongs to you, not to the book
Set it up once, and it's right in every book. Quokka keeps what a book *means*
(italics, bold, headings, quotes, images) and replaces how it *looks*
(fonts, sizes, colors, margins, spacing) with your style. Users should never
need an "override book styles" switch, because there's nothing to override.

The words are never ours to change. A formula is drawn as a formula, not flattened
from c² to "c2", and the small readings beside Japanese characters stay beside them.
A damaged stylesheet can cost some italics but no words, so the book still opens. A
damaged chapter is explained, never quietly left out.

### 5. Every setting is a decision we didn't make
We care about the person reading, not about the number of options. The settings
budget:
1. **Text size:** pinch the text.
2. **Typeface:** three curated fonts, previewed live on the page you're reading.
3. **Light/dark:** follows the system and can be overridden.

Before adding anything, ask: *Would a great native app (Photos, X, Chrome) have a
setting for this?* If not, Quokka doesn't either.

**Not in Quokka, by design (these are decisions, not things postponed):** tap
zones, page animations, margin and spacing sliders, font import, custom gestures,
reading statistics, TTS, OPDS, dictionary plugins. Quokka has its own built-in
dictionary instead (see principle 7).

### 6. Thumb-native, one-hand-native
- All controls are in reach of the thumb, at the bottom of the screen. The one
  exception is what a selection offers: its actions float just below the handle
  the finger let go of. That is the shortest move back for the thumb however long
  the selection is, while the bottom of the screen is where the selecting hand rests.
- Adjust by touching, not by configuring: no numbers, units or file names.
- Anything extra opens as a bottom sheet, never a dialog.

### 7. Do the most likely thing, without an extra tap
For every action, ask: *what does the reader most probably want right now?* Then
do it immediately, and keep the other options one step away.

Text selection is the clearest case:
- **One word selected:** they almost certainly want its meaning. The definition
  opens right away in a bottom sheet, and Highlight, Copy, Share and Translate
  float just under the word. The dictionary is English, built in, works offline and
  opens instantly. If the word isn't English, there is nothing to define and
  Translate comes first instead.
- **A sentence or more selected:** they want to keep it or pass it on. Highlight,
  Copy and Share float just under where the finger let go, first. If the book's language differs from the
  phone's language, Translate comes first.
- Other apps' text actions (Google Translate, installed dictionaries) wait behind
  the bar's more button, so nothing Android offers is lost.

An app that just shows a row of buttons and makes you choose is asking you to do
its job.

### 8. Use Android, don't replace it
- Android's own scroll physics: fling and overscroll stretch.
- Text is edge-to-edge. The status bar hides as you scroll down and comes back as
  you scroll up. The navigation handle stays, so leaving a book is always one swipe.
- Predictive back gesture. Material components and motion, in Quokka's own colors.
- Colors are designed, never taken from the wallpaper. The page and everything
  around it are one palette, the same on every phone, so every color a reader sees
  is one we chose and checked.
- A fast scrubber like Google Photos, showing chapter names instead of dates.
  Drag freely past marks for parts and chapters. A dot marks where you started.
  Drag back to it to restore your place. Pull into the title bubble to see the
  chapters on either side. Step vertically or release inside to land on a
  chapter's first line. Hold at the top or bottom of the track to keep stepping.
  Slide back to the scrollbar to move freely from that spot. A little drift
  on the way out leaves the text still. The scrubber and the chapter
  title in the bar, which opens the contents in a sheet, are the table of contents.

### 9. Progress is time, not paper
"6 min left in chapter", not "page 143 of 412".

### 10. Joy at the edges, never in the text
The quokka is the brand. Joy lives in the moments around reading: opening the app,
finishing a chapter, finishing a book, empty states. It never interrupts a
sentence. No guilt streaks: the quokka celebrates you; it doesn't nag you.

### 11. Every tiny thing is wonderful
The goal is that after Quokka, opening another reader feels impossible.

Motion is part of this. Every transition is smooth and has a purpose, sheets
follow the finger, and nothing stutters, jumps or flashes. The app should feel as
pleasant to touch as the best apps on the phone, not "scratchy" like most readers.

That comes from details, for example:
- When you pinch, the sentence under your fingers stays exactly where it is.
- Changing the font or theme doesn't lose your place by even one line.
- Chapter boundaries scroll seamlessly with no loading jumps.
- Opening a book is instant.

## Known risks

- **Spatial memory.** Pages help people remember where things were, and scrolling
  can make it easier to get lost. Answer: chapter markers on the scrubber, the
  "you were here" mark and exact position restore.
- **Engineering.** Smooth continuous scrolling across chapters, with a stable
  position when the size or font changes, is much harder than pagination. It is
  the technical moat and the biggest risk, so it gets built first, to full
  quality.
- **The "just add a page mode" trap.** Adding a toggle turns Quokka into
  "a reader with options" like everyone else. The contradiction only works if we
  keep saying no.
