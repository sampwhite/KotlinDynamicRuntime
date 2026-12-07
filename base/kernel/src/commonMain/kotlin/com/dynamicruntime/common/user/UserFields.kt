package com.dynamicruntime.common.user

import com.dynamicruntime.common.schema.FieldValues
import com.dynamicruntime.common.schema.SchType
import com.dynamicruntime.common.schema.isUser

/**
 * One user a value names (issue #1937): where in the value ([path], `reviewers[1]` style), the value as written, and the
 * field's own rule read from [field]. [labels] are the labels whoever it names must hold, its templates resolved against
 * the value it was found in ([UserFieldLabels.resolve]), or null when they cannot be worked out, and nobody may be named.
 * [userId] is null when the value is not a user's id at all, which a save refuses.
 */
class UserFieldUse(val path: String, val value: String, val field: SchType, val labels: List<String>?) {
    val userId: Long? = value.trim().toLongOrNull()?.takeIf { it > 0 }

    override fun toString(): String = "$path=$value"
}

/**
 * Finds the users a value names, by its type (issue #1937): every [SchType.isUser] field it holds, however deep, as
 * [FieldValues] finds them. What a save checks against the field's labels, and what a form being read is told the names
 * of.
 */
object UserFields {
    /**
     * The users [value], a value of [type], names, in the order they are met. Empty when it names none. A field's
     * templated labels are resolved against [value], which is a trait entry's data where a template is meant to be read.
     */
    fun collect(type: SchType, value: Any?): List<UserFieldUse> =
        FieldValues.collect(type, value, { it.isUser() }, "users").map { (path, raw, field) ->
            UserFieldUse(path, raw, field, UserFieldLabels.resolve(field.userLabels, value))
        }

    /** Whether [type] holds a user field anywhere: a type that holds none need not be walked at all. */
    fun holdsUsers(type: SchType): Boolean = FieldValues.holds(type, { it.isUser() }, "users")
}
