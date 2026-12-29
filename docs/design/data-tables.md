# Data tables

A **table field** is a trait field whose value is a CSV file: rows and columns, typed by the trait, edited in the
webapp as a grid, and checked when its form is saved. It is built on data files (`data-files.md`): the field holds a
file's id, and the table is that file's text.

Built so far: the CSV codec and the `csv` kind (#1881), table fields (#1882), summaries of a column stored in the
trait's derived fields (#1883), the read-only table and the grid's model (#1884), the editable grid (#1885), a sample
trait (#1886), computed columns (#1952), and a list of objects edited as the same grid (#1953). What was left out, and
what would bring each back, is in `deferred-work.md`.

**To try it**, the sample component (loaded in developer environments) declares a global trait, `sample:expenseClaim`:
its `lines` a table of `ExpenseLine`s -- a day, a category (travel, meals, lodging, supplies, other), a description, an
amount, and whether there is a receipt -- at most 200 of them, and its count, total, and latest day stored on each save.
The sample client `globex` takes every global trait, so its users' forms carry it. A second, `sample:quote`, shows a
computed column: a quote's items each have a quantity and a unit price, their amount worked out from the two, and the
quote's count and total stored from them. A third, `sample:timesheet`, is a list of objects in the form's own data: a
timesheet's days, each a day, a task, hours, and whether they are billed, with its count, total hours, and latest day
stored the same way.

Theme: #DTABL.

## CSV text

The kernel's codec (`Csv`, in `common.table`) reads and writes RFC 4180 the same on the JVM and in JS, so the server
judging an uploaded table and the browser reading one agree. It takes CRLF, LF, and CR line ends, quotes around a
cell that holds a delimiter, a quote (doubled), or a line break, and drops a leading byte-order mark; it refuses
control characters but a tab and the line ends, a quote out of place, and a row of another width than the header's,
each problem naming its line. A header's names are read without the spaces around them, and must be there and
distinct. A spreadsheet's paste is read leniently about quotes (`lenientQuotes`): a quote opens a quoted cell only at
the cell's start, and one out of place is text, as a spreadsheet leaves `5" screen` unquoted. At most 5,000 rows, 100
columns, and 10,000 characters a cell. It writes CRLF line ends and a byte-order mark, which is how Excel knows the file
is UTF-8.

**Stored text is never rewritten.** A cell beginning `=`, `+`, `-`, or `@` is a formula to a spreadsheet; only a copy
made to open in one has such a cell guarded with a leading apostrophe (`Csv.spreadsheetCopy`), and a number is left a
number.

## The `csv` kind

A data file of kind `csv` (`FileKinds.csv`, family `table`, 4 MiB, downloaded rather than shown) is told by parsing it
whole when its upload finishes, since text has no mark in its bytes: one whose first bytes are another kind's, one that
is not UTF-8 -- with a hint to save Excel's "CSV UTF-8" -- or one the codec does not read is refused.

## A table field

```kotlin
type("ExpenseLine") {
    type = SCT.kObject
    property("day", "The day it was spent.", required = true) { dayOnlyDate() }
    property("category", "What it was for.") { type = SCT.string; option("meal", "Meal"); option("taxi", "Taxi") }
    property("amount", "How much.", required = true) { type = SCT.number; minimum = 0 }
}
trait("ClaimEntry", "claim", setOf(GedraDataType.formDoc), "An expense claim.") {
    property("lines", "What was spent.") { dataTable("ExpenseLine", maxRows = 500) }
}
```

`dataTable` writes a file field of kind `csv` with `g-fileRows`, the type of one row, and optionally `g-fileMaxRows`.
**The row type is the column list**: each property is a column, named in the CSV's header by its property name and
shown by its title. So a table reuses what a schema already says: `required`, bounds, choices, `pattern`, and
`g-primaryKey`, which here means no two rows share the key.

What the parser holds a table field to:

- `g-fileRows` only on a file field whose kinds are exactly `["csv"]`, and `csv` only with it; `g-fileMaxRows` from 1
  to 5,000, and only beside it. Unset, a table holds 1,000 rows.
- The row type, a `$ref` (bound like an array's `items`) or inline: an object of 1 to 100 declared properties, no union
  and no undeclared properties.
- Each column a value a cell carries as text: a string (with choices or without), an integer, a number, a boolean, a
  day, or a date and time (since #1958, below). A string's choices may be closed, open (`g-openOptions`: suggestions a
  cell may stray from), or sourced (`g-optionsSource`: a list the served schema fills in, as a form field's is), since
  #1965; the grid edits an open one with suggestions, and shows every choice column as a list. Since #2169 a number
  column may have choices too, and a column's choices may follow another column of the row (`g-optionsBy`): each row
  offers, and names its cell by, the choices of its value of that column -- only those of every row while that column is empty -- though a value is
  checked against them all. A column may also be a
  list of text choices (issue #2011), **several choices to a cell**, written joined by a semicolon -- `meals;taxi`, each
  a choice's value, never the CSV's comma, so the cell needs no quoting -- and read with or without spaces around it,
  a label as its value, a repeat once, and commas too where every part is a choice ("Meals, Taxi", as a spreadsheet
  pastes it). An empty cell is no value, so a required column needs one choice; a choice whose value holds a `;` is
  refused, as is a computed list. The grid shows such a cell by its labels ("Meals, Taxi"), edits it with a list to pick
  any of (`tags` for an open one), and its footer counts the rows holding each choice ("Meals 3 · Taxi 2"). Refused: a
  file, binary content, a derived or counted value, a secret,
  a `g-visibleWhen` gate, and a name with spaces around it (a header is read without them, so it could never match).

A client's alteration may lower `g-fileMaxRows`, never raise it, and narrows an inline row type by the usual rules --
fewer columns, fewer choices, more required. A `$ref` row type is the shared type and stays as it is.

### Date-and-time columns

A column whose type is a `date-time` holds a **moment** (issue #1958; `TableColumn.moment`):

- **Stored in UTC, with its zone**, in ISO-8601 (`2026-11-01T07:30:00Z`), its fraction of a second written only when it
  has one (`momentCellText`), so a file means one thing wherever it is read and a round trip neither drops milliseconds
  nor adds them. A cell is read only when it says its zone, `Z` or an offset (`parseMomentOrNull`, in `typedCell`): a
  file uploaded whole with a bare `2026-11-01 01:30` is refused, naming its row ("... is not a date and time with its
  zone"), since the server cannot know which zone it meant.
- **Shown and entered in the client's zone**, as a form's date-time field is (`DisplayZone`, `ZonedEntry`): a cell reads
  `Nov 1, 2026, 1:30 AM CT` -- its tooltip the zone's full name for that time, standard or daylight, its offset, and
  the moment in UTC ("Central Standard Time (GMT-6) · 2026-11-01 07:30 UTC", `momentDetailText`), which tells apart the
  two 1:30s of the night clocks fall back -- the grid says under itself which zone its times are in, and its editor is the zoned picker,
  on the moment's wall clock there. A bare date and time typed, pasted, or loaded from a file into the grid is read in
  that zone and stored in UTC (`gridCellText`): a time the clocks pass twice is the earlier moment, as everywhere else.
- **An editor closed without a change keeps the moment exactly.** `07:30Z` and `06:30Z` both read 01:30 in Chicago on the
  night clocks fall back, so a wall clock read back would move the later one an hour; a wall clock the cell already
  reads keeps the cell as it is, milliseconds and all.
- **Summed up** by its least and its greatest, stored in a `date-time` field (a day field would cut it short); sorted in
  time; read by a condition or a computed column as its ISO text.
- **Downloaded as stored**, UTC with `Z`, under the same header: unambiguous across the repeated hour, and loaded back
  unchanged; a spreadsheet shows it as text.

### Computed columns

A column may be **computed** (issue #1952): worked out from the row's other cells by an expression, never typed.

```kotlin
property("amount", "How much the item comes to.") { type = SCT.number; computed = "quantity * unitPrice" }
```

- **The expression** is the script language a copy template uses (`ScriptExpression`), written bare, naming the row's
  other columns. One computed column may read another, in either order. The parser refuses an expression that does
  not parse or pulls `@t` copy, one naming what is not a column, a cycle, a computed column a row is required to have,
  and `g-computed` beside `g-derived`, `g-counter`, `g-unique`, or `const`. Written where no table reads it -- a form's
  own field -- it refuses the boot or the reload (`misplacedComputedProblems`): there it would do nothing, and a form's
  field is computed by `computeValue` instead.
- **A number column's value is a decimal to the expression**, even when it is whole, so `total / quantity` gives 2.5
  for 10 and 4; only two integer columns divide as whole numbers.
- **Worked out by the kernel on both sides** (`computeRow`), so a grid and a save cannot disagree. Its result is read
  as its column's type through its text, as a typed cell is; a fraction is first rounded to ten places, so
  `3 * 1.10` is `3.3`. An input not filled in leaves the cell empty, which is no problem; anything else -- a division
  by zero, a fraction in a whole-number column, a value below the column's minimum -- is the cell's problem, and stops
  a save as any cell's does.
- **Never trusted from a file.** A read of a table ignores what a file says in a computed column and works it out
  again, so a save, its summaries, and the read-only table all use the expression's value. The grid writes the value
  into the CSV it uploads, so a downloaded copy matches the screen, but no reader takes it from there.
- **Like any column otherwise**: it is sorted by, summed in the footer, and summarized by `summarizeTable`.
- **Drawn apart, and an edit tried on it is said.** Its column is tinted teal from its header down, the header
  carrying an "ƒx" pill whose title is the expression, and a grid cell shows a `not-allowed` cursor and a lock under
  the pointer. A key or a double-click that would edit it opens a pop-up at the cell saying what it is worked out from
  ("Amount is worked out from Quantity and Unit price: change those instead."), and a paste that lands values on it
  says they were skipped, rather than either doing nothing in silence.

## Reading a table

`readTable(rowType, text, maxRows)` in the kernel reads a table as its field's:

- **The header** may name the columns in any order. A name that is no column is refused, listing the columns; a
  required column missing is refused; an optional one missing is empty in every row.
- **Each cell** is read as its column's type (`typedCell`) by the same code on both sides: a number by
  `plainNumberOrNull` -- not `toDoubleOrNull`, which reads `7d` on the JVM and not in JS -- kept whole when it is
  whole, so `12.0` is 12; an integer column refuses a fraction; a boolean by its spellings (yes, true, ...); a day as
  `yyyy-MM-dd`; a choice by its value, then its label, ignoring case. Every cell is read without the spaces around
  it, as a form's field is -- free text too, unless its column keeps them (`g-outerWhitespace: keep`) -- and an empty
  cell is no value. A whole number too large to hold exactly is refused as that, not as a fraction.
- **Each row** is then checked against the row type by the validator, so a bound or a required column fails as it
  would in a form. Then the key, when the row type declares one.

Problems name the row (counting from the first after the header) and the column's label: "Row 4, Amount: 'abc' is not
a number." At most 20 are reported. `canonicalText` is a cell's stored spelling -- a choice's value, `true`, a day --
leaving a number exactly as typed.

## Checked at save

A table field's newly named file is read when its form is saved (`DataFileLinks`, after the file's kind and size):
a table that does not fit the field's columns refuses the save with its first problem and a count of the rest. Only a
file the write newly names is judged, as for any file field. `DataTables` reads a file's bytes and keeps its parse in a
small node-local cache by content hash -- bytes under a hash never change, so an entry is never stale, only evicted --
with its reads against the last few row types asked for, so a reload of a client's schema reads it afresh. A file whose
bytes are gone from the store refuses the save as any unusable file does. `readFor` is what a
computation on a form's data uses to read the table a field names.

Where a table field is a file field -- outside a page that can save a form, which edits it as a grid -- a CSV file is
picked and uploaded, and the save reads it. The picker cannot tell a table by its first bytes, so for a field taking
`csv` it takes a file that carries no other kind's mark (`judgePick`), and leaves the rest to the server.

**Every save of an edited table is a new file**: data files are immutable, so the grid uploads its rows as a new file
and the form names it; the old one is unlinked and swept after the grace. When two people edit the same form, the
last save wins.

## A list of objects as a grid

A trait field that is a **list of objects with plain fields** -- a claim's lines, a quote's items, a grant's budget
lines -- can be edited as the same grid (issue #1953), its rows saved straight into the form's data instead of into a
file. **Which one to declare:**

| | A table field | A list of objects |
| --- | --- | --- |
| Declared by | a file field with `g-fileRows` | a list, and a form layout entry `listAs: grid` |
| The rows are | a CSV file the field names | the field's own value, JSON in the form |
| Suits | hundreds of rows, up to `g-fileMaxRows` (1,000 by default), and a spreadsheet download | tens of rows, up to its `maxItems`, counted in the form's size |
| Saved | as a new file on each save, the old one swept later | with the rest of the form, as any field is |
| Read by | its summaries (`summarizeTable`), the read-only table | reports, listing columns, workflows, `computeValue`, and `summarizeTable`, which reach into a form's data |
| Computed columns | yes (`g-computed`) | not yet (`deferred-work.md`) |

- **When a list is a grid**: when its form layout asks, `field(name, listAs = SLLA.grid)` (`"listAs": "grid"`), and
  never on its own, so no form changes look because its list happens to qualify. A grid can edit an array whose items are
  an object a table's row type could be (`gridListRowType`, `gridListProblem`, the rules above: declared scalar fields
  only, none a file, derived, counted, unique, secret, or gated value); the load refuses `grid` on any other
  list (`listAsNotFit`, naming the column at fault), and beside an `entryLabel` (`entryLabelOnGrid`), since a grid heads
  no entries. Unset, or `entries`, a list keeps its sections, one per item. A client's own layout entry for the field
  replaces the shared one whole, as any layout entry does, so one that rewords a grid list restates `listAs: grid` or
  draws the list as sections again; Design View's copy editor starts from the shared entry and keeps it. Layouts reach
  only forms people fill in, so
  the endpoint catalog and the operator pages draw every list as they always have. Read-only, a grid list is a sortable
  table with a summary footer (`ListTableValue`) and a **Download CSV**, its rows written as a table's file would be and
  made safe for a spreadsheet as a table field's download is (`listSpreadsheetCopy`); one whose item type asks for
  `presentation: table` keeps that plain table.
- **The same model, another store.** `loadGridFromList` reads each item's fields as cells (`cellTextOf`: a number
  written in full, never rounded to a format's places), and `listValue` writes the rows back -- each cell that reads as
  its column's type as that value (a day as its text), one that does not as its text, so the form's validator names it
  too, and an empty cell left out.
- **Saved as the form's values.** The grid emits the list on every change, so the form's own Save and Reset are the
  grid's; it has no Reset table of its own and no `TableDrafts` entry. A list emptied of rows is dropped unless the field
  is required. What the form's validator, or a refused save, finds below the list is listed under the grid in its row
  and column (`placedFailures`), apart from what the grid already marks, since it checks each row by the same validator.
- **Its limit** is the list's `maxItems`, which the validator holds it to as well, else the 1,000 rows a grid is built to
  draw: add row and paste hold to it as a table's grid holds to `g-fileMaxRows`. A list's rows count toward the form's
  size, so a list meant for more than tens of rows is better a table field.
- **Lost against the sections**: the per-item heading (the client's `formEntries.label` copy, `Entry 1`, which a row
  does not have) and a layout's relabeling of an item's fields; the grid's columns are the item type's titles.

## Summaries

A **summary** is one value summing up a column of a table: how many rows, a total, an average, the least, or the
greatest. The kernel computes it (`TableSummary.summarize`) the way a report rolls up forms -- each cell read as its
column's kind, empty cells left out, a sum of whole numbers kept whole (falling back to a fraction rather than
overflowing), an average whole when it comes out whole -- so the grid's footer, which shows one live, and a save, which
stores one, run the same code and cannot disagree. Unlike a report's, a total of decimals is rounded to the most decimal
places among its cells, and an average to ten: a summary is stored, so `1.10 + 2.20` is kept as `3.3`, not floating
point's `3.3000000000000003`.

**Stored in the trait's own derived fields** by the write function `summarizeTable(target, table, combine, column)`
-- whose `table` is a table field or, since #1953, a list of objects edited as a grid, read straight from the data --
beside `computeValue` among a type's `g-onWrite` functions, so a listing, a report, or a workflow reads a claim's total
as any field:

```kotlin
property("lineCount", "How many lines.") { type = SCT.integer; derived = true }
property("totalAmount", "The lines' total.") { type = SCT.number; derived = true }
property("lastSpentOn", "The latest day.") { dayOnlyDate(); derived = true }
onWrite(
    summarizeTable("lineCount", "lines", ReportCombine.count),
    summarizeTable("totalAmount", "lines", ReportCombine.sum, "amount"),
    summarizeTable("lastSpentOn", "lines", ReportCombine.max, "day"),
)
```

- **Checked when the type loads**: the table is a table field of the same type, or a list of objects with plain fields; the column, when named, is one of its
  row type's; the combine is one of the five and allowed for the column's kind (a sum or an average of numbers only, no
  least or greatest of a yes or no), and a count when no column is named; the target is derived, not gated by
  `g-visibleWhen`, and holds what the combine gives -- a number (an integer only where the result is always whole), a
  day for a day's least or greatest, a plain string for text's.
- **Computed on every write** from the table the field names, read through `DataTables.summaryRead` (cached by hash,
  so a save that checks a newly named table reads it once, and the file looked up once for all of a trait's summaries
  of it). No table, a table that does not fit its columns, or bytes that cannot be read, whatever the store threw,
  **clear the target** rather than failing the write. The write functions run before the link hook in the same
  transaction, so a save the link hook refuses for its table rolls the summary back with it. A summary its target does not
  take, such as a total over the field's limit, refuses the save instead, saying what it came to (#2176).
- **Only a file the writer may read is summed up**: for the system, one some live form links -- it acts on nobody's
  behalf, and a value stored before its field held tables was never checked -- and for a person, one their read scope
  admits or a live form links. The table is read as the form's client's, so whatever runs the functions -- a write, a
  recompute, a publish's impact report -- runs them in that client.
- **Stale values** are what any derived value's are: the nightly recompute (`StateRecomputeJob`) asks
  `computedDataCurrent`, which runs the functions again and compares. A summary changes only with its table, which only
  a write changes, so a recompute finds it current -- at the cost of reading each form's table to know so (see
  `deferred-work.md`).
- **Grouped by a column, or of the rows a condition picks** (issue #1957). `groupBy` names a text or choice column:
  the summary is then a map from each of its values to that group's summary -- a choice column's groups in its choices'
  order, a text column's in alphabetical order -- stored in a derived field declared `mapOfValues { ... }`, whose values
  hold what the combine gives. A row with no value in the group column is in no group, and a group whose summary has no
  value is left out. Grouped by a column of several choices to a cell (issue #2011), a row is in the group of each of
  its choices, so `count` grouped by it is how many rows hold each choice -- what its footer shows; of such a column
  itself, only a `count` is allowed, of the rows holding any. `where` is a condition on the row's columns in the expression language, as a computed column's is
  written (`receipt`, `amount > 100 && category == 'travel'`), checked at load to read only the table's columns and
  pull no copy; a row counts only when it comes out true, so one missing a value the condition reads is left out (`?:`
  says what to read instead). Both may be given: a total per category of the lines with a receipt. The sample claim
  stores `totalByCategory` and `receiptedTotal` so. Worked out by the kernel's `TableSummarySpec`, the save and the form
  alike. **Reading one elsewhere:** a listing column's template reads a map's entry (`${totalByCategory.travel}`), but a
  report's path cannot yet step into a map (`deferred-work.md`). A form read shows a map of plain values as a line per
  key (`map-value`).
- **Shown following the grid while the form is edited** (issue #1956). A form being filled in draws each summary's target
  read-only, though it is derived, holding the summary as the grid now has it: worked out in the page from the type's
  `g-onWrite` usages, which the served schema carries (`tableSummaryUsages`), by the code a save runs
  (`TableSummaryUsage.valueOf`: `TableSummary.summarize`, then the target's type). A table field's rows come from its
  grid, through the page's `TableDrafts` (`rowsOf`, `watchRows`); a list's are the form's own values. So a claim's
  Lines claimed, Total, and Last spent change as its lines do, and read what the save then stores. The value is shown,
  never sent: the save works it out again on the server, which stays the authority. Until a table field's grid has read
  its file -- and on a page with no grid -- the field shows the value stored.

## In the webapp

**Read-only, a table field shows its table** (`DataTableValue`): the file, with **Download CSV** -- a copy made safe for
a spreadsheet, never the stored text -- then the rows under the field's columns, a choice by its label and a yes or no
in words, numbers to the right, and a footer summing up each column as the grid will (a total for a number, how many
are filled in otherwise) by the kernel's `TableSummary`, which a save's stored summaries run too. The file's text is
read once and kept by its id -- content never changes under an id -- with its parse, so the table drawn and the copy
downloaded come from one read; a page keeps the 16 it used most recently.

**The grid's model** (`DataGridModel.kt`) is pure, so every change is a function a test calls: a `GridState` of the
columns, the rows as cell text (a cell's stored spelling, `canonicalText`), the cursor, the selection, the cell being
edited, and whether anything changed. A row's typed values and problems are worked out when the row changes and kept
on it -- each cell read as its column's type, then the row checked whole by the validator -- so an edit re-checks one
row, and the footer and the problem list read what is kept. Its
operations: move and stretch the selection (a whole row, or the rows between, by a click on a row's number, issue #1989),
edit and commit (Enter on the last row adding one), clear, paste a
spreadsheet's tab-separated cells (a header row skipped, rows added up to the field's limit and how many did not fit
said, columns past the grid dropped; a number written in the browser's locale's spelling, `1.234,56`, stored plainly,
issue #1959), fill down and fill right (Ctrl+D and Ctrl+R, issue #1960), add, duplicate (Ctrl+Shift+D, issue #1961),
move (Alt+↑ and Alt+↓, issue #1962), and remove rows, copy a block as
tab-separated text, sum up each column, list the problems (a repeated key among them), and write the CSV a save
stores.

**The grid** (`DataGrid.kt`) edits a table field in the form: typed into, keyed through as a spreadsheet is, pasted into
from one, a choice picked from its list, a yes or no from Yes and No, and a day from a calendar, its rows sorted by a
column's header (the table itself reordered, as a spreadsheet's Sort does, and saved so; the read-only table sorts only
what it shows), each column summed up in its footer by a function picked for it, and each problem marked on its cell and
listed under it. **It is saved with the form**, never as it is typed: on Save the page flushes its grids (`TableDrafts`)
-- a grid with a problem stops the save, with the cursor on the cell; each changed table is uploaded once as a new CSV
file, and its id set in the field -- and then sends the form, whose save checks the table again and stores its
summaries. An empty field gets its file this way, and a grid emptied of rows saves a header-only one. Reset reloads
every grid from its field's file, and a grid's own Reset table reloads it alone. Before that, **Ctrl+Z** (⌘Z) takes back
the grid's last change, one at a time, up to its last 50, and **Ctrl+Shift+Z** or **Ctrl+Y** makes it again (issue #1954);
a save starts the history afresh, since its rows are then a new file. **Load from file…** beside Add row reads a picked
CSV into the grid (issue #1955), its header matched to the columns as a save reads a table, its rows replacing the
grid's or added after them; a file a save would refuse -- not UTF-8, a column the table lacks -- loads nothing, and rows
whose cells do not fit are loaded marked, to fix before the save. **Keyboard and shortcuts**, beside the row count, opens a guide to
the grid's keys and buttons under it (issue #1989), with how to duplicate a row; its words are copy, the `grid` page
file's, its keys named for the platform (⌘ and Return on a Mac). A header's right edge is dragged to resize its column,
or double-clicked to fit it, in the grid and the read-only table alike (issue #1963), the widths kept in the browser for
a table of the same columns. A table of more than ten rows offers a quick filter above it (issue #1964), showing the rows
that hold its text, the footer still summing every row; in the grid the keys and row changes then reach the shown rows
only. Outside a page that can save a form, a table field is a file field, a CSV uploaded whole.
