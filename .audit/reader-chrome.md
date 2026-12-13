# Reader chrome and lanes

Decisions every reader unit follows. Product decisions come from PRINCIPLES.md; this file
settles how they fit together on screen.

## The frame

- **Text is the screen.** Nothing covers it while reading.
- **Chrome appears when the reader scrolls up a little, or taps text that isn't a link,
  note or picture.** It hides again on scroll down, like Chrome and X. System bars follow
  the same rule.
- **Top:** a soft fade in the page color sits behind the status bar, so text never collides
  with the clock and icons, even when the bars are shown.
- **Bottom bar, in the thumb zone:**
  - Left: back to the library.
  - Middle: the chapter title and "N min left in chapter". Reading time comes from word
    counts at a fixed reading speed, never pages. Book titles are set in the reader's typeface,
    titles in capitals in small capitals. Tapping it opens the contents sheet, set like a
    printed contents page: the time left in the book, then the book's parts as headings over
    their chapters, each entry with its reading time, the reader's own in a pill with the time
    left in it and in view, the entries already read quieter.
  - Right: one icon button per feature. Each unit adds its own button when its feature
    exists, in this order: search, highlights, typography ("Aa"). No overflow menu.
- **Scrubber:** a thin handle on the right edge, visible with the chrome, draggable at
  any time. While dragging, a bubble shows the part and the chapter title, the text follows
  live, and marks on the track show where the parts start, longer, and the chapters there is
  room for between them. Near a chapter's start, the handle snaps to it and the text to the
  chapter's first line. The scrubber and the chapter title in the bar are the table of
  contents; there is no contents screen or button.
- **Re-entry mark:** when a book is opened, the line where reading stopped gets a gentle
  accent mark in the margin that fades out after the reader scrolls past it.
- **Sheets:** every secondary surface is a Material 3 bottom sheet that follows the
  finger. That covers the selection sheet, notes, search, highlights, contents and typography.
  There are no dialogs, and the back gesture closes the sheet first. The sheets that list places
  in the book (contents, search, highlights) start their title and rows 28 dp from the sheet's
  edge, set every title the book wrote in the reader's typeface through `BookTitle`, and title a
  group of rows with one heading that stays at the top while the rows pass under it
  (`style/ListSheet.kt`).
- **Taps on text:**
  - A link jumps, and back returns.
  - A note reference opens the note in a sheet.
  - A picture opens fullscreen.
  - Anything else toggles the chrome.
  - Long-press selects a word.

## Lanes

Two workers run at once in separate worktrees, each on its own emulator:

- **Lane A** (inside the text, `ANDROID_SERIAL=emulator-5554`): selection, the action sheet
  and highlights (U3), then notes and pictures (U5), then search (U8).
- **Lane B** (around the text, `ANDROID_SERIAL=emulator-5556`): chrome (U6), then library
  (U2), then typography and themes (U7).

Rules:
- Keep changes to shared files (`ReaderView`, the reader screen, `MainActivity`) small and
  local, so the lanes merge cleanly.
- Before the final report, rebase onto the latest `main` and run the full check again.
- The corpus isn't in git. In a worktree, run `ln -s /mnt/data/Projects/Quokka/corpus corpus`.
