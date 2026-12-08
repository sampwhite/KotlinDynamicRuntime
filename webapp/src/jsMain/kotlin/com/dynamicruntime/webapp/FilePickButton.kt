package com.dynamicruntime.webapp

import react.FC
import react.Props
import react.dom.html.ReactHTML.input
import react.useRef
import web.cssom.ClassName
import web.html.InputType

external interface FilePickButtonProps : Props {
    /** What the button says: "Upload…", "Replace…". */
    var label: String
    /** The content types the browser's picker offers. */
    var accept: List<String>
    /** Whether this control's own upload is running. */
    var busy: Boolean
    /** Whether something else is, so nothing is started beside it. */
    var disabled: Boolean
    /** Drawn as the primary action of its row; a plain button otherwise. */
    var primary: Boolean?
    /** Drawn small, beside a row of small buttons -- a data grid's bar. */
    var small: Boolean?
    /** A file was chosen: the browser's `File`, and its size in bytes. Unused when [onPickedFiles] is set. */
    var onPicked: (file: Any, size: Long) -> Unit
    /**
     * Several files may be chosen at once (issue #1938): each browser `File`, in the order the picker gave them. Set, the
     * picker lets more than one be chosen and calls this in place of [onPicked].
     */
    var onPickedFiles: ((files: List<Any>) -> Unit)?
}

/**
 * A button that picks a file: behind it the browser's own picker, limited to [FilePickButtonProps.accept]. A plain
 * `<input type="file">` rather than antd's Upload, which wants to own the request -- as the schema form's file
 * control decided. The input is cleared after each pick, so choosing the same file again -- after a refusal, say
 * -- is still a change the browser reports. Picking a file *is* the action: there is no second button to send it.
 */
val FilePickButton = FC<FilePickButtonProps> { props ->
    val picker = useRef<dynamic>(null)
    input {
        ref = picker.unsafeCast<react.Ref<web.html.HTMLInputElement>>()
        className = ClassName("file-picker")
        type = "file".unsafeCast<InputType>()
        accept = props.accept.joinToString(",")
        val many = props.onPickedFiles
        if (many != null) multiple = true
        onChange = { e ->
            val target = e.target.asDynamic()
            // The browser's `FileList`, read by index; an `Array` to Kotlin, which is how it is indexed.
            val files = (target.files ?: emptyArray<dynamic>()).unsafeCast<Array<dynamic>>()
            if (files.isNotEmpty()) {
                if (many != null) {
                    many(files.map { it.unsafeCast<Any>() })
                } else {
                    val file = files[0]
                    props.onPicked(file.unsafeCast<Any>(), (file.size as Number).toLong())
                }
            }
            target.value = ""
        }
    }
    Button {
        if (props.primary != false) type = "primary"
        if (props.small == true) size = "small"
        loading = props.busy
        disabled = props.disabled && !props.busy
        onClick = { picker.current?.click() }
        +props.label
    }
}
