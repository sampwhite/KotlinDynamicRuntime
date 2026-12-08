package com.dynamicruntime.common.user

import com.dynamicruntime.common.context.KdrCxt
import com.dynamicruntime.common.schema.SCT
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.parseSchemaTypes
import com.dynamicruntime.common.schema.resolveWriteFunctions
import com.dynamicruntime.common.schema.schemaDefs
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.string.shouldContain

/**
 * The `assignUser` usages refused for the type they are on (issue #2050): a target that is no user field, one gated by
 * `g-visibleWhen`, one in the type's key, and a condition that does not parse or reads what the type does not declare.
 * Choosing a user needs a running node (`AssignUserFlowTest`, kdn). Pure: parsed types and a plain context, no node.
 */
class AssignUserTest : StringSpec({
    val cxt = KdrCxt.mkSimpleCxt("assignUserTest")

    /** A data type with a region, user fields of several kinds, and [usage] as its `g-onWrite`, keyed by [key] if given. */
    fun dataType(usage: Map<String, Any?>, key: String? = null): SchType = parseSchemaTypes(
        schemaDefs(cxt, "t") {
            type("Data") {
                type = SCT.kObject
                property("region", "The region.") { option("north"); option("south") }
                property("adjuster", "Who adjusts it.") { user("adjuster", $$"region-${region}") }
                // A key field must be required.
                property("owner", "Who owns it.", required = key == "owner") { user() }
                property("gated", "Who reviews it.") {
                    user()
                    visibleWhen = "kdr:hasAdminLevel"
                }
                property("note", "Some text.")
                property("autoAssign", "Whether to assign.") { type = SCT.boolean }
                if (key != null) primaryKey(key)
                onWrite(usage)
            }
        },
    ).getValue("t.Data")

    fun problems(type: SchType) = resolveWriteFunctions(cxt, mapOf(AUSR.fn to AssignUserCreation), type).mapNotNull { it.problem }

    "a usage that cannot run on its type is refused" {
        problems(dataType(assignUser("adjuster", condition = "autoAssign"))).shouldBeEmpty()
        problems(dataType(assignUser("missing"))).single() shouldContain "declares no property 'missing'"
        problems(dataType(assignUser("note"))).single() shouldContain "is not a user field"
        problems(dataType(assignUser("gated"))).single() shouldContain "gated by 'g-visibleWhen'"
        problems(dataType(assignUser("owner"), key = "owner")).single() shouldContain "part of the type's key"
        problems(dataType(assignUser("adjuster", condition = "autoAssign &&"))).single() shouldContain "does not parse"
        problems(dataType(assignUser("adjuster", condition = "missing"))).single() shouldContain "reads 'missing'"
    }
})
