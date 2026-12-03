/- Copy for the data grid (issue #1989), the spreadsheet-like table a form draws for a table field or a list: for now,
   its keyboard and shortcuts guide, opened by a link in the bar under the grid. Named by the shell's UI-config after the
   home file, since a grid has no UI-config of its own.

   Each group is Markdown, drawn in order; an empty group is left out, and with every group empty the link is not
   offered. A key is named for the platform the person is on through the template data `keys`: `${keys.ctrl}D` reads
   "Ctrl+D", or "⌘D" on a Mac; `${keys.ctrlShift}Z` reads "Ctrl+Shift+Z", or "⌘⇧Z"; `${keys.enter}` reads "Enter",
   or "Return"; `${keys.alt}↑` reads "Alt+↑", or "⌥↑"; and `${keys.home}`, `${keys.end}`, `${keys.pageUp}`, and `${keys.pageDown}` read "Home", "End",
   "Page Up", and "Page Down", or a Mac laptop's "Fn+←", "Fn+→", "Fn+↑", and "Fn+↓". -/

/-where none: the data grid's keyboard guide, the platform's own account of its keys and buttons, the same for
   every client. A client may still reword a group, or empty it to leave it out. -/
# @guide
# +link Keyboard and shortcuts

# +hide Hide shortcuts

# +move
**Move and select.** The arrow keys move the cursor, and with Shift they stretch the selection. Click a cell, then
Shift+click another to select the block between. Click a row's number to select the whole row, and Shift+click another
row's number to select every row between. ${keys.home} and ${keys.end} go to a row's first and last cell, and
${keys.ctrl}${keys.home} and ${keys.ctrl}${keys.end} to the table's. ${keys.pageUp} and ${keys.pageDown} move 20 rows.
Drag a column header's right edge to widen or narrow the column, or double-click it to fit the column to its widest
cell; this browser remembers the widths. A table of more than ten rows has a **Filter rows** box above it: it shows only
the rows holding what you type, and changes, copies, and fills then reach those rows only. Escape clears it.

# +edit
**Edit.** Type to replace the cell, or press ${keys.enter} or F2 to edit what it holds; double-clicking does the same.
In a cell's editor, ${keys.enter} keeps the edit and moves down, adding a row on the last one; Tab and Shift+Tab move
across; and Escape drops the edit. Delete clears the selected cells, and Space switches a yes or no. A column marked
**ƒx** is worked out from the others and cannot be typed into.

# +rows
**Rows.** **Add row** adds an empty row below the cursor. **Duplicate row**, or ${keys.ctrlShift}D, copies every row
the selection touches as a block after them, and selects the copies. ${keys.alt}↑ and ${keys.alt}↓, or the **↑** and
**↓** buttons, move the selected rows a place up or down, to put lines in the order you want. **Remove row** removes
every row the selection touches.

# +copy
**Copy, paste, and fill.** ${keys.ctrl}C copies the selected cells, and ${keys.ctrl}V pastes from the cursor, adding
rows as needed; rows copied from a spreadsheet paste the same way, a header row skipped. ${keys.ctrl}D fills down: the
top cell of each selected column is copied into the cells below it. With one row selected, it copies the row above
instead. ${keys.ctrl}R fills right the same way, across. **Load from file…** reads the rows of a CSV file.

# +undo
**Undo.** ${keys.ctrl}Z takes back the last change to the rows, and ${keys.ctrlShift}Z or ${keys.ctrl}Y makes it
again.

# +example
**To repeat a line for another day,** click its day, press ${keys.ctrlShift}D, and type the new day: the cursor is on
the copy's day. **To repeat several lines,** select them by their numbers first, then press ${keys.ctrlShift}D; the
copies follow them, selected, and ${keys.ctrl}Z takes them back.

# +macOption
On a Mac, the shortcuts with a letter take ⌘. Option with a letter types a character into the cell instead (Option+D
types ∂); only Option with ↑ or ↓, which moves rows, is a shortcut here.
