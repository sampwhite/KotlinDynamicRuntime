package com.dynamicruntime.common.schema

import com.dynamicruntime.common.datafile.SummarizeTableCreation
import com.dynamicruntime.common.user.AssignUserCreation

/**
 * The `g-onWrite` function kinds the platform has (issue #2050), in the order they were added: what `CommonComponent`
 * registers, and what the schema dialect reference lists ([schemaDialectMarkdown]), so the two cannot disagree.
 *
 * - `computeValue` (issue #1501): a script's value over the object's own data, in a `g-derived` property.
 * - `summarizeTable` (issue #1883): a column of a table field summed up into a derived property.
 * - `stampWhen` (issue #2032): the time a condition became true, kept while it holds.
 * - `assignUser` (issue #2050): a user field filled with the least-loaded user who may be named there, when it has none.
 */
val coreWriteFunctionKinds: List<SchFunctionCreation> =
    listOf(ComputeValueCreation, SummarizeTableCreation, StampWhenCreation, AssignUserCreation)
